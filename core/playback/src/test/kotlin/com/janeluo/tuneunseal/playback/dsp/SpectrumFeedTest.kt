package com.janeluo.tuneunseal.playback.dsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SpectrumFeedTest {

    private fun sine(sampleRate: Int, frequency: Double, count: Int, amplitude: Double = 0.6): FloatArray =
        FloatArray(count) { i -> (amplitude * sin(2.0 * PI * frequency * i / sampleRate)).toFloat() }

    private fun pushSamples(feed: SpectrumFeed, samples: FloatArray, channels: Int = 1) {
        val frame = FloatArray(channels)
        for (sample in samples) {
            frame[0] = sample
            for (c in 1 until channels) frame[c] = sample
            feed.pushFrame(frame, channels)
        }
    }

    @Test
    fun sineWave_mapsToExpectedBandAndPeaksNearTarget() {
        val feed = SpectrumFeed()
        feed.configure(44_100, 1)
        val targetHz = 1_000.0
        pushSamples(feed, sine(44_100, targetHz, FFT_SIZE))
        val levels = feed.snapshot(playing = true)
        assertEquals(SPECTRUM_BANDS, levels.size)
        val expectedBand = bandIndexForFrequency(targetHz.toFloat())!!
        val loudest = levels.indices.maxByOrNull { levels[it] }!!
        assertEquals(expectedBand, loudest)
        assertTrue("expected a strong band level, got ${levels[loudest]}", levels[loudest] > 0.5f)
        for (level in levels) {
            assertTrue(level.isFinite() && level in 0.0f..1.0f)
        }
    }

    @Test
    fun silenceAndEmptyInput_produceAllZero() {
        val feed = SpectrumFeed()
        feed.configure(44_100, 2)
        assertTrue(feed.snapshot(playing = true).all { it == 0.0f })
        pushSamples(feed, FloatArray(FFT_SIZE), channels = 2)
        assertTrue(feed.snapshot(playing = true).all { it == 0.0f })
    }

    @Test
    fun fewerThanFftSizeSamples_areZeroPadded() {
        val feed = SpectrumFeed()
        feed.configure(44_100, 1)
        pushSamples(feed, sine(44_100, 4_000.0, 512))
        val levels = feed.snapshot(playing = true)
        val expectedBand = bandIndexForFrequency(4_000f)!!
        assertEquals(expectedBand, levels.indices.maxByOrNull { levels[it] })
        assertTrue(levels.any { it > 0.0f })
    }

    @Test
    fun pausedOrStopped_returnsZerosAndClearsHistory() {
        val feed = SpectrumFeed()
        feed.configure(48_000, 2)
        pushSamples(feed, sine(48_000, 2_000.0, FFT_SIZE), channels = 2)
        assertTrue(feed.snapshot(playing = true).any { it > 0.0f })
        // Paused -> all zeros ...
        assertArrayEquals(FloatArray(SPECTRUM_BANDS), feed.snapshot(playing = false), 0.0f)
        // ... and history is cleared, so resuming without new audio stays silent.
        assertArrayEquals(FloatArray(SPECTRUM_BANDS), feed.snapshot(playing = true), 0.0f)
    }

    @Test
    fun batchPush_matchesPerFramePushAndSupportsWrapAround() {
        val samples = sine(44_100, 1_000.0, FFT_SIZE * 3)
        val batched = SpectrumFeed()
        batched.configure(44_100, 1)
        batched.pushMonoBatch(samples, samples.size)

        val perFrame = SpectrumFeed()
        perFrame.configure(44_100, 1)
        pushSamples(perFrame, samples)

        assertArrayEquals(perFrame.snapshot(playing = true), batched.snapshot(playing = true), 0.0f)
        assertTrue(batched.snapshot(playing = true).any { it > 0.5f })
        batched.clear()
        assertArrayEquals(FloatArray(SPECTRUM_BANDS), batched.snapshot(playing = true), 0.0f)
    }

    @Test
    fun reconfigure_clearsHistoryAndUpdatesSampleRate() {
        val feed = SpectrumFeed()
        feed.configure(48_000, 2)
        assertEquals(48_000, feed.sampleRate)
        pushSamples(feed, sine(48_000, 1_000.0, FFT_SIZE), channels = 2)
        assertTrue(feed.snapshot(playing = true).any { it > 0.0f })
        feed.configure(44_100, 1)
        assertEquals(44_100, feed.sampleRate)
        assertArrayEquals(FloatArray(SPECTRUM_BANDS), feed.snapshot(playing = true), 0.0f)
    }
}
