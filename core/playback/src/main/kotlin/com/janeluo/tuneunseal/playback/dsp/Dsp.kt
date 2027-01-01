package com.janeluo.tuneunseal.playback.dsp

import com.janeluo.tuneunseal.model.DspSettings
import com.janeluo.tuneunseal.model.EQ_BAND_COUNT
import com.janeluo.tuneunseal.model.EQ_FREQUENCIES_HZ
import com.janeluo.tuneunseal.model.clampEqGain
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * Real-time DSP chain: 10-band peaking equalizer and loudness levelling,
 * ported 1:1 from desktop v0.6.1 `tuneunseal-player/src/dsp.rs`.
 */

/** Quality factor of every peaking EQ band. */
const val EQ_Q: Double = 1.41

/** Envelope attack time in milliseconds. */
const val LOUDNESS_ATTACK_MS: Double = 5.0

/** Envelope release time in milliseconds. */
const val LOUDNESS_RELEASE_MS: Double = 100.0

/** Compression threshold in dBFS. */
const val LOUDNESS_THRESHOLD_DB: Double = -12.0

/** Compression ratio (4:1). */
const val LOUDNESS_RATIO: Double = 4.0

/** Output limiter threshold, `10^(-1/20)` ≈ -1 dBFS. */
const val LOUDNESS_LIMIT: Float = 0.89125094f

/** Linear threshold corresponding to -12 dBFS. */
const val LOUDNESS_THRESHOLD: Double = 0.25118864315095757

private val IDENTITY_EQ = BiquadCoeffs(b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0)

internal data class BiquadCoeffs(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
) {
    /** RBJ cookbook peaking EQ, normalized so that `a0 == 1`. */
    fun peaking(sampleRate: Double, frequency: Double, gainDb: Double, q: Double): BiquadCoeffs {
        if (!sampleRate.isFinite() || !frequency.isFinite() || !gainDb.isFinite() || !q.isFinite() ||
            sampleRate <= 0.0 || frequency <= 0.0 || frequency >= sampleRate / 2.0 ||
            abs(gainDb) <= 1.0e-9
        ) {
            return IDENTITY_EQ
        }
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * Math.PI * frequency / sampleRate
        val alpha = sin(w0) / (2.0 * q)
        val cosW0 = cos(w0)
        val b0 = 1.0 + alpha * a
        val b1 = -2.0 * cosW0
        val b2 = 1.0 - alpha * a
        val a0 = 1.0 + alpha / a
        val a1 = -2.0 * cosW0
        val a2 = 1.0 - alpha / a
        if (!a0.isFinite() || abs(a0) < 1.0e-12) return IDENTITY_EQ
        val coeffs = BiquadCoeffs(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
        return if (coeffs.b0.isFinite() && coeffs.b1.isFinite() && coeffs.b2.isFinite() &&
            coeffs.a1.isFinite() && coeffs.a2.isFinite()
        ) {
            coeffs
        } else {
            IDENTITY_EQ
        }
    }
}

/**
 * Stateful frame processor for EQ → loudness/limiter.
 *
 * Every channel has its own Direct Form II Transposed EQ state. The loudness
 * compressor uses a single linked peak envelope shared by all channels.
 */
class DspProcessor(sampleRate: Int, settings: DspSettings) {
    private var sampleRate: Int = sampleRate
    private var settings: DspSettings = settings.sanitized()
    private var eqActive: Boolean = this.settings.eqEffective()
    private var loudnessActive: Boolean = this.settings.loudnessEnabled
    private val coeffs = Array(EQ_BAND_COUNT) { IDENTITY_EQ }
    private var channelStates = ArrayList<DoubleArray>(2)
    private var envelope: Double = 0.0
    private var attackCoef: Double = 0.0
    private var releaseCoef: Double = 0.0
    private var scratch = FloatArray(0)

    init {
        val coefficients = envelopeCoefficients(this.sampleRate)
        attackCoef = coefficients.first
        releaseCoef = coefficients.second
        rebuildCoefficients()
    }

    fun sampleRate(): Int = sampleRate

    fun settings(): DspSettings = settings

    /**
     * Updates the settings, rebuilding coefficients and clearing transient
     * state only when the effective EQ or loudness configuration changes.
     */
    fun setSettings(incomingRaw: DspSettings) {
        val incoming = incomingRaw.sanitized()
        if (incoming == settings) return
        val nextEqActive = incoming.eqEffective()
        val eqChanged = nextEqActive != eqActive ||
            (nextEqActive && incoming.eqGainsDb != settings.eqGainsDb)
        val nextLoudness = incoming.loudnessEnabled
        val loudnessChanged = nextLoudness != loudnessActive

        settings = incoming
        eqActive = nextEqActive
        loudnessActive = nextLoudness
        if (eqChanged) {
            rebuildCoefficients()
            resetEqState()
        }
        if (loudnessChanged) {
            envelope = 0.0
        }
    }

    /** Changes the sample rate and rebuilds every frequency-dependent value. */
    fun setSampleRate(newSampleRate: Int) {
        if (newSampleRate == sampleRate) return
        sampleRate = newSampleRate
        rebuildCoefficients()
        resetEqState()
        val coefficients = envelopeCoefficients(newSampleRate)
        attackCoef = coefficients.first
        releaseCoef = coefficients.second
        envelope = 0.0
    }

    /** Clears filter and compressor state (for a seek or a new track). */
    fun reset() {
        resetEqState()
        envelope = 0.0
    }

    private fun resetEqState() {
        for (state in channelStates) state.fill(0.0)
    }

    private fun rebuildCoefficients() {
        val fs = sampleRate.toDouble()
        for (band in 0 until EQ_BAND_COUNT) {
            coeffs[band] = if (!eqActive || fs <= 0.0) {
                IDENTITY_EQ
            } else {
                IDENTITY_EQ.peaking(
                    fs,
                    EQ_FREQUENCIES_HZ[band],
                    clampEqGain(settings.eqGainsDb[band]),
                    EQ_Q,
                )
            }
        }
    }

    /**
     * Processes one interleaved frame in place.
     *
     * When both EQ and loudness are bypassed this returns immediately, which
     * preserves every input sample bit-for-bit.
     */
    fun processFrame(frame: FloatArray) {
        if (frame.isEmpty() || (!eqActive && !loudnessActive)) return

        if (eqActive) {
            if (channelStates.size < frame.size) {
                while (channelStates.size < frame.size) {
                    channelStates.add(DoubleArray(EQ_BAND_COUNT * 2))
                }
            }
            var nonFinite = false
            for (channel in frame.indices) {
                val sample = frame[channel]
                var value = if (sample.isFinite()) sample.toDouble() else 0.0
                val state = channelStates[channel]
                for (band in 0 until EQ_BAND_COUNT) {
                    val c = coeffs[band]
                    // Direct Form II Transposed.
                    val y = c.b0 * value + state[band * 2]
                    state[band * 2] = c.b1 * value - c.a1 * y + state[band * 2 + 1]
                    state[band * 2 + 1] = c.b2 * value - c.a2 * y
                    value = y
                }
                if (value.isFinite()) {
                    frame[channel] = value.toFloat()
                } else {
                    frame[channel] = 0.0f
                    nonFinite = true
                }
            }
            if (nonFinite) resetEqState()
        }

        if (loudnessActive) {
            var peak = 0.0
            for (sample in frame) {
                val magnitude = abs(sample.toDouble())
                if (magnitude.isFinite() && magnitude > peak) peak = magnitude
            }
            val coefficient = if (peak > envelope) attackCoef else releaseCoef
            envelope = coefficient * envelope + (1.0 - coefficient) * peak
            if (!envelope.isFinite() || envelope < 0.0) envelope = peak
            val gain = if (envelope > LOUDNESS_THRESHOLD) {
                (LOUDNESS_THRESHOLD + (envelope - LOUDNESS_THRESHOLD) / LOUDNESS_RATIO) / envelope
            } else {
                1.0
            }
            val limit = LOUDNESS_LIMIT.toDouble()
            for (channel in frame.indices) {
                val value = frame[channel].toDouble() * gain
                val limited = if (value.isFinite()) value.coerceIn(-limit, limit) else 0.0
                frame[channel] = limited.toFloat()
            }
        }
    }

    /** Processes interleaved samples in place. */
    fun processInterleavedInPlace(samples: FloatArray, channels: Int) {
        if (channels <= 0) return
        if (!eqActive && !loudnessActive) return
        if (scratch.size != channels) scratch = FloatArray(channels)
        var i = 0
        while (i < samples.size) {
            val count = minOf(channels, samples.size - i)
            if (count == channels) {
                System.arraycopy(samples, i, scratch, 0, channels)
                processFrame(scratch)
                System.arraycopy(scratch, 0, samples, i, channels)
            } else {
                val partial = FloatArray(count)
                System.arraycopy(samples, i, partial, 0, count)
                processFrame(partial)
                System.arraycopy(partial, 0, samples, i, count)
            }
            i += channels
        }
    }

    private fun envelopeCoefficients(sampleRate: Int): Pair<Double, Double> {
        val fs = sampleRate.toDouble()
        if (fs <= 0.0) return 0.0 to 0.0
        val attack = exp(-1.0 / (LOUDNESS_ATTACK_MS / 1000.0 * fs))
        val release = exp(-1.0 / (LOUDNESS_RELEASE_MS / 1000.0 * fs))
        return attack to release
    }
}

/** Convenience wrapper for a complete mono buffer. */
fun processMono(samples: FloatArray, sampleRate: Int, settings: DspSettings): FloatArray {
    val out = samples.copyOf()
    DspProcessor(sampleRate, settings).processInterleavedInPlace(out, 1)
    return out
}

/** Convenience wrapper for a complete interleaved buffer. */
fun processInterleaved(
    samples: FloatArray,
    sampleRate: Int,
    channels: Int,
    settings: DspSettings,
): FloatArray {
    val out = samples.copyOf()
    DspProcessor(sampleRate, settings).processInterleavedInPlace(out, channels)
    return out
}
