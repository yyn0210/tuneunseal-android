package com.janeluo.tuneunseal.playback.dsp

import com.janeluo.tuneunseal.model.DspSettings
import com.janeluo.tuneunseal.model.EQ_FREQUENCIES_HZ
import com.janeluo.tuneunseal.model.EQ_PRESETS
import com.janeluo.tuneunseal.model.clampEqGain
import com.janeluo.tuneunseal.model.eqPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/** Port of desktop v0.6.1 `crates/tuneunseal-player/tests/dsp_tests.rs`. */
class DspTest {

    private fun sine(frequencyHz: Float, amplitude: Float, seconds: Float, sampleRate: Int = SAMPLE_RATE): FloatArray {
        val count = (sampleRate.toFloat() * seconds).toInt()
        return FloatArray(count) { i ->
            val t = i.toFloat() / sampleRate.toFloat()
            amplitude * sin(TAU * frequencyHz * t.toDouble()).toFloat()
        }
    }

    private fun rms(samples: FloatArray): Double {
        var sum = 0.0
        for (s in samples) sum += s.toDouble() * s.toDouble()
        return kotlin.math.sqrt(sum / samples.size.toDouble())
    }

    private fun rmsAfterSettle(samples: FloatArray, settle: Float, sampleRate: Int = SAMPLE_RATE): Double {
        val skip = (sampleRate.toFloat() * settle).toInt()
        val start = skip.coerceAtMost(samples.size)
        return rms(samples.copyOfRange(start, samples.size))
    }

    private fun dbRatio(processed: FloatArray, reference: FloatArray, settle: Float): Double =
        20.0 * log10(rmsAfterSettle(processed, settle) / rmsAfterSettle(reference, settle))

    private fun bandIndex(frequencyHz: Float): Int =
        EQ_FREQUENCIES_HZ.indexOfFirst { abs(it - frequencyHz) < 0.5 }.also {
            require(it >= 0) { "frequency must be one of the ten EQ bands" }
        }

    private fun eqOnly(band: Int, gainDb: Double): DspSettings {
        val gains = MutableList(10) { 0.0 }
        gains[band] = gainDb
        return DspSettings(eqEnabled = true, eqPreset = "custom", eqGainsDb = gains, loudnessEnabled = false)
    }

    private fun bypassSettings() = DspSettings(
        eqEnabled = false,
        eqPreset = "flat",
        eqGainsDb = List(10) { 0.0 },
        loudnessEnabled = false,
    )

    private fun loudnessOnly() = DspSettings(
        eqEnabled = false,
        eqPreset = "flat",
        eqGainsDb = List(10) { 0.0 },
        loudnessEnabled = true,
    )

    private fun assertBitExact(input: FloatArray, output: FloatArray) {
        assertEquals(input.size, output.size)
        for (i in input.indices) {
            assertEquals(
                "sample $i: ${input[i]} != ${output[i]}",
                java.lang.Float.floatToIntBits(input[i]),
                java.lang.Float.floatToIntBits(output[i]),
            )
        }
    }

    // Desktop `bypass_is_bit_exact_for_default_settings`
    @Test
    fun bypass_is_bit_exact_for_default_settings() {
        val input = sine(1_000.0f, 0.9f, 0.2f)
        val output = processMono(input, SAMPLE_RATE, DspSettings())
        assertBitExact(input, output)
    }

    // Desktop `bypass_is_bit_exact_when_eq_is_disabled_even_with_gains`
    @Test
    fun bypass_is_bit_exact_when_eq_is_disabled_even_with_gains() {
        var input = sine(62.0f, 0.8f, 0.1f)
        input += sine(8_000.0f, 0.7f, 0.1f)
        input += floatArrayOf(0.0f, -1.0f, 1.0f, 0.25f)
        val settings = DspSettings(
            eqEnabled = false,
            eqPreset = "rock",
            eqGainsDb = listOf(12.0, -12.0, 6.0, -6.0, 3.0, -3.0, 0.5, -0.5, 1.0, -1.0),
            loudnessEnabled = false,
        )
        val mono = processMono(input, SAMPLE_RATE, settings)
        assertBitExact(input, mono)

        val stereo = FloatArray(input.size * 2)
        for (i in input.indices) {
            stereo[i * 2] = input[i]
            stereo[i * 2 + 1] = -input[i] * 0.5f
        }
        val processed = processInterleaved(stereo, SAMPLE_RATE, 2, settings)
        assertBitExact(stereo, processed)
    }

    // Desktop `bypass_is_bit_exact_for_all_zero_gains`
    @Test
    fun bypass_is_bit_exact_for_all_zero_gains() {
        val input = sine(1_000.0f, 0.6f, 0.05f)
        val settings = DspSettings(
            eqEnabled = true,
            eqPreset = "flat",
            eqGainsDb = List(10) { 0.0 },
            loudnessEnabled = false,
        )
        assertBitExact(input, processMono(input, SAMPLE_RATE, settings))
        val processor = DspProcessor(SAMPLE_RATE, settings)
        val frames = input.copyOf()
        var i = 0
        while (i < frames.size) {
            processor.processFrame(frames.copyOfRange(i, i + 1))
            i += 1
        }
        assertBitExact(input, frames)
    }

    // Desktop `eq_boost_and_cut_are_significant_at_62hz_1khz_and_8khz`
    @Test
    fun eq_boost_and_cut_are_significant_at_62hz_1khz_and_8khz() {
        for (frequency in listOf(62.0f, 1_000.0f, 8_000.0f)) {
            val input = sine(frequency, 0.2f, 1.0f)
            val reference = processMono(input, SAMPLE_RATE, bypassSettings())
            val band = bandIndex(frequency)

            val boosted = processMono(input, SAMPLE_RATE, eqOnly(band, 6.0))
            val boostDb = dbRatio(boosted, reference, 0.15f)
            assertTrue("$frequency Hz boost only moved $boostDb dB (expected near +6 dB)", boostDb > 3.5)
            assertTrue(boosted.all { it.isFinite() })

            val cut = processMono(input, SAMPLE_RATE, eqOnly(band, -6.0))
            val cutDb = dbRatio(cut, reference, 0.15f)
            assertTrue("$frequency Hz cut only moved $cutDb dB (expected near -6 dB)", cutDb < -3.5)
            assertTrue(cut.all { it.isFinite() })
        }
    }

    // Desktop `eq_boost_reduces_the_other_sampled_frequencies_only_mildly`
    @Test
    fun eq_boost_reduces_the_other_sampled_frequencies_only_mildly() {
        val input62 = sine(62.0f, 0.2f, 0.8f)
        val input8k = sine(8_000.0f, 0.2f, 0.8f)
        val settings = eqOnly(bandIndex(62.0f), 6.0)
        val boosted62 = processMono(input62, SAMPLE_RATE, settings)
        val boosted8k = processMono(input8k, SAMPLE_RATE, settings)
        val db62 = dbRatio(boosted62, input62, 0.15f)
        val db8k = dbRatio(boosted8k, input8k, 0.15f)
        assertTrue("62 Hz band gain = $db62 dB", db62 > 3.5)
        assertTrue("8 kHz should be almost untouched ($db8k dB)", abs(db8k) < 1.0)
    }

    // Desktop `eq_operates_at_44k1_48k_and_96k`
    @Test
    fun eq_operates_at_44k1_48k_and_96k() {
        for (sampleRate in listOf(44_100, 48_000, 96_000)) {
            val count = sampleRate / 2
            val input = FloatArray(count) { i ->
                val t = i.toFloat() / sampleRate.toFloat()
                0.2f * sin(TAU * 1_000.0 * t.toDouble()).toFloat()
            }
            val band = bandIndex(1_000.0f)
            val processor = DspProcessor(sampleRate, eqOnly(band, 6.0))
            val boosted = input.copyOf()
            processor.processInterleavedInPlace(boosted, 1)
            val skip = sampleRate / 10
            val inRms = rms(input.copyOfRange(skip, input.size))
            val outRms = rms(boosted.copyOfRange(skip, boosted.size))
            val gainDb = 20.0 * log10(outRms / inRms)
            assertTrue("$sampleRate Hz: gain $gainDb dB", gainDb > 3.5)
        }
    }

    // Desktop `presets_match_the_shared_model_and_are_sanitized`
    @Test
    fun presets_match_the_shared_model_and_are_sanitized() {
        val expected = listOf(
            "flat" to listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            "pop" to listOf(1.5, 3.0, 4.0, 3.0, 1.0, -0.5, -1.0, 1.0, 2.5, 2.0),
            "rock" to listOf(4.0, 3.5, 2.5, 0.5, -1.5, -1.0, 1.5, 3.0, 4.0, 4.0),
            "jazz" to listOf(2.5, 2.0, 1.0, 1.5, -1.0, -1.5, 0.0, 1.5, 2.5, 3.0),
            "classical" to listOf(3.0, 2.5, 1.0, 0.0, -0.5, 0.0, 1.0, 2.0, 3.0, 3.5),
            "bass_boost" to listOf(7.0, 6.0, 4.0, 5.0, 3.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            "vocal" to listOf(-2.0, -1.0, 0.0, 1.5, 3.0, 4.0, 4.0, 3.0, 1.5, 0.0),
        )
        assertEquals(expected.size, EQ_PRESETS.size)
        for ((id, gains) in expected) {
            val preset = eqPreset(id) ?: error("missing preset $id")
            assertEquals("preset $id", gains, preset.gainsDb)
            val settings = DspSettings(
                eqEnabled = true,
                eqPreset = id,
                eqGainsDb = gains,
                loudnessEnabled = false,
            )
            val processor = DspProcessor(SAMPLE_RATE, settings)
            assertEquals(gains, processor.settings().eqGainsDb)
            assertEquals(id, processor.settings().eqPreset)
        }
        assertEquals(eqPreset("flat")!!.gainsDb, DspSettings().eqGainsDb)

        // Out-of-range and non-finite gains are normalized before reaching a filter.
        val dirty = DspSettings(
            eqEnabled = true,
            eqPreset = "no_such_preset",
            eqGainsDb = listOf(
                99.0, -99.0, Double.NaN, Double.POSITIVE_INFINITY,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            ),
            loudnessEnabled = false,
        )
        val processor = DspProcessor(SAMPLE_RATE, dirty)
        assertEquals("flat", processor.settings().eqPreset)
        assertEquals(12.0, processor.settings().eqGainsDb[0], 0.0)
        assertEquals(-12.0, processor.settings().eqGainsDb[1], 0.0)
        assertEquals(0.0, processor.settings().eqGainsDb[2], 0.0)
        assertEquals(0.0, processor.settings().eqGainsDb[3], 0.0)
        assertEquals(12.0, clampEqGain(42.0), 0.0)
    }

    // Desktop `loudness_limits_peaks_and_lowers_rms_for_a_large_sine`
    @Test
    fun loudness_limits_peaks_and_lowers_rms_for_a_large_sine() {
        val input = sine(1_000.0f, 0.8f, 2.0f)
        val processed = processMono(input, SAMPLE_RATE, loudnessOnly())
        val peak = processed.fold(0.0f) { acc, s -> maxOf(acc, abs(s)) }
        assertTrue("peak $peak", peak <= LOUDNESS_LIMIT + 1.0e-6f)
        assertTrue(peak <= 10.0f.pow(-1.0f / 20.0f) + 1.0e-6f)
        assertTrue(processed.all { it.isFinite() })

        val rawRms = rmsAfterSettle(input, 0.2f)
        val processedRms = rmsAfterSettle(processed, 0.2f)
        assertTrue("RMS did not drop enough: raw=$rawRms, processed=$processedRms", processedRms < rawRms * 0.8)
        assertTrue(abs(LOUDNESS_THRESHOLD - 10.0.pow(-12.0 / 20.0)) < 1.0e-12)
        val burst = FloatArray(256) { 2.0f }
        val out = processMono(burst, SAMPLE_RATE, loudnessOnly())
        assertTrue(out.all { abs(it) <= LOUDNESS_LIMIT + 1.0e-6f })
    }

    // Desktop `loudness_leaves_small_signals_essentially_unchanged`
    @Test
    fun loudness_leaves_small_signals_essentially_unchanged() {
        val input = sine(1_000.0f, 0.05f, 1.0f)
        val processed = processMono(input, SAMPLE_RATE, loudnessOnly())
        var maxDiff = 0.0f
        for (i in input.indices) maxDiff = maxOf(maxDiff, abs(input[i] - processed[i]))
        assertTrue("small signal changed by $maxDiff", maxDiff < 1.0e-6f)
        assertTrue(processed.all { it.isFinite() })
    }

    // Desktop `loudness_links_channels_and_limits_each_channel`
    @Test
    fun loudness_links_channels_and_limits_each_channel() {
        val count = SAMPLE_RATE
        val stereo = FloatArray(count * 2)
        for (i in 0 until count) {
            val t = i.toFloat() / SAMPLE_RATE.toFloat()
            stereo[i * 2] = 0.8f * sin(TAU * 1_000.0 * t.toDouble()).toFloat()
            stereo[i * 2 + 1] = 0.05f * sin(TAU * 62.0 * t.toDouble()).toFloat()
        }
        val settings = loudnessOnly()
        val processed = processInterleaved(stereo, SAMPLE_RATE, 2, settings)
        assertTrue(processed.all { it.isFinite() })

        var leftPeak = 0.0f
        var i = 0
        while (i < processed.size) {
            leftPeak = maxOf(leftPeak, abs(processed[i]))
            i += 2
        }
        assertTrue(leftPeak <= LOUDNESS_LIMIT + 1.0e-6f)

        val rightIn = stereo.filterIndexed { index, _ -> index % 2 == 1 }.toFloatArray()
        val rightOut = processed.filterIndexed { index, _ -> index % 2 == 1 }.toFloatArray()
        val skip = SAMPLE_RATE / 5
        val ratio = rms(rightOut.copyOfRange(skip, rightOut.size)) / rms(rightIn.copyOfRange(skip, rightIn.size))
        assertTrue("linked right channel was not compressed (ratio $ratio)", ratio < 0.8)
    }

    // Desktop `dsp_never_emits_non_finite_values_under_rapid_changes`
    @Test
    fun dsp_never_emits_non_finite_values_under_rapid_changes() {
        val count = SAMPLE_RATE
        val input = FloatArray(count) { i ->
            val t = i.toFloat() / SAMPLE_RATE.toFloat()
            (1.4f * sin(TAU * 62.0 * t.toDouble()) +
                0.9f * sin(TAU * 1_000.0 * t.toDouble()) +
                0.7f * sin(TAU * 8_000.0 * t.toDouble())).toFloat()
        }
        input[10] = Float.NaN
        input[11] = Float.POSITIVE_INFINITY

        val processor = DspProcessor(SAMPLE_RATE, DspSettings())
        val presets = listOf("flat", "pop", "rock", "jazz", "classical", "bass_boost", "vocal")
        var chunkIndex = 0
        var start = 0
        while (start < input.size) {
            val end = minOf(start + 480, input.size)
            val chunk = input.copyOfRange(start, end)
            val id = presets[chunkIndex % presets.size]
            val gains = eqPreset(id)!!.gainsDb
            processor.setSettings(
                DspSettings(
                    eqEnabled = chunkIndex % 3 != 0,
                    eqPreset = id,
                    eqGainsDb = gains,
                    loudnessEnabled = chunkIndex % 2 == 0,
                ),
            )
            if (chunkIndex == 7) processor.setSampleRate(44_100)
            processor.processFrame(chunk)
            assertTrue(
                "non-finite output after change $chunkIndex",
                chunk.all { it.isFinite() },
            )
            chunkIndex += 1
            start = end
        }
    }

    // Replaces desktop `dsp_source_applies_live_changes_and_tracks_metadata` at the pure processor level.
    @Test
    fun live_settings_change_applies_without_recreation_and_tap_sees_dsp_output() {
        val input = sine(1_000.0f, 0.2f, 1.0f)
        val tap = SpectrumTap()
        val processor = DspProcessor(SAMPLE_RATE, bypassSettings())
        val frame = FloatArray(1)

        val half = input.size / 2
        val firstHalf = FloatArray(half)
        for (i in 0 until half) {
            frame[0] = input[i]
            processor.processFrame(frame)
            firstHalf[i] = frame[0]
            tap.pushFrame(frame)
        }
        assertBitExact(input.copyOfRange(0, half), firstHalf)

        var settings = eqOnly(bandIndex(1_000.0f), 6.0)
        settings = settings.copy(loudnessEnabled = true)
        processor.setSettings(settings)
        val secondHalf = FloatArray(input.size - half)
        for (i in half until input.size) {
            frame[0] = input[i]
            processor.processFrame(frame)
            secondHalf[i - half] = frame[0]
            tap.pushFrame(frame)
        }
        assertTrue(secondHalf.all { it.isFinite() })
        val firstRms = rms(firstHalf.copyOfRange(4_000, firstHalf.size))
        val secondRms = rms(secondHalf.copyOfRange(1_000, secondHalf.size))
        assertTrue(
            "live boost was not applied: first=$firstRms, second=$secondRms",
            secondRms > firstRms * 1.25,
        )

        // The tap is fed after DSP and mono mixing.
        val snapshot = tap.snapshot(SAMPLE_RATE)
        val band = bandIndexForFrequency(1_000.0f)!!
        assertTrue("tap band=${snapshot[band]}", snapshot[band] > 0.4f)
        assertTrue(snapshot.all { it in 0.0f..1.0f })
        assertTrue(snapshot.any { it > 0.0f })

        // Seek-style reset clears processor state and tap.
        tap.clear()
        processor.reset()
        assertTrue(tap.isEmpty())
        frame[0] = 0.5f
        processor.processFrame(frame)
        assertTrue(frame[0].isFinite())
    }

    @Test
    fun settings_change_rebuilds_only_on_effective_eq_or_loudness_change() {
        val processor = DspProcessor(SAMPLE_RATE, DspSettings(eqEnabled = true, eqGainsDb = List(10) { 0.0 }))
        processor.processFrame(floatArrayOf(0.25f))
        // Changing non-effective metadata only keeps the transition state.
        processor.setSettings(DspSettings(eqEnabled = true, eqPreset = "pop", eqGainsDb = List(10) { 0.0 }))
        assertEquals("pop", processor.settings().eqPreset)
        // Effective gain change resets EQ state but stays finite.
        processor.setSettings(eqOnly(bandIndex(1_000.0f), 6.0))
        val frame = floatArrayOf(0.2f, -0.2f)
        processor.processFrame(frame)
        assertTrue(frame.all { it.isFinite() })
        assertTrue(processor.settings().eqEffective())
    }

    @Test
    fun stereo_eq_has_independent_channel_state() {
        val settings = eqOnly(bandIndex(62.0f), 6.0)
        val processor = DspProcessor(SAMPLE_RATE, settings)
        val left = sine(62.0f, 0.2f, 0.5f)
        val stereo = FloatArray(left.size * 2)
        for (i in left.indices) {
            stereo[i * 2] = left[i]
            stereo[i * 2 + 1] = 0.0f
        }
        processor.processInterleavedInPlace(stereo, 2)
        val rightOut = FloatArray(left.size) { stereo[it * 2 + 1] }
        assertTrue("silent right channel must stay silent", rightOut.all { abs(it) < 1.0e-6f })
        val leftOut = FloatArray(left.size) { stereo[it * 2] }
        val skip = SAMPLE_RATE / 10
        val gainDb = 20.0 * log10(rms(leftOut.copyOfRange(skip, leftOut.size)) / rms(left.copyOfRange(skip, left.size)))
        assertTrue("left gain $gainDb dB", gainDb > 3.5)
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val TAU = 2.0 * Math.PI
    }
}
