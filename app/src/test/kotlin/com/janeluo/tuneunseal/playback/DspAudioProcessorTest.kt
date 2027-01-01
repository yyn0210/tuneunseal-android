package com.janeluo.tuneunseal.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import com.janeluo.tuneunseal.model.DspSettings
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class DspAudioProcessorTest {

    private fun pcm16(sampleRate: Int, channels: Int, frames: Int, freq: Double = 440.0): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val value = (0.6 * sin(2.0 * PI * freq * i / sampleRate)).toFloat()
            val sample = (value * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            for (c in 0 until channels) buffer.putShort(sample)
        }
        buffer.flip()
        return buffer
    }

    private fun configure(
        processor: DspAudioProcessor,
        sampleRate: Int = 44_100,
        channels: Int = 2,
        encoding: Int = C.ENCODING_PCM_16BIT,
    ) {
        processor.configure(AudioFormat(sampleRate, channels, encoding))
        processor.flush()
    }

    private fun collect(processor: DspAudioProcessor, input: ByteBuffer): ByteArray {
        processor.queueInput(input)
        val out = processor.output
        val bytes = ByteArray(out.remaining())
        out.get(bytes)
        return bytes
    }

    @Test
    fun defaultBypass_isBitExactAndStillFeedsSpectrum() {
        val processor = DspAudioProcessor()
        configure(processor)
        assertEquals(C.ENCODING_PCM_16BIT, processor.configuredEncoding)
        assertEquals(44_100, processor.configuredSampleRate)
        assertEquals(2, processor.configuredChannelCount)
        assertTrue(processor.isActive)

        val input = pcm16(44_100, 2, 4096)
        val expected = ByteArray(input.remaining())
        input.duplicate().get(expected)
        val output = collect(processor, input)

        assertArrayEquals(expected, output)
        val spectrum = processor.spectrumFeed.snapshot(playing = true)
        assertTrue("bypassed PCM should still drive the spectrum tap", spectrum.any { it > 0.0f })
    }

    @Test
    fun flacPresetChangesPcmWhileBypassDoesNot() {
        val processor = DspAudioProcessor()
        configure(processor)
        processor.setDspSettings(DspSettings().copy(eqEnabled = true, eqPreset = "rock", eqGainsDb = listOf(4.0, 3.5, 2.5, 0.5, -1.5, -1.0, 1.5, 3.0, 4.0, 4.0)))
        val input = pcm16(44_100, 1, 2048)
        val original = ByteArray(input.remaining())
        input.duplicate().get(original)
        val output = collect(processor, input)
        assertFalse("EQ must alter the PCM samples", original.contentEquals(output))
        assertEquals(original.size, output.size)
    }

    @Test
    fun loudnessOnly_changesPcm() {
        val processor = DspAudioProcessor()
        configure(processor)
        processor.setDspSettings(DspSettings(loudnessEnabled = true))
        val input = pcm16(44_100, 2, 1024)
        val original = ByteArray(input.remaining())
        input.duplicate().get(original)
        val output = collect(processor, input)
        assertFalse(original.contentEquals(output))
        assertEquals(original.size, output.size)
    }

    @Test
    fun settingsChangeBetweenBuffers_takesEffectLive() {
        val processor = DspAudioProcessor()
        configure(processor)
        val first = pcm16(44_100, 1, 1024)
        val firstExpected = ByteArray(first.remaining())
        first.duplicate().get(firstExpected)
        assertArrayEquals(firstExpected, collect(processor, first))

        processor.setDspSettings(DspSettings().copy(eqPreset = "pop", eqGainsDb = listOf(1.5, 3.0, 4.0, 3.0, 1.0, -0.5, -1.0, 1.0, 2.5, 2.0)))
        val second = pcm16(44_100, 1, 1024)
        assertFalse(firstExpected.contentEquals(collect(processor, second)))
    }

    @Test
    fun flush_resetsFilterStateClearsSpectrumAndKeepsFormat() {
        val processor = DspAudioProcessor()
        configure(processor)
        val pop = DspSettings().copy(eqPreset = "pop", eqGainsDb = listOf(1.5, 3.0, 4.0, 3.0, 1.0, -0.5, -1.0, 1.0, 2.5, 2.0))
        processor.setDspSettings(pop)

        val first = collect(processor, pcm16(44_100, 1, 512))
        assertTrue(processor.spectrumFeed.snapshot(playing = true).any { it > 0.0f })

        processor.flush()
        assertTrue(processor.isActive)
        assertEquals(C.ENCODING_PCM_16BIT, processor.configuredEncoding)
        assertFalse(processor.spectrumFeed.snapshot(playing = true).any { it > 0.0f })

        val second = collect(processor, pcm16(44_100, 1, 512))
        assertArrayEquals("flush must zero filter state for an identical buffer", first, second)
    }

    @Test
    fun floatPcm_isAcceptedAndProcessed() {
        val processor = DspAudioProcessor()
        configure(processor, encoding = C.ENCODING_PCM_FLOAT)
        processor.setDspSettings(DspSettings(loudnessEnabled = true))
        val buffer = ByteBuffer.allocateDirect(256 * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 256) {
            buffer.putFloat((0.5 * sin(2.0 * PI * 440.0 * i / 44_100.0)).toFloat())
        }
        buffer.flip()
        val out = collect(processor, buffer)
        assertEquals(256 * 4, out.size)
        val decoded = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        var nonZero = 0
        while (decoded.remaining() >= 4) {
            if (decoded.getFloat() != 0.0f) nonZero += 1
        }
        assertTrue(nonZero > 0)
    }

    @Test
    fun unsupportedEncoding_throwsUnhandled() {
        val processor = DspAudioProcessor()
        assertThrows(UnhandledAudioFormatException::class.java) {
            processor.configure(AudioFormat(44_100, 2, C.ENCODING_PCM_24BIT))
        }
    }

    @Test
    fun emptyInput_producesNoOutput() {
        val processor = DspAudioProcessor()
        configure(processor)
        val out = collect(processor, ByteBuffer.allocateDirect(0))
        assertEquals(0, out.size)
    }
}
