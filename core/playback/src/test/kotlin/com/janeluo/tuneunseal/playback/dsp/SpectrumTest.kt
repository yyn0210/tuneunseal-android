package com.janeluo.tuneunseal.playback.dsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

/** Port of desktop v0.6.1 `crates/tuneunseal-player/tests/spectrum_tests.rs`. */
class SpectrumTest {

    private fun sine(frequencyHz: Float, amplitude: Float, sampleRate: Int, seconds: Float): FloatArray {
        val count = (sampleRate.toFloat() * seconds).toInt()
        return FloatArray(count) { i ->
            val t = i.toFloat() / sampleRate.toFloat()
            amplitude * sin(TAU * frequencyHz * t.toDouble()).toFloat()
        }
    }

    private fun peakBand(levels: FloatArray): Int {
        var best = 0
        for (i in levels.indices) {
            if (levels[i] > levels[best]) best = i
        }
        return best
    }

    @Test
    fun band_edges_are_logarithmic_and_cover_the_range() {
        val edges = bandEdges()
        assertEquals(30.0f, edges[0], 0.0f)
        assertEquals(16_000.0f, edges[SPECTRUM_BANDS], 0.0f)
        assertTrue((0 until SPECTRUM_BANDS).all { edges[it + 1] > edges[it] })
        val firstRatio = edges[1] / edges[0]
        val lastRatio = edges[32] / edges[31]
        assertTrue(abs(firstRatio - lastRatio) < 1.0e-4f)
    }

    @Test
    fun frequency_lookup_handles_bounds() {
        assertEquals(0, bandIndexForFrequency(30.0f))
        assertEquals(31, bandIndexForFrequency(16_000.0f))
        assertNull(bandIndexForFrequency(29.9f))
        assertNull(bandIndexForFrequency(16_000.1f))
        assertNull(bandIndexForFrequency(Float.NaN))
        val band = bandIndexForFrequency(1_000.0f)
        assertNotNull(band)
        val edges = bandEdges()
        assertTrue(1_000.0f >= edges[band!!] && 1_000.0f < edges[band + 1])
    }

    @Test
    fun bin_ranges_respect_band_edges_and_nyquist() {
        val sr = 48_000
        val edges = bandEdgesF64()
        var saw1k = false
        for (band in 0 until SPECTRUM_BANDS) {
            val range = bandBinRange(band, sr)
            if (range != null) {
                for (k in range.first until range.second) {
                    val hz = k.toDouble() * sr.toDouble() / FFT_SIZE.toDouble()
                    assertTrue("$band: $hz", hz >= edges[band] && hz < edges[band + 1])
                }
                if (1_000.0 >= edges[band] && 1_000.0 < edges[band + 1]) saw1k = true
            }
        }
        assertTrue(saw1k)
        assertNull(bandBinRange(0, 48_000))
        assertNull(bandBinRange(31, 8_000))
        assertNull(bandBinRange(31, 0))
        assertNull(bandBinRange(32, 48_000))
    }

    // Desktop `one_khz_sine_is_loudest_in_the_one_khz_band`
    @Test
    fun one_khz_sine_is_loudest_in_the_one_khz_band() {
        val sampleRate = 48_000
        val samples = sine(1_000.0f, 0.8f, sampleRate, 0.25f)
        val levels = computeSpectrum(samples, sampleRate)
        val expected = bandIndexForFrequency(1_000.0f)!!
        val strongest = peakBand(levels)
        assertEquals("levels=${levels.toList()}", expected, strongest)
        assertTrue("1 kHz level=${levels[expected]}", levels[expected] > 0.5f)
        assertTrue(levels.all { it.isFinite() })
        assertTrue(levels.all { it in 0.0f..1.0f })

        val edges = bandEdges()
        for (band in levels.indices) {
            if (edges[band + 1] < 300.0f || edges[band] > 3_000.0f) {
                assertTrue("band $band (${levels[band]}) should be quiet", levels[band] < 0.2f)
            }
        }
    }

    // Desktop `silence_empty_and_padding_produce_zero_levels`
    @Test
    fun silence_empty_and_padding_produce_zero_levels() {
        val zero = FloatArray(SPECTRUM_BANDS)
        assertArrayEquals(zero, computeSpectrum(FloatArray(0), 48_000), 0.0f)
        assertArrayEquals(zero, computeSpectrum(FloatArray(4096), 48_000), 0.0f)
        assertArrayEquals(zero, computeSpectrum(sine(1_000.0f, 0.8f, 48_000, 0.1f), 0), 0.0f)
        assertArrayEquals(zero, computeSpectrum(FloatArray(512) { Float.NaN }, 48_000), 0.0f)
    }

    // Desktop `short_input_is_zero_padded_at_the_beginning`
    @Test
    fun short_input_is_zero_padded_at_the_beginning() {
        val sampleRate = 48_000
        val short = sine(1_000.0f, 0.8f, sampleRate, 1_024.0f / 48_000.0f)
        val levels = computeSpectrum(short, sampleRate)
        val expected = bandIndexForFrequency(1_000.0f)!!
        assertEquals(expected, peakBand(levels))
        assertTrue("levels=${levels.toList()}", levels[expected] > 0.2f)

        val padded = FloatArray(FFT_SIZE)
        System.arraycopy(short, 0, padded, FFT_SIZE - short.size, short.size)
        assertArrayEquals(levels, computeSpectrum(padded, sampleRate), 0.0f)
    }

    // Desktop `only_the_latest_2048_samples_are_used`
    @Test
    fun only_the_latest_2048_samples_are_used() {
        val sampleRate = 48_000
        val old = sine(1_000.0f, 0.8f, sampleRate, 0.25f)
        val combined = old + FloatArray(2048)
        val levels = computeSpectrum(combined, sampleRate)
        assertArrayEquals(FloatArray(SPECTRUM_BANDS), levels, 0.0f)
    }

    // Desktop `bands_beyond_nyquist_are_zero`
    @Test
    fun bands_beyond_nyquist_are_zero() {
        val sampleRate = 8_000
        val samples = sine(1_000.0f, 0.8f, sampleRate, 0.25f)
        val levels = computeSpectrum(samples, sampleRate)
        val edges = bandEdges()
        var sawZeroHighBand = false
        for (band in 0 until SPECTRUM_BANDS) {
            if (edges[band] >= sampleRate.toFloat() / 2.0f) {
                assertEquals("band $band beyond Nyquist", 0.0f, levels[band], 0.0f)
                sawZeroHighBand = true
            }
            if (bandBinRange(band, sampleRate) == null) {
                assertEquals("band $band has no FFT bins", 0.0f, levels[band], 0.0f)
            }
        }
        assertTrue(sawZeroHighBand)
        assertTrue("the 1 kHz band should exist", levels.any { it > 0.4f })
    }

    // Desktop `band_mapping_midpoints_land_in_their_own_band`
    @Test
    fun band_mapping_midpoints_land_in_their_own_band() {
        val edges = bandEdges()
        assertEquals(30.0f, edges[0], 0.0f)
        assertEquals(16_000.0f, edges[SPECTRUM_BANDS], 0.0f)
        assertTrue((0 until SPECTRUM_BANDS).all { edges[it + 1] > edges[it] })
        for (band in 0 until SPECTRUM_BANDS) {
            val midpoint = (edges[band] + edges[band + 1]) / 2.0f
            assertEquals(band, bandIndexForFrequency(midpoint))
        }
        assertEquals(0, bandIndexForFrequency(30.0f))
        assertEquals(31, bandIndexForFrequency(16_000.0f))
        assertNull(bandIndexForFrequency(29.0f))
        assertNull(bandIndexForFrequency(16_001.0f))
    }

    // Desktop `ring_buffer_keeps_the_latest_samples_and_has_enough_capacity`
    @Test
    fun ring_buffer_keeps_the_latest_samples_and_has_enough_capacity() {
        val tap = SpectrumTap()
        assertTrue(tap.capacity() >= 8192)
        assertTrue(tap.isEmpty())

        val total = RING_CAPACITY + 123
        for (i in 0 until total) tap.push(i.toFloat())
        assertEquals(tap.capacity(), tap.len())
        val tail = tap.recent(5)
        assertArrayEquals(FloatArray(5) { (total - 5 + it).toFloat() }, tail, 0.0f)
        assertArrayEquals(floatArrayOf((total - 1).toFloat()), tap.recent(1), 0.0f)
        assertEquals(0, tap.recent(0).size)

        tap.clear()
        assertTrue(tap.isEmpty())
        assertEquals(0, tap.recent(16).size)
    }

    // Desktop `tap_mixes_channels_and_ignores_non_finite_values`
    @Test
    fun tap_mixes_channels_and_ignores_non_finite_values() {
        val tap = SpectrumTap()
        tap.pushFrame(floatArrayOf(1.0f, 0.0f))
        tap.pushFrame(floatArrayOf(0.5f, 0.5f))
        tap.pushFrame(floatArrayOf(Float.NaN, 0.0f))
        tap.pushFrame(floatArrayOf())
        assertArrayEquals(floatArrayOf(0.5f, 0.5f, 0.0f), tap.recent(10), 0.0f)
        tap.push(Float.POSITIVE_INFINITY)
        assertArrayEquals(floatArrayOf(0.0f), tap.recent(1), 0.0f)
    }

    // Desktop `tap_snapshot_matches_direct_fft_of_recent_samples`
    @Test
    fun tap_snapshot_matches_direct_fft_of_recent_samples() {
        val sampleRate = 48_000
        val samples = sine(1_000.0f, 0.8f, sampleRate, 0.2f)
        val tap = SpectrumTap()
        for (sample in samples) tap.push(sample)
        val snapshot = tap.snapshot(sampleRate)
        assertArrayEquals(computeSpectrum(samples, sampleRate), snapshot, 0.0f)
        val expected = bandIndexForFrequency(1_000.0f)!!
        assertEquals(expected, peakBand(snapshot))
        assertTrue(snapshot[expected] > 0.5f)
    }

    private companion object {
        const val TAU = 2.0 * Math.PI
    }
}
