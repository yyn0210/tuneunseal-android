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

/**
 * Media3 [androidx.media3.common.audio.AudioProcessor] adapter for the pure
 * [DspProcessor] chain and the post-DSP spectrum tap.
 *
 * - Sits in `DefaultAudioSink`'s audio processor chain (before Sonic), so
 *   speed/pitch handling and A/V sync semantics stay unchanged.
 * - Accepts 16-bit PCM (the format Media3's pipeline delivers after its
 *   built-in `ToInt16PcmAudioProcessor`) and float PCM (for direct tests /
 *   float sources). Output format always equals input format.
 * - When EQ is disabled (or all gains are 0 dB) and loudness is off, the input
 *   bytes are copied to the output unchanged — bit-exact bypass — while the
 *   spectrum tap still samples the same PCM.
 * - Settings are published from the main thread through a volatile field and
 *   picked up on the audio thread between buffers (thread-safe, lock-free on
 *   the audio path except the short spectrum ring-buffer lock).
 */
@OptIn(UnstableApi::class)
class DspAudioProcessor(
    val spectrumFeed: SpectrumFeed = SpectrumFeed(),
) : BaseAudioProcessor() {

    @Volatile
    private var pendingSettings: DspSettings = DspSettings()

    private var processor: DspProcessor? = null
    private var frameScratch = FloatArray(0)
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
            val settings = pendingSettings.sanitized()
            p.setSettings(settings)
            val active = settings.eqEffective() || settings.loudnessEnabled
            val frame = frameScratch
            if (!active) {
                // Bit-exact bypass: copy the original bytes, sample the PCM
                // for the spectrum tap only (output bytes are untouched).
                var pos = start
                val end = start + usable
                while (pos < end) {
                    if (encoding == C.ENCODING_PCM_FLOAT) {
                        for (c in 0 until channels) frame[c] = input.getFloat(pos + c * 4)
                    } else {
                        for (c in 0 until channels) frame[c] = input.getShort(pos + c * 2) / 32768.0f
                    }
                    spectrumFeed.pushFrame(frame, channels)
                    pos += frameSize
                }
                val copy = inputBuffer.duplicate()
                copy.position(start)
                copy.limit(start + usable)
                output.put(copy)
            } else {
                var pos = start
                val end = start + usable
                while (pos < end) {
                    if (encoding == C.ENCODING_PCM_FLOAT) {
                        for (c in 0 until channels) frame[c] = input.getFloat(pos + c * 4)
                        p.processFrame(frame)
                        for (c in 0 until channels) output.putFloat(frame[c])
                    } else {
                        for (c in 0 until channels) frame[c] = input.getShort(pos + c * 2) / 32768.0f
                        p.processFrame(frame)
                        for (c in 0 until channels) {
                            val clean = if (frame[c].isFinite()) frame[c] else 0.0f
                            val clamped = clean.coerceIn(-1.0f, 1.0f)
                            output.putShort((clamped * 32767.0f).roundToInt().toShort())
                        }
                    }
                    spectrumFeed.pushFrame(frame, channels)
                    pos += frameSize
                }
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
}
