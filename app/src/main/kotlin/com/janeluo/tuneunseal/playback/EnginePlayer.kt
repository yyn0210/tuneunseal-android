package com.janeluo.tuneunseal.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.janeluo.tuneunseal.model.QueueItem

/**
 * Media3 [Player] adapter that exposes the pure [com.janeluo.tuneunseal.playback.PlaybackEngine]
 * to a `MediaSession` (notifications, lock screen, media keys, external
 * controllers). All transport commands are routed back into the engine so
 * queue semantics, sleep timer, session persistence and D5 pitch handling stay
 * in one place.
 *
 * Mapping:
 * - play/pause -> `engine.play()/pause()` (through [PlaybackController] with
 *   audio focus handling);
 * - stop -> [PlaybackEngine.stop] (clears position, keeps the queue/current);
 * - next/previous seek commands -> `engine.next()/previous()` regardless of
 *   the engine's real repeat mode (the adapter reports `REPEAT_MODE_ALL` only
 *   so Media3 always routes navigation commands to the engine);
 * - seek-to-media-item -> `engine.jumpTo(index)`;
 * - in-item seeks -> `engine.seek(positionMs)`;
 * - playback parameters -> `engine.setSpeed(speed)` (D5 pitch stays 1.0);
 * - volume -> `engine.setVolume(volume)`.
 */
@OptIn(UnstableApi::class)
internal class EnginePlayer(
    private val controller: PlaybackController,
) : SimpleBasePlayer(Looper.getMainLooper()) {

    override fun getState(): State {
        val snapshot = controller.engine.snapshot()
        val queue = snapshot.queue
        val builder = State.Builder()
            .setAvailableCommands(AVAILABLE_COMMANDS)
            .setRepeatMode(Player.REPEAT_MODE_ALL)
            .setShuffleModeEnabled(false)
            .setPlaybackParameters(PlaybackParameters(safeSpeed(snapshot.speed), 1.0f))
            .setVolume(if (snapshot.muted) 0f else snapshot.volume.coerceIn(0f, 1f))
            .setSeekBackIncrementMs(SEEK_INCREMENT_MS)
            .setSeekForwardIncrementMs(SEEK_INCREMENT_MS)
            // Always route "previous" to the engine's previous-track action
            // (restarting the current item when >3s is handled by the UI).
            .setMaxSeekToPreviousPositionMs(Long.MAX_VALUE)

        val current = snapshot.current
        if (queue.isEmpty() || current == null) {
            return builder
                .setPlaylist(emptyList())
                .setCurrentMediaItemIndex(0)
                .setPlaybackState(Player.STATE_IDLE)
                .setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setIsLoading(false)
                .setContentPositionMs(0L)
                .build()
        }

        val currentIndex = (snapshot.queueIndex ?: 0).coerceIn(0, queue.lastIndex)
        val playlist = queue.mapIndexed { index, item ->
            val durationMs = if (index == currentIndex && snapshot.durationMs > 0L) {
                snapshot.durationMs
            } else {
                item.durationMs
            }
            mediaItemData(item, index, durationMs)
        }
        val playbackState = when {
            snapshot.isPlaying && snapshot.isBuffering -> Player.STATE_BUFFERING
            snapshot.isPlaying -> Player.STATE_READY
            snapshot.isLoaded -> Player.STATE_READY
            else -> Player.STATE_IDLE
        }
        val reason = when (snapshot.interruption) {
            PlaybackInterruption.FOCUS_LOSS,
            PlaybackInterruption.FOCUS_LOSS_TRANSIENT,
            PlaybackInterruption.FOCUS_DENIED,
            -> Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
            PlaybackInterruption.HEADPHONE_DISCONNECTED ->
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
            null -> Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
        }
        return builder
            .setPlaylist(playlist)
            .setCurrentMediaItemIndex(currentIndex)
            .setPlaybackState(playbackState)
            .setPlayWhenReady(snapshot.isPlaying, reason)
            .setIsLoading(playbackState == Player.STATE_BUFFERING)
            .setContentPositionMs(snapshot.positionMs.coerceAtLeast(0L))
            .build()
    }

    private fun mediaItemData(item: QueueItem, index: Int, durationMs: Long): MediaItemData {
        val title = controller.displayTitle(item)
        val artist = item.artist.ifBlank { controller.unknownArtist() }
        val album = item.album.ifBlank { controller.unknownAlbum() }
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)
            .setDisplayTitle(title)
            .setSubtitle(artist)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .build()
        val mediaItem = MediaItem.Builder()
            .setMediaId(item.id)
            .setUri(controller.mediaUri(item.path))
            .setMediaMetadata(metadata)
            .build()
        val durationUs = if (durationMs > 0L) durationMs * 1_000L else C.TIME_UNSET
        return MediaItemData.Builder(index.toLong())
            .setMediaItem(mediaItem)
            .setMediaMetadata(metadata)
            .setDurationUs(durationUs)
            .setDefaultPositionUs(0L)
            .setIsSeekable(true)
            .setIsDynamic(false)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        controller.onExternalPlayWhenReady(playWhenReady)
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleStop(): ListenableFuture<*> {
        controller.onExternalStop()
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()

    /** Public bridge for [PlaybackController] to publish structural state changes. */
    fun refreshState() {
        invalidateState()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> =
        Futures.immediateVoidFuture()

    override fun handleSetShuffleModeEnabled(enabled: Boolean): ListenableFuture<*> =
        Futures.immediateVoidFuture()

    override fun handleSetPlaybackParameters(parameters: PlaybackParameters): ListenableFuture<*> {
        controller.onExternalSpeed(parameters.speed.toDouble())
        return Futures.immediateVoidFuture()
    }

    override fun handleSetVolume(volume: Float): ListenableFuture<*> {
        controller.onExternalVolume(volume)
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, command: Int): ListenableFuture<*> {
        controller.onExternalSeek(mediaItemIndex, positionMs, command)
        return Futures.immediateVoidFuture()
    }

    private fun safeSpeed(speed: Double): Float =
        if (speed.isFinite() && speed > 0.0) speed.toFloat() else 1.0f

    companion object {
        private const val SEEK_INCREMENT_MS = 10_000L

        private val AVAILABLE_COMMANDS: Player.Commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SET_SPEED_AND_PITCH,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_MEDIA_ITEMS_METADATA,
                Player.COMMAND_GET_AUDIO_ATTRIBUTES,
                Player.COMMAND_GET_VOLUME,
                Player.COMMAND_SET_VOLUME,
            )
            .build()
    }
}
