package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.model.SessionState

/** One-shot runtime events emitted by [PlaybackEngine] for transient UI notices. */
enum class PlaybackEvent {
    /** A sleep countdown reached its deadline; playback was paused keeping position. */
    SLEEP_COUNTDOWN_EXPIRED,

    /** The current track ended while "stop after current track" was armed. */
    SLEEP_AFTER_CURRENT_STOPPED,
}

/**
 * Immutable view of the playback engine state consumed by the service and UI.
 * Field names mirror the desktop `PlaybackSnapshot` where Android has an
 * equivalent; speed/sleep fields are included for the player screen.
 */
data class PlaybackSnapshot(
    val current: QueueItem? = null,
    val queue: List<QueueItem> = emptyList(),
    val queueIndex: Int? = null,
    val queueLen: Int = 0,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isLoaded: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Float = 0.8f,
    val muted: Boolean = false,
    val mode: PlayMode = PlayMode.SEQUENTIAL,
    val speed: Double = 1.0,
    val sleepRemainingMs: Long? = null,
    val sleepAfterCurrent: Boolean = false,
    val lastError: PlaybackError? = null,
    val interruption: PlaybackInterruption? = null,
    /**
     * Monotonic counter bumped whenever the backend reloads/stops the stream.
     * Lets the MediaSession adapter detect a reload that keeps the same queue
     * index (e.g. repeat-one or stop at position 0 on a restored queue).
     */
    val generation: Long = 0L,
) {
    val isEmpty: Boolean get() = current == null && queue.isEmpty()
}

/**
 * Android-side persistence hook contract for the engine. The default adapter
 * in the app module delegates to [com.janeluo.tuneunseal.store.Store] so the
 * engine stays JVM-testable without Android dependencies.
 */
interface SessionStore {
    fun loadSession(): SessionState
    fun saveSession(session: SessionState)
    fun historyTop(): String?
    fun recordHistory(trackId: String, atMs: Long)
}
