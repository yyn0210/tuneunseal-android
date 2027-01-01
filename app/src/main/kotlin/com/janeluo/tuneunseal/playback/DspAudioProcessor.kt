package com.janeluo.tuneunseal.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.janeluo.tuneunseal.model.DspSettings
import com.janeluo.tuneunseal.playback.dsp.DspProcessor
import com.janeluo.tuneunseal.playback.dsp.SpectrumFeed
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Symmetric 16-bit PCM decode: -32768 → -1.0, 0 → 0.0, 32767 → 32767/32768. */
internal fun pcm16ToFloat(sample: Short): Float = sample / 32768.0f

/**
 * Symmetric 16-bit PCM encode: `value * 32768`, rounded and clamped to the
 * full int16 range `[-32768, 32767]` so `-32768`/`32767` round-trip exactly.
 */
internal fun floatToPcm16(value: Float): Short {
    val clean = if (value.isFinite()) value else 0.0f
    val scaled = clean * 32768.0f
    val rounded = if (scaled >= 32767.0f) {
        32767
    } else if (scaled <= -32768.0f) {
        -32768
    } else {
        scaled.roundToInt()
    }
    return rounded.toShort()
}

/**
 * Media3 [androidx.media3.common.audio.AudioProcessor] adapter for the pure
 * [DspProcessor] chain and the post-DSP spectrum tap.
 *
 * - Sits in `DefaultAudioSink`'s audio processor chain (before Sonic), so
 *   speed/pitch handling and A/V sync semantics stay unchanged.
 * - Accepts 16-bit PCM (the format Media3's pipeline delivers after its
 *   built-in `ToInt16PcmAudioProcessor`) and float PCM (for direct tests /
 *   float sources). Output format always equals input format.
 * - When EQ is disabled (or all gains are 0 dB) and loudness is off and every
 *   transition ramp has settled, the input bytes are copied to the output
 *   unchanged — bit-exact bypass — while the spectrum tap still samples the
 *   same PCM. During a 10 ms transition ramp the DspProcessor keeps running
 *   so toggling effects never produces a sample step.
 * - Settings are published from the main thread through a volatile field,
 *   already sanitized there, and picked up on the audio thread between
 *   buffers. Spectrum samples are mixed to mono into a preallocated buffer
 *   and committed to [SpectrumFeed] in batches (one short lock per chunk),
 *   never per frame.
 */
@OptIn(UnstableApi::class)
class DspAudioProcessor(
    val spectrumFeed: SpectrumFeed = SpectrumFeed(),
) : BaseAudioProcessor() {

    @Volatile
    private var pendingSettings: DspSettings = DspSettings()

    private var processor: DspProcessor? = null
    private var frameScratch = FloatArray(0)
    private var spectrumMonoScratch = FloatArray(0)
    private var encoding: Int = C.ENCODING_INVALID

    /** Last PCM encoding accepted by [onConfigure] (for diagnostics/tests). */
    val configuredEncoding: Int get() = encoding

    /** Last sample rate passed to [onConfigure]. */
    @Volatile
    var configuredSampleRate: Int = 0
        private set

    /** Last channel count passed to [onConfigure]. */
    @Volatile
    var configuredChannelCount: Int = 0
        private set

    /** Publishes new settings for the next audio buffer (main thread safe). */
    fun setDspSettings(settings: DspSettings) {
        pendingSettings = settings.sanitized()
    }

    fun dspSettings(): DspSettings = pendingSettings

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        if (inputAudioFormat.channelCount <= 0 || inputAudioFormat.sampleRate <= 0) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        encoding = inputAudioFormat.encoding
        configuredSampleRate = inputAudioFormat.sampleRate
        configuredChannelCount = inputAudioFormat.channelCount
        processor = DspProcessor(inputAudioFormat.sampleRate, pendingSettings)
        frameScratch = FloatArray(inputAudioFormat.channelCount)
        spectrumMonoScratch = FloatArray(SPECTRUM_CHUNK_FRAMES)
        spectrumFeed.configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun onFlush() {
        // Seek / track change: clear filter and compressor state, never format.
        processor?.reset()
        spectrumFeed.clear()
    }

    override fun onReset() {
        processor = null
        encoding = C.ENCODING_INVALID
        frameScratch = FloatArray(0)
        spectrumMonoScratch = FloatArray(0)
        spectrumFeed.clear()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return
        val p = processor ?: run {
            // Not configured: forward the input untouched.
            val passthrough = replaceOutputBuffer(remaining)
            passthrough.put(inputBuffer)
            passthrough.flip()
            return
        }
        val channels = configuredChannelCount.coerceAtLeast(1)
        val bytesPerSample = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val frameSize = bytesPerSample * channels
        val usable = remaining - (remaining % frameSize)
        val output = replaceOutputBuffer(remaining)
        output.order(ByteOrder.LITTLE_ENDIAN)
        val start = inputBuffer.position()
        val input = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        input.limit(start + usable)

        if (usable > 0) {
            val settings = pendingSettings
            p.setSanitizedSettings(settings)
            val bypass = p.isBypassing()
            val frame = frameScratch
            val mono = spectrumMonoScratch
            var monoCount = 0
            var pos = start
            val end = start + usable
            while (pos < end) {
                var sum = 0.0f
                if (encoding == C.ENCODING_PCM_FLOAT) {
                    for (c in 0 until channels) frame[c] = input.getFloat(pos + c * 4)
                } else {
                    for (c in 0 until channels) frame[c] = pcm16ToFloat(input.getShort(pos + c * 2))
                }
                if (!bypass) {
                    p.processFrame(frame)
                }
                for (c in 0 until channels) {
                    val sample = frame[c]
                    sum += if (sample.isFinite()) sample else 0.0f
                }
                if (!bypass) {
                    if (encoding == C.ENCODING_PCM_FLOAT) {
                        for (c in 0 until channels) output.putFloat(frame[c])
                    } else {
                        for (c in 0 until channels) output.putShort(floatToPcm16(frame[c]))
                    }
                }
                mono[monoCount] = sum / channels
                monoCount += 1
                if (monoCount == mono.size) {
                    spectrumFeed.pushMonoBatch(mono, monoCount)
                    monoCount = 0
                }
                pos += frameSize
            }
            if (monoCount > 0) {
                spectrumFeed.pushMonoBatch(mono, monoCount)
            }
            if (bypass) {
                // Bit-exact bypass: copy the original bytes after sampling the
                // PCM for the spectrum tap (output bytes are untouched).
                val copy = inputBuffer.duplicate()
                copy.position(start)
                copy.limit(start + usable)
                output.put(copy)
            }
        }
        // Preserve any trailing partial frame bytes unchanged (defensive;
        // Media3 delivers frame-aligned buffers).
        val tail = remaining - usable
        if (tail > 0) {
            val tailBytes = inputBuffer.duplicate()
            tailBytes.position(start + usable)
            tailBytes.limit(start + remaining)
            output.put(tailBytes)
        }
        inputBuffer.position(start + remaining)
        output.flip()
    }

    private companion object {
        /** Mono spectrum samples batched between short ring-buffer locks. */
        const val SPECTRUM_CHUNK_FRAMES = 2048
    }
}
