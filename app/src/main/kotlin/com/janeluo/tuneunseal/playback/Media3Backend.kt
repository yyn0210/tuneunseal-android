package com.janeluo.tuneunseal.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import android.os.Looper
import com.janeluo.tuneunseal.model.DspSettings
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.playback.dsp.SpectrumFeed
import java.io.File
import java.io.FileNotFoundException

/**
 * Production [PlaybackBackend] backed by Media3/ExoPlayer.
 *
 * - SAF `content://` URIs and `file://`/absolute paths are passed through to
 *   ExoPlayer; M1 holds the persisted SAF grants.
 * - D5: `PlaybackParameters(speed, pitch = 1.0f)` preserves pitch when speed
 *   changes (desktop shifts pitch; recorded in `docs/parity-differences.md`).
 * - Audio focus and becoming-noisy are handled by [PlaybackController] via
 *   `AudioManager` so focus loss / headphone unplug pause the engine and surface
 *   a UI notice (ExoPlayer's own handlers are disabled).
 * - Load never probes the source on the calling (main) thread: ExoPlayer's
 *   asynchronous errors are mapped through [mapMedia3Error] (a missing SAF or
 *   file source arrives as `ERROR_CODE_IO_FILE_NOT_FOUND` /
 *   `ERROR_CODE_IO_UNSPECIFIED` with a `FileNotFoundException` cause, denied
 *   access as `ERROR_CODE_IO_NO_PERMISSION` / `SecurityException`). The only
 *   source probe is [sourceExists], used by startup session sanitization on
 *   [PlaybackStorage]'s serial IO executor and guarded against main-thread use.
 * - Errors are mapped to [PlaybackError] for localized UI copy; no exception
 *   escapes to the service.
 */
@OptIn(UnstableApi::class)
class Media3Backend(
    private val context: Context,
) : PlaybackBackend {

    private var player: ExoPlayer? = null
    private var pendingError: PlaybackError? = null

    /** Audio-thread DSP/spectrum adapter shared by every ExoPlayer instance. */
    private val dspProcessor = DspAudioProcessor()

    /** Spectrum ring buffer fed post-DSP on the audio thread. */
    val spectrumFeed: SpectrumFeed get() = dspProcessor.spectrumFeed

    private val listener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            pendingError = mapError(error)
        }
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val created = ExoPlayer.Builder(context)
            .setRenderersFactory(DspRenderersFactory(context, dspProcessor))
            .setAudioAttributes(attrs, /* handleAudioFocus = */ false)
            .setHandleAudioBecomingNoisy(false)
            // B8: local-playback wake mode uses the declared WAKE_LOCK
            // permission for a CPU partial wake lock scoped to local files
            // (ExoPlayer's WAKE_MODE_LOCAL does not acquire a Wi-Fi lock).
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        created.addListener(listener)
        player = created
        return created
    }

    override fun load(item: QueueItem): PlaybackError? {
        pendingError = null
        val uri = resolveUri(item.path)
        // No synchronous source probe here: `prepare()` is asynchronous and
        // missing/denied sources surface through `onPlayerError` -> mapError.
        return try {
            val p = ensurePlayer()
            p.stop()
            p.setMediaItem(
                MediaItem.Builder()
                    .setMediaId(item.id)
                    .setUri(uri)
                    .build(),
            )
            p.prepare()
            p.setPlaybackParameters(PlaybackParameters(1.0f, 1.0f))
            null
        } catch (_: SecurityException) {
            PlaybackError.PERMISSION_DENIED
        } catch (_: Exception) {
            PlaybackError.LOAD_FAILED
        }
    }

    override fun play(): PlaybackError? = try {
        val p = ensurePlayer()
        p.play()
        null
    } catch (_: Exception) {
        PlaybackError.PLAYBACK_FAILED
    }

    override fun pause(): PlaybackError? = try {
        player?.pause()
        null
    } catch (_: Exception) {
        PlaybackError.PLAYBACK_FAILED
    }

    override fun seekTo(positionMs: Long): PlaybackError? = try {
        player?.seekTo(positionMs.coerceAtLeast(0L))
        null
    } catch (_: Exception) {
        PlaybackError.SEEK_FAILED
    }

    override fun stop(): PlaybackError? = try {
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
        pendingError = null
        null
    } catch (_: Exception) {
        PlaybackError.PLAYBACK_FAILED
    }

    override fun setSpeed(speed: Double) {
        // D5: preserve pitch (pitch = 1.0f); only playback speed changes.
        val params = PlaybackParameters(speed.toFloat(), 1.0f)
        player?.setPlaybackParameters(params)
    }

    override fun setVolume(volume: Float) {
        player?.volume = volume.coerceIn(0f, 1f)
    }

    override fun setDsp(settings: DspSettings) {
        dspProcessor.setDspSettings(settings)
    }

    /**
     * Current 32-band spectrum snapshot; all zeros while not playing.
     * [playing] must be read on the main thread by the caller; the FFT itself
     * only touches the thread-safe [dspProcessor] spectrum ring and can run on
     * a background dispatcher.
     */
    fun spectrumSnapshot(playing: Boolean): FloatArray =
        dspProcessor.spectrumFeed.snapshot(playing)

    /** Clears the spectrum history immediately (pause/stop/skip). */
    fun clearSpectrum() {
        dspProcessor.spectrumFeed.clear()
    }

    override fun positionMs(): Long {
        val p = player ?: return 0L
        return p.currentPosition.coerceAtLeast(0L)
    }

    override fun durationMs(): Long {
        val p = player ?: return 0L
        val d = p.duration
        return if (d == C.TIME_UNSET || d <= 0L) 0L else d
    }

    override fun isPlaying(): Boolean = player?.isPlaying == true

    override fun isBuffering(): Boolean =
        player?.playbackState == Player.STATE_BUFFERING

    override fun isFinished(): Boolean =
        player?.playbackState == Player.STATE_ENDED

    override fun consumeError(): PlaybackError? {
        val err = pendingError
        pendingError = null
        return err
    }

    override fun release() {
        player?.removeListener(listener)
        player?.release()
        player = null
        pendingError = null
        dspProcessor.spectrumFeed.clear()
    }

    fun resolveUri(path: String): Uri {
        val parsed = Uri.parse(path)
        return if (parsed.scheme == null) Uri.fromFile(File(path)) else parsed
    }

    /**
     * Startup session cleanup probe: true when the source can still be opened.
     *
     * Runs only on [PlaybackStorage]'s serial IO executor (never on the main
     * thread) during startup session sanitization. Playback load paths
     * (play/next/previous/jump/retry/natural end) must never call this.
     */
    fun sourceExists(path: String): Boolean {
        checkNotMainThread(
            isMainThread = Looper.myLooper() == Looper.getMainLooper(),
            operation = "Media3Backend.sourceExists",
        )
        return checkSource(resolveUri(path)) == null
    }

    private fun checkSource(uri: Uri): PlaybackError? = when (uri.scheme) {
        "file" -> {
            val file = uri.path?.let { File(it) }
            if (file == null || !file.exists() || !file.canRead()) PlaybackError.MISSING_SOURCE else null
        }
        "content" -> try {
            val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
            if (afd == null) {
                PlaybackError.MISSING_SOURCE
            } else {
                afd.close()
                null
            }
        } catch (_: SecurityException) {
            PlaybackError.PERMISSION_DENIED
        } catch (_: java.io.FileNotFoundException) {
            PlaybackError.MISSING_SOURCE
        } catch (_: Exception) {
            PlaybackError.LOAD_FAILED
        }
        else -> null
    }

    private fun mapError(error: PlaybackException): PlaybackError =
        mapMedia3Error(error.errorCode, error.cause)
}

/**
 * Asserts that a source probe never runs on the main thread. Extracted as a
 * pure function so the guard itself is JVM-testable.
 */
internal fun checkNotMainThread(isMainThread: Boolean, operation: String) {
    check(!isMainThread) { "$operation must not run on the main thread" }
}

/**
 * Maps a Media3 `PlaybackException` code plus its cause chain to a
 * user-facing [PlaybackError]. Cause-based fallbacks cover platforms that
 * report a missing/denied SAF document under `ERROR_CODE_IO_UNSPECIFIED`
 * (or another generic code) with a `FileNotFoundException` /
 * `SecurityException` cause.
 */
internal fun mapMedia3Error(errorCode: Int, cause: Throwable?): PlaybackError {
    fun causeError(): PlaybackError? {
        var cursor = cause
        var depth = 0
        while (cursor != null && depth < 16) {
            when (cursor) {
                is SecurityException -> return PlaybackError.PERMISSION_DENIED
                is FileNotFoundException -> return PlaybackError.MISSING_SOURCE
                // API 34 DocumentsProvider/FileSystemProvider wraps the SAF
                // FileNotFoundException in an IllegalArgumentException whose
                // message carries the exception text ("...: java.io.FileNotFoundException:
                // Missing file ...") without preserving it as a cause.
                is IllegalArgumentException -> {
                    val message = cursor.message.orEmpty()
                    if (message.contains("FileNotFoundException")) {
                        return PlaybackError.MISSING_SOURCE
                    }
                    if (message.contains("SecurityException") || message.contains("Permission Denial")) {
                        return PlaybackError.PERMISSION_DENIED
                    }
                }
            }
            val next = cursor.cause
            if (next === cursor) break
            cursor = next
            depth += 1
        }
        return null
    }
    return when (errorCode) {
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> PlaybackError.MISSING_SOURCE
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> PlaybackError.PERMISSION_DENIED
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED ->
            causeError() ?: PlaybackError.LOAD_FAILED
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        -> PlaybackError.LOAD_FAILED
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        -> PlaybackError.UNSUPPORTED_FORMAT
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        -> PlaybackError.PLAYBACK_FAILED
        else -> causeError() ?: PlaybackError.PLAYBACK_FAILED
    }
}
