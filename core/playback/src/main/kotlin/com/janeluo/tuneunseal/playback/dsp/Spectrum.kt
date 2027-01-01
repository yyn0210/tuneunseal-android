package com.janeluo.tuneunseal.playback.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real-time spectrum sampling and 32-band FFT analysis.
 *
 * Behavior-level parity with desktop v0.6.1 `spectrum.rs` (2048-point FFT,
 * Hann window, 32 logarithmic bands from 30 Hz to 16 kHz, -60 dB floor). The
 * audio thread only appends mono samples to a bounded ring buffer; the FFT
 * work happens later when a snapshot is requested (self-written radix-2 FFT,
 * no third-party library and no `android.media.audiofx.Visualizer`).
 */

/** Number of frequency bars exposed by the engine. */
const val SPECTRUM_BANDS: Int = 32

/** Number of most recent samples used by one FFT snapshot. */
const val FFT_SIZE: Int = 2048

/** Size of the ring buffer fed by the audio source. */
const val RING_CAPACITY: Int = 16_384

/** Lowest edge of the logarithmic spectrum display. */
const val SPECTRUM_MIN_HZ: Float = 30.0f

/** Highest edge of the logarithmic spectrum display. */
const val SPECTRUM_MAX_HZ: Float = 16_000.0f

private const val DB_FLOOR: Float = -60.0f
private const val DB_FLOOR_DB: Double = -60.0

/**
 * Returns the 33 logarithmic band edges in Hz: `30 * (16000 / 30)^(i / 32)`.
 * Band `i` covers `[edges[i], edges[i + 1])`.
 */
fun bandEdges(): FloatArray {
    val edges = FloatArray(SPECTRUM_BANDS + 1)
    val ratio = SPECTRUM_MAX_HZ.toDouble() / SPECTRUM_MIN_HZ.toDouble()
    for (i in edges.indices) {
        edges[i] = (SPECTRUM_MIN_HZ.toDouble() * ratio.pow(i.toDouble() / SPECTRUM_BANDS)).toFloat()
    }
    edges[0] = SPECTRUM_MIN_HZ
    edges[SPECTRUM_BANDS] = SPECTRUM_MAX_HZ
    return edges
}

private val BAND_EDGES_F64: DoubleArray by lazy {
    val edges = DoubleArray(SPECTRUM_BANDS + 1)
    val ratio = SPECTRUM_MAX_HZ.toDouble() / SPECTRUM_MIN_HZ.toDouble()
    for (i in edges.indices) {
        edges[i] = SPECTRUM_MIN_HZ.toDouble() * ratio.pow(i.toDouble() / SPECTRUM_BANDS)
    }
    edges[0] = SPECTRUM_MIN_HZ.toDouble()
    edges[SPECTRUM_BANDS] = SPECTRUM_MAX_HZ.toDouble()
    edges
}

internal fun bandEdgesF64(): DoubleArray = BAND_EDGES_F64

/**
 * Maps a frequency in Hz to its logarithmic band. Frequencies outside
 * `[30, 16000]` return `null`; the upper edge `16000 Hz` belongs to the last
 * band for lookup convenience.
 */
fun bandIndexForFrequency(frequencyHz: Float): Int? {
    if (!frequencyHz.isFinite() || frequencyHz < SPECTRUM_MIN_HZ || frequencyHz > SPECTRUM_MAX_HZ) {
        return null
    }
    if (frequencyHz == SPECTRUM_MAX_HZ) return SPECTRUM_BANDS - 1
    val edges = bandEdges()
    for (band in 0 until SPECTRUM_BANDS) {
        if (frequencyHz >= edges[band] && frequencyHz < edges[band + 1]) return band
    }
    return null
}

/**
 * Returns the half-open FFT-bin range `[start, end)` belonging to a band.
 * Only non-negative frequencies up to and including Nyquist are considered.
 * `null` means the band has no representable FFT bin at this sample rate
 * under bin-granular mapping: at 44.1 kHz bands 0, 2 and 4 have none, at
 * 48 kHz bands 0, 1 and 3 have none (29 of 32 bands have a bin at both rates);
 * their level stays 0. Whether desktop `spectrum.rs` maps the nearest bin
 * instead is unverified (see docs/parity-differences.md).
 */
fun bandBinRange(band: Int, sampleRate: Int): Pair<Int, Int>? {
    if (band < 0 || band >= SPECTRUM_BANDS || sampleRate == 0) return null
    val edges = BAND_EDGES_F64
    val nyquist = sampleRate.toDouble() / 2.0
    val low = edges[band]
    if (low >= nyquist) return null
    val high = edges[band + 1]
    val binHz = sampleRate.toDouble() / FFT_SIZE.toDouble()
    val start = ceil(low / binHz).toInt().coerceAtLeast(1) // skip the DC bin
    val end = ceil(high / binHz).toInt().coerceAtMost(FFT_SIZE / 2 + 1)
    return if (start >= end) null else start to end
}

/**
 * Reusable-buffer spectrum analyzer used by [SpectrumFeed] and tests.
 *
 * Not thread-safe by itself: callers sharing an instance must serialize
 * [compute] calls. The work buffers (`re`, `im`, `magnitudes`), the Hann
 * window and the per-sample-rate band bin ranges are allocated once and
 * reused across snapshots, so a snapshot performs no large allocations and
 * holds no lock shared with the audio thread while running the FFT.
 */
class SpectrumAnalyzer {
    private val re = DoubleArray(FFT_SIZE)
    private val im = DoubleArray(FFT_SIZE)
    private val magnitudes = FloatArray(FFT_SIZE / 2 + 1)
    private val window = DoubleArray(FFT_SIZE) { n ->
        0.5 - 0.5 * cos(2.0 * PI * n.toDouble() / FFT_SIZE.toDouble())
    }
    private var cachedRangesSampleRate: Int = -1
    private val cachedRanges = arrayOfNulls<Pair<Int, Int>>(SPECTRUM_BANDS)

    /**
     * Computes the 32 band levels from [count] samples in [samples] (oldest
     * first; `count <= FFT_SIZE`; shorter input is zero padded at the start).
     */
    fun compute(samples: FloatArray, count: Int, sampleRate: Int): FloatArray {
        val levels = FloatArray(SPECTRUM_BANDS)
        if (count <= 0 || sampleRate == 0) return levels
        val take = minOf(count, samples.size, FFT_SIZE)
        if (take <= 0) return levels

        var hasSignal = false
        for (i in 0 until take) {
            val sample = samples[i]
            if (sample.isFinite() && sample != 0.0f) {
                hasSignal = true
                break
            }
        }
        if (!hasSignal) return levels

        re.fill(0.0)
        im.fill(0.0)
        val offset = FFT_SIZE - take
        for (i in 0 until take) {
            val n = offset + i
            val sample = samples[i]
            val value = if (sample.isFinite()) sample.toDouble() else 0.0
            re[n] = (value * window[n]).toFloat().toDouble()
        }

        fftInPlace(re, im)

        val norm = 4.0f / FFT_SIZE.toFloat()
        val nyquistBin = FFT_SIZE / 2
        for (k in 0..nyquistBin) {
            magnitudes[k] = (sqrt(re[k] * re[k] + im[k] * im[k]).toFloat()) * norm
        }

        ensureRanges(sampleRate)
        for (band in 0 until SPECTRUM_BANDS) {
            val range = cachedRanges[band] ?: continue
            val start = range.first.coerceAtMost(magnitudes.size)
            val end = range.second.coerceAtMost(magnitudes.size)
            var maxMag = 0.0f
            for (k in start until end) {
                val magnitude = magnitudes[k]
                if (magnitude.isFinite() && magnitude > maxMag) maxMag = magnitude
            }
            val db = 20.0f * log10(maxOf(maxMag, 1.0e-6f))
            levels[band] = ((db - DB_FLOOR) / -DB_FLOOR).coerceIn(0.0f, 1.0f)
        }
        return levels
    }

    private fun ensureRanges(sampleRate: Int) {
        if (sampleRate == cachedRangesSampleRate) return
        for (band in 0 until SPECTRUM_BANDS) {
            cachedRanges[band] = bandBinRange(band, sampleRate)
        }
        cachedRangesSampleRate = sampleRate
    }
}

/**
 * Computes the 32 band levels for the most recent [FFT_SIZE] samples.
 *
 * The input is a mono sample stream, oldest first. If fewer than 2048 samples
 * are available they are right-aligned (zero padded at the beginning). Each
 * band takes the maximum magnitude of the FFT bins whose frequencies lie in
 * `[edge_i, edge_{i + 1})`. Silence, empty input and bands beyond Nyquist
 * produce `0.0`.
 */
fun computeSpectrum(samples: FloatArray, sampleRate: Int): FloatArray {
    if (samples.isEmpty()) return FloatArray(SPECTRUM_BANDS)
    val take = minOf(samples.size, FFT_SIZE)
    val sourceStart = samples.size - take
    val padded = FloatArray(take)
    System.arraycopy(samples, sourceStart, padded, 0, take)
    return SpectrumAnalyzer().compute(padded, take, sampleRate)
}

/** In-place iterative radix-2 Cooley-Tukey forward FFT (power-of-two size). */
private fun fftInPlace(re: DoubleArray, im: DoubleArray) {
    val n = re.size
    var j = 0
    for (i in 1 until n) {
        var bit = n shr 1
        while (j and bit != 0) {
            j = j xor bit
            bit = bit shr 1
        }
        j = j xor bit
        if (i < j) {
            val tr = re[i]
            re[i] = re[j]
            re[j] = tr
            val ti = im[i]
            im[i] = im[j]
            im[j] = ti
        }
    }
    var len = 2
    while (len <= n) {
        val angle = -2.0 * PI / len.toDouble()
        val wLenRe = cos(angle)
        val wLenIm = sin(angle)
        val half = len shr 1
        var i = 0
        while (i < n) {
            var wRe = 1.0
            var wIm = 0.0
            for (k in 0 until half) {
                val uRe = re[i + k]
                val uIm = im[i + k]
                val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                re[i + k] = uRe + vRe
                im[i + k] = uIm + vIm
                re[i + k + half] = uRe - vRe
                im[i + k + half] = uIm - vIm
                val nextWRe = wRe * wLenRe - wIm * wLenIm
                wIm = wRe * wLenIm + wIm * wLenRe
                wRe = nextWRe
            }
            i += len
        }
        len = len shl 1
    }
}

/**
 * A bounded mono ring buffer shared between the audio source and UI
 * snapshots. Callers that share it across threads must synchronize externally.
 */
class SpectrumTap {
    private val buffer = FloatArray(RING_CAPACITY)
    private var write = 0
    private var filled = 0

    /** Ring buffer capacity in samples (always at least 8192). */
    fun capacity(): Int = buffer.size

    /** Number of valid samples currently stored. */
    fun len(): Int = filled

    fun isEmpty(): Boolean = filled == 0

    /** Clears all stored history. */
    fun clear() {
        buffer.fill(0.0f)
        write = 0
        filled = 0
    }

    /** Pushes one mono sample. Non-finite values are stored as silence. */
    fun push(sample: Float) {
        if (buffer.isEmpty()) return
        val value = if (sample.isFinite()) sample else 0.0f
        buffer[write] = value
        write = (write + 1) % buffer.size
        filled = minOf(filled + 1, buffer.size)
    }

    /** Pushes [count] mono samples in one call (batch buffer boundary path). */
    fun pushBatch(samples: FloatArray, count: Int) {
        if (buffer.isEmpty() || count <= 0) return
        val n = minOf(count, samples.size)
        val capacity = buffer.size
        for (i in 0 until n) {
            val sample = samples[i]
            buffer[write] = if (sample.isFinite()) sample else 0.0f
            write += 1
            if (write == capacity) write = 0
        }
        filled = minOf(filled + n, capacity)
    }

    /** Mixes one interleaved frame to mono (arithmetic mean) and pushes it. */
    fun pushFrame(frame: FloatArray, offset: Int = 0, count: Int = frame.size - offset) {
        if (count <= 0) return
        var sum = 0.0
        for (i in 0 until count) {
            val sample = frame[offset + i]
            sum += if (sample.isFinite()) sample.toDouble() else 0.0
        }
        push((sum / count.toDouble()).toFloat())
    }

    /** Returns the most recent [count] samples, oldest first. */
    fun recent(count: Int): FloatArray {
        val n = minOf(count, filled, buffer.size)
        val out = FloatArray(n)
        copyRecent(n, out)
        return out
    }

    /**
     * Copies the most recent [count] samples (oldest first) into [out] and
     * returns how many samples were copied. Does not allocate.
     */
    fun copyRecent(count: Int, out: FloatArray): Int {
        val n = minOf(count, filled, buffer.size, out.size)
        val capacity = buffer.size
        val start = (write + capacity - n) % capacity
        for (i in 0 until n) {
            out[i] = buffer[(start + i) % capacity]
        }
        return n
    }

    /** Computes the 32-band snapshot from the latest 2048 samples. */
    fun snapshot(sampleRate: Int): FloatArray {
        val latest = recent(FFT_SIZE)
        return SpectrumAnalyzer().compute(latest, latest.size, sampleRate)
    }
}
