package com.janeluo.tuneunseal.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink

/**
 * Media3 renderers factory that inserts [DspAudioProcessor] into
 * `DefaultAudioSink`'s audio processor chain (before Sonic). Float output is
 * deliberately left at Media3's default (`false`) so every linear PCM source
 * is converted to 16-bit by Media3's built-in `ToInt16PcmAudioProcessor`
 * before reaching the chain — Media3 1.8 bypasses the processor chain on its
 * high-resolution float path, which would silently skip the equalizer.
 */
@OptIn(UnstableApi::class)
internal class DspRenderersFactory(
    context: Context,
    private val dspProcessor: DspAudioProcessor,
) : DefaultRenderersFactory(context) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink? = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioProcessors(arrayOf<AudioProcessor>(dspProcessor))
        .build()
}
