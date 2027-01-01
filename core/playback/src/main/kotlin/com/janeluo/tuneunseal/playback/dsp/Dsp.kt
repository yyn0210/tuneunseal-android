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
 * Real-time DSP chain: 10-band peaking equalizer and loudness levelling.
 * Behavior-level parity with desktop v0.6.1 `dsp.rs` (same frequencies, Q,
 * loudness constants and preset gains).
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

/**
 * Duration of coefficient and loudness-mix ramps used to avoid clicks when
 * toggling the equalizer/loudness or dragging a gain slider (5–20 ms).
 */
const val PARAMETER_RAMP_MS: Double = 10.0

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
 *
 * Click-free live changes:
 * - EQ coefficient changes (preset switch, gain drag, EQ on/off) are linearly
 *   interpolated over [PARAMETER_RAMP_MS] while the DF2T filter state is
 *   preserved (never cleared on a gain change).
 * - Loudness enable/disable cross-fades between the pre-loudness and
 *   compressed samples over [PARAMETER_RAMP_MS].
 * - The loudness envelope itself is never reset while audible, so releasing a
 *   compressed signal ramps down smoothly.
 * - When both effects are off and all ramps have finished, processing returns
 *   to a bit-exact bypass (input samples are left untouched).
 */
class DspProcessor(sampleRate: Int, settings: DspSettings) {
    private var sampleRate: Int = sampleRate
    private var settings: DspSettings = settings.sanitized()
    private var eqTargetActive: Boolean = this.settings.eqEffective()
    private var loudnessTarget: Boolean = this.settings.loudnessEnabled
    private var hardBypass: Boolean = !eqTargetActive && !loudnessTarget

    private val coeffsCurrent = Array(EQ_BAND_COUNT) { IDENTITY_EQ }
    private val coeffsFrom = Array(EQ_BAND_COUNT) { IDENTITY_EQ }
    private val coeffsTo = Array(EQ_BAND_COUNT) { IDENTITY_EQ }
    private var coeffRampPos: Int = 0
    private var coeffRampTotal: Int = 0

    private var loudnessMix: Double = if (this.settings.loudnessEnabled) 1.0 else 0.0
    private var loudnessMixFrom: Double = loudnessMix
    private var loudnessMixTo: Double = loudnessMix
    private var loudnessRampPos: Int = 0
    private var loudnessRampTotal: Int = 0

    private var channelStates = ArrayList<DoubleArray>(2)
    private var envelope: Double = 0.0
    private var attackCoef: Double = 0.0
    private var releaseCoef: Double = 0.0
    private var scratch = FloatArray(0)

    init {
        val coefficients = envelopeCoefficients(this.sampleRate)
        attackCoef = coefficients.first
        releaseCoef = coefficients.second
        val targets = targetCoeffs(eqTargetActive, this.settings.eqGainsDb)
        for (band in 0 until EQ_BAND_COUNT) {
            coeffsCurrent[band] = targets[band]
            coeffsFrom[band] = targets[band]
            coeffsTo[band] = targets[band]
        }
    }

    fun sampleRate(): Int = sampleRate

    fun settings(): DspSettings = settings

    /**
     * True when the processor is currently in bit-exact bypass: both effects
     * are disabled and no click-avoidance ramp is pending.
     */
    fun isBypassing(): Boolean =
        !eqTargetActive && !loudnessTarget && !coeffRampActive() && loudnessMix == 0.0

    /**
     * Updates the settings, smoothing coefficient and loudness transitions
     * instead of resetting filter state or stepping the output.
     */
    fun setSettings(incomingRaw: DspSettings) {
        applySettings(incomingRaw.sanitized())
    }

    /**
     * Audio-thread entry point for settings that were already sanitized by the
     * publishing thread; avoids re-sanitizing (and allocating gain lists) for
     * every PCM buffer.
     */
    fun setSanitizedSettings(incoming: DspSettings) {
        if (incoming == settings) return
        applySettings(incoming)
    }

    private fun applySettings(incoming: DspSettings) {
        if (incoming == settings) return
        val previous = settings
        settings = incoming
        val nextEqActive = incoming.eqEffective()
        val gainsChanged = nextEqActive && incoming.eqGainsDb != previous.eqGainsDb
        if (nextEqActive != eqTargetActive || gainsChanged) {
            eqTargetActive = nextEqActive
            val targets = targetCoeffs(nextEqActive, incoming.eqGainsDb)
            startCoeffRamp(targets)
        }
        eqTargetActive = nextEqActive
        val nextLoudness = incoming.loudnessEnabled
        if (nextLoudness != loudnessTarget) {
            loudnessTarget = nextLoudness
            startLoudnessRamp(to = if (nextLoudness) 1.0 else 0.0)
        }
    }

    /** Changes the sample rate and rebuilds every frequency-dependent value. */
    fun setSampleRate(newSampleRate: Int) {
        if (newSampleRate == sampleRate) return
        sampleRate = newSampleRate
        val targets = targetCoeffs(eqTargetActive, settings.eqGainsDb)
        for (band in 0 until EQ_BAND_COUNT) {
            coeffsCurrent[band] = targets[band]
            coeffsFrom[band] = targets[band]
            coeffsTo[band] = targets[band]
        }
        coeffRampPos = 0
        coeffRampTotal = 0
        resetEqState()
        val coefficients = envelopeCoefficients(newSampleRate)
        attackCoef = coefficients.first
        releaseCoef = coefficients.second
        envelope = 0.0
        loudnessMix = if (loudnessTarget) 1.0 else 0.0
        loudnessMixFrom = loudnessMix
        loudnessMixTo = loudnessMix
        loudnessRampPos = 0
        loudnessRampTotal = 0
        hardBypass = !eqTargetActive && !loudnessTarget
    }

    /** Clears filter and compressor state (for a seek or a new track). */
    fun reset() {
        resetEqState()
        envelope = 0.0
        val targets = targetCoeffs(eqTargetActive, settings.eqGainsDb)
        for (band in 0 until EQ_BAND_COUNT) {
            coeffsCurrent[band] = targets[band]
            coeffsFrom[band] = targets[band]
            coeffsTo[band] = targets[band]
        }
        coeffRampPos = 0
        coeffRampTotal = 0
        loudnessMix = if (loudnessTarget) 1.0 else 0.0
        loudnessMixFrom = loudnessMix
        loudnessMixTo = loudnessMix
        loudnessRampPos = 0
        loudnessRampTotal = 0
        hardBypass = !eqTargetActive && !loudnessTarget
    }

    private fun resetEqState() {
        for (state in channelStates) state.fill(0.0)
    }

    private fun targetCoeffs(eqActive: Boolean, gains: List<Double>): Array<BiquadCoeffs> {
        val fs = sampleRate.toDouble()
        return Array(EQ_BAND_COUNT) { band ->
            if (!eqActive || fs <= 0.0) {
                IDENTITY_EQ
            } else {
                IDENTITY_EQ.peaking(
                    fs,
                    EQ_FREQUENCIES_HZ[band],
                    clampEqGain(gains.getOrElse(band) { 0.0 }),
                    EQ_Q,
                )
            }
        }
    }

    private fun rampSamples(): Int = maxOf(1, (sampleRate * PARAMETER_RAMP_MS / 1000.0).toInt())

    private fun startCoeffRamp(targets: Array<BiquadCoeffs>) {
        for (band in 0 until EQ_BAND_COUNT) {
            coeffsFrom[band] = coeffsCurrent[band]
            coeffsTo[band] = targets[band]
        }
        coeffRampPos = 0
        coeffRampTotal = rampSamples()
    }

    private fun startLoudnessRamp(to: Double) {
        loudnessMixFrom = loudnessMix
        loudnessMixTo = to
        loudnessRampPos = 0
        loudnessRampTotal = rampSamples()
    }

    private fun coeffRampActive(): Boolean = coeffRampPos < coeffRampTotal

    private fun advanceRamps() {
        if (coeffRampPos < coeffRampTotal) {
            coeffRampPos += 1
            val t = coeffRampPos.toDouble() / coeffRampTotal.toDouble()
            for (band in 0 until EQ_BAND_COUNT) {
                val from = coeffsFrom[band]
                val to = coeffsTo[band]
                coeffsCurrent[band] = if (t >= 1.0) {
                    to
                } else {
                    BiquadCoeffs(
                        b0 = from.b0 + (to.b0 - from.b0) * t,
                        b1 = from.b1 + (to.b1 - from.b1) * t,
                        b2 = from.b2 + (to.b2 - from.b2) * t,
                        a1 = from.a1 + (to.a1 - from.a1) * t,
                        a2 = from.a2 + (to.a2 - from.a2) * t,
                    )
                }
            }
            if (coeffRampPos >= coeffRampTotal && !eqTargetActive) {
                // Fully faded to identity: clear residual filter state.
                resetEqState()
            }
        }
        if (loudnessRampPos < loudnessRampTotal) {
            loudnessRampPos += 1
            val t = loudnessRampPos.toDouble() / loudnessRampTotal.toDouble()
            loudnessMix = if (t >= 1.0) loudnessMixTo else loudnessMixFrom + (loudnessMixTo - loudnessMixFrom) * t
            if (loudnessRampPos >= loudnessRampTotal && !loudnessTarget) {
                loudnessMix = 0.0
                envelope = 0.0
            }
        }
    }

    /**
     * Processes one interleaved frame in place.
     *
     * When both EQ and loudness are disabled and every transition has settled,
     * this returns immediately and leaves every input sample bit-for-bit
     * unchanged.
     */
    fun processFrame(frame: FloatArray) {
        if (frame.isEmpty()) return
        if (hardBypass) {
            if (isBypassing()) return
            hardBypass = false
        }
        if (isBypassing()) {
            hardBypass = true
            resetEqState()
            envelope = 0.0
            return
        }

        advanceRamps()
        val eqProcessing = eqTargetActive || coeffRampActive()
        val loudnessProcessing = loudnessTarget || loudnessMix > 0.0

        if (eqProcessing) {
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
                    val c = coeffsCurrent[band]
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

        if (loudnessProcessing) {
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
            val mix = loudnessMix.coerceIn(0.0, 1.0)
            for (channel in frame.indices) {
                val raw = frame[channel]
                val dry = if (raw.isFinite()) raw.toDouble() else 0.0
                val value = dry * gain
                val limited = if (value.isFinite()) value.coerceIn(-limit, limit) else 0.0
                val mixed = if (mix >= 1.0) limited else dry + (limited - dry) * mix
                frame[channel] = mixed.toFloat()
            }
        }

        if (isBypassing()) {
            hardBypass = true
            resetEqState()
            envelope = 0.0
        }
    }

    /** Processes interleaved samples in place. */
    fun processInterleavedInPlace(samples: FloatArray, channels: Int) {
        if (channels <= 0) return
        if (!eqTargetActive && !loudnessTarget && isBypassing()) return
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
