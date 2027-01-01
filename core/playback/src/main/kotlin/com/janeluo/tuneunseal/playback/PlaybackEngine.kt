package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.model.SessionState
import com.janeluo.tuneunseal.model.Settings
import com.janeluo.tuneunseal.model.sanitizePlaybackSpeed

/** User-facing playback error categories; UI maps these to localized strings. */
enum class PlaybackError {
    MISSING_SOURCE,
    UNSUPPORTED_FORMAT,
    PERMISSION_DENIED,
    LOAD_FAILED,
    PLAYBACK_FAILED,
    SEEK_FAILED,
    UNKNOWN,
}

/** Why playback was paused by the system; UI shows a one-shot notice. */
enum class PlaybackInterruption {
    FOCUS_LOSS,
    FOCUS_LOSS_TRANSIENT,
    HEADPHONE_DISCONNECTED,
    FOCUS_DENIED,
}

/**
 * Audio output abstraction owned by [PlaybackEngine].
 *
 * Production uses Media3/ExoPlayer (`Media3Backend`); JVM tests substitute a
 * deterministic fake. All methods are called on the engine's single thread
 * (main thread on Android).
 */
interface PlaybackBackend {
    /**
     * Prepare [item] for playback without starting it. Returns an error when
     * the source cannot be loaded synchronously; asynchronous Media3 errors
     * are reported later through [consumeError].
     */
    fun load(item: QueueItem): PlaybackError?

    fun play(): PlaybackError?

    fun pause(): PlaybackError?

    fun seekTo(positionMs: Long): PlaybackError?

    fun stop(): PlaybackError?

    /** Speed change must not reload or reset the current stream. */
    fun setSpeed(speed: Double)

    fun setVolume(volume: Float)

    /**
     * Live DSP parameters (EQ + loudness). Backends that do not process audio
     * (JVM test fakes) keep the default no-op implementation.
     */
    fun setDsp(settings: com.janeluo.tuneunseal.model.DspSettings) {}

    fun positionMs(): Long

    fun durationMs(): Long

    fun isPlaying(): Boolean

    fun isBuffering(): Boolean = false

    /** True once the current stream has reached its natural end. */
    fun isFinished(): Boolean = false

    /** One-shot async error from the player (e.g. ExoPlayer onPlayerError). */
    fun consumeError(): PlaybackError? = null

    fun release() {}
}

/**
 * Pure playback state machine shared by the Media3 service and JVM tests.
 *
 * It owns the [PlayQueue], current playback status, speed, volume, sleep
 * timer, session persistence throttle and history recording, and delegates
 * actual audio output to [PlaybackBackend]. Semantics mirror desktop v0.6.1
 * `crates/tuneunseal-player/src/engine.rs` (`EngineCore`) with Android
 * differences documented in `docs/parity-differences.md`:
 * - D5: speed changes preserve pitch (backend `PlaybackParameters(speed, 1f)`);
 * - sleep timer is runtime-only; `session.json` saves queue, current index
 *   and position, while speed/volume/DSP live in `settings.json`.
 */
class PlaybackEngine(
    private val backend: PlaybackBackend,
    mode: PlayMode = PlayMode.REPEAT_ALL,
    seed: Long = DEFAULT_SHUFFLE_SEED,
    /** Monotonic clock used for sleep timers, tick throttling and retries. */
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    /** Wall clock used only for history timestamps (`history_times.json`). */
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val sessionWriter: SessionWriter? = null,
    private val recordHistory: HistoryRecorder? = null,
    initialHistoryTop: String? = null,
    private val onEvent: (PlaybackEvent) -> Unit = {},
) {
    private val queue = PlayQueue(mode, seed)
    private val sleepTimer = SleepTimer()

    private var isPlaying = false
    private var loaded = false
    private var positionMs = 0L
    private var durationMs = 0L
    private var volume = DEFAULT_VOLUME.toFloat()
    private var muted = false
    private var ducked = false
    private var speed = 1.0

    // Tracks preference changes made through the public setters (user actions
    // or restored startup values) so a late startup load never overwrites a
    // preference the user changed while startup IO was still in flight.
    private var modeAdjusted = false
    private var volumeAdjusted = false
    private var mutedAdjusted = false
    private var speedAdjusted = false
    private var dspAdjusted = false
    private var lastError: PlaybackError? = null
    private var interruption: PlaybackInterruption? = null

    private var lastHistoryTop: String? = initialHistoryTop
    private var historyTouched = false
    private var generation = 0L
    private var sessionDirty = false
    private var sessionMutationSeq = 0L
    private var sessionWriteInFlight = false
    private var sessionWriteQueued = false
    private var nextSessionRetryAtMs = 0L
    private var historyWriteInFlight = false
    private var nextHistoryRetryAtMs = 0L
    private var lastSessionSaveMs = clockMs()
    private var lastSavedPositionMs = 0L

    private fun markSessionDirty() {
        sessionDirty = true
        sessionMutationSeq += 1
    }

    /** Snapshot captured before the most recent tick, used for change detection. */
    private var lastObserved: Observed = Observed()

    init {
        lastObserved = observe()
    }

    private data class Observed(
        val currentId: String? = null,
        val queueIndex: Int? = null,
        val queueLen: Int = 0,
        val isPlaying: Boolean = false,
        val positionMs: Long = 0L,
    )

    private fun observe(): Observed = Observed(
        currentId = queue.current?.id,
        queueIndex = queue.currentIndex,
        queueLen = queue.len,
        isPlaying = isPlaying,
        positionMs = positionMs,
    )

    // -----------------------------------------------------------------------
    // Snapshot / queue read API
    // -----------------------------------------------------------------------

    fun snapshot(): PlaybackSnapshot = PlaybackSnapshot(
        current = queue.current,
        queue = queue.items,
        queueIndex = queue.currentIndex,
        queueLen = queue.len,
        isPlaying = isPlaying,
        isBuffering = loaded && isPlaying && backend.isBuffering(),
        isLoaded = loaded,
        positionMs = positionMs,
        durationMs = durationMs,
        volume = volume,
        muted = muted,
        mode = queue.mode,
        speed = speed,
        sleepRemainingMs = sleepTimer.remainingMs,
        sleepAfterCurrent = sleepTimer.afterCurrent,
        lastError = lastError,
        interruption = interruption,
        generation = generation,
    )

    /** Read-only access for tests and parity assertions. */
    internal fun queueState(): PlayQueue.QueueState = queue.copyState()

    // -----------------------------------------------------------------------
    // Queue loading / restore
    // -----------------------------------------------------------------------

    /** Replaces the queue and starts playing at [start]. */
    fun playQueue(items: List<QueueItem>, start: Int = 0) {
        queue.replace(items, start)
        sleepTimer.setAfterCurrent(false)
        lastError = null
        interruption = null
        markSessionDirty()
        if (queue.current == null) {
            val err = backend.stop()
            setStoppedState()
            durationMs = 0L
            if (err != null) lastError = err
            return
        }
        loadAndPlay(0L)
    }

    /**
     * Restores a sanitized saved session without starting playback. Position is
     * clamped to the item's duration; empty input clears the current item.
     */
    fun restore(session: SessionState) {
        queue.replace(session.queue, session.currentIndex ?: 0)
        backend.stop()
        setStoppedState()
        sleepTimer.setAfterCurrent(false)
        lastError = null
        interruption = null
        val current = queue.current
        if (current != null) {
            durationMs = current.durationMs
            positionMs = clampPosition(session.positionMs.coerceAtLeast(0L))
        } else {
            durationMs = 0L
            positionMs = 0L
        }
        lastSavedPositionMs = positionMs
        lastSessionSaveMs = clockMs()
        sessionDirty = false
        sessionMutationSeq += 1
        generation += 1
        lastObserved = observe()
    }

    /**
     * Applies startup-loaded preferences to an engine that already exists
     * because the user interacted before the asynchronous startup load
     * finished. Only settings/history preferences are applied; the live queue,
     * current item, position and playback state are never replaced, so a stale
     * saved session can never clobber user actions.
     *
     * [historyTop] is only applied while this engine has not recorded any
     * history yet; once the user has played something, the fresh history wins.
     */
    fun applyPersistedPreferences(settings: Settings, historyTop: String?) {
        if (!modeAdjusted) queue.setMode(settings.playMode)
        if (!volumeAdjusted) {
            volume = if (settings.volume.isFinite()) {
                settings.volume.toFloat().coerceIn(0f, 1f)
            } else {
                DEFAULT_VOLUME.toFloat()
            }
        }
        if (!mutedAdjusted) muted = settings.muted
        if (!volumeAdjusted || !mutedAdjusted) backend.setVolume(effectiveVolume())
        if (!speedAdjusted) applySpeed(settings.playbackSpeed, markAdjusted = false)
        if (!dspAdjusted) backend.setDsp(settings.dsp())
        if (!historyTouched && historyTop != null) {
            lastHistoryTop = historyTop
        }
    }

    /**
     * Appends [items] to the end of the queue without interrupting playback.
     * When the queue is empty the first appended item becomes the stopped
     * current item (never auto-played), mirroring the "play next" empty-queue
     * rule for the "add tracks to queue" flow.
     */
    fun appendToQueue(items: List<QueueItem>) {
        if (items.isEmpty()) return
        if (queue.current == null) {
            queue.replace(queue.items + items, 0)
            backend.stop()
            setStoppedState()
            durationMs = queue.current?.durationMs ?: 0L
            lastError = null
            interruption = null
        } else {
            for (item in items) {
                queue.insertAt(queue.len, item)
            }
        }
        markSessionDirty()
    }

    /** Inserts [item] after the current item ("play next"). */
    fun playNext(item: QueueItem) {
        val hadCurrent = queue.current != null
        val insertedIndex = queue.insertNext(item)
        markSessionDirty()
        if (!hadCurrent) {
            // Empty queue: the item becomes the stopped current item, not started.
            backend.stop()
            setStoppedState()
            durationMs = item.durationMs
            lastError = null
        } else {
            // Keep playback untouched; only queue length/order changed.
            if (insertedIndex <= (queue.currentIndex ?: 0)) {
                // insertNext puts the item after current, so current index is stable.
            }
        }
    }

    /** Removes one queue item; removing the current item stops playback. */
    fun removeFromQueue(index: Int) {
        if (index >= queue.len) return
        val wasCurrent = queue.currentIndex == index
        queue.removeAt(index)
        markSessionDirty()
        if (wasCurrent) {
            backend.stop()
            setStoppedState()
            sleepTimer.setAfterCurrent(false)
            lastError = null
            interruption = null
            durationMs = queue.current?.durationMs ?: 0L
        }
    }

    /** Removes all queue items, stops playback and clears every sleep timer. */
    fun clearQueue() {
        val err = backend.stop()
        queue.clear()
        setStoppedState()
        durationMs = 0L
        sleepTimer.clear()
        lastError = null
        interruption = null
        markSessionDirty()
        if (err != null) lastError = err
    }

    /** Switches to an explicit queue index and starts playing it. */
    fun jumpTo(index: Int): Boolean {
        val jumped = queue.jump(index)
        if (jumped == null) return false
        sleepTimer.setAfterCurrent(false)
        lastError = null
        interruption = null
        markSessionDirty()
        loadAndPlay(0L)
        return true
    }

    /** Refresh display metadata for matching queue items (tag edits). */
    fun updateTrackMetadata(id: String, title: String, artist: String, album: String): Boolean {
        val changed = queue.updateMetadata(id, title, artist, album)
        if (changed) markSessionDirty()
        return changed
    }

    // -----------------------------------------------------------------------
    // Playback control
    // -----------------------------------------------------------------------

    /** Toggles play/pause; a stopped current item resumes from its remembered position. */
    fun togglePlayPause() {
        if (isPlaying) pause() else play()
    }

    /** Starts/resumes playback of the current item; no-op without a current item or when already playing. */
    fun play() {
        if (queue.current == null || isPlaying) return
        if (loaded) {
            val err = backend.play()
            if (err == null) {
                isPlaying = true
                lastError = null
                interruption = null
                markSessionDirty()
            } else {
                isPlaying = false
                lastError = err
            }
        } else {
            loadAndPlay(positionMs)
        }
    }

    /** Pauses playback keeping the current position; no-op when not playing. */
    fun pause() {
        if (!isPlaying) return
        val err = backend.pause()
        if (err == null) {
            isPlaying = false
            positionMs = clampPosition(backend.positionMs())
            interruption = null
            markSessionDirty()
        } else {
            lastError = err
        }
    }

    /** Retry loading the current item after an error. */
    fun retry() {
        if (queue.current == null) return
        lastError = null
        loadAndPlay(positionMs)
    }

    /** Manual next-track action, including "next" in repeat-one mode. */
    fun next() {
        if (queue.current == null) return
        if (queue.nextManual() != null) {
            sleepTimer.setAfterCurrent(false)
            lastError = null
            interruption = null
            markSessionDirty()
            loadAndPlay(0L)
        }
    }

    /** Manual previous-track action. */
    fun previous() {
        if (queue.current == null) return
        if (queue.previousManual() != null) {
            sleepTimer.setAfterCurrent(false)
            lastError = null
            interruption = null
            markSessionDirty()
            loadAndPlay(0L)
        }
    }

    /** Seeks, clamping to `0..=duration`; a stopped item only updates the pending position. */
    fun seek(positionMs: Long) {
        if (queue.current == null) return
        val target = clampPosition(positionMs.coerceAtLeast(0L))
        if (!loaded) {
            this.positionMs = target
            markSessionDirty()
            return
        }
        val previous = this.positionMs
        val err = backend.seekTo(target)
        if (err == null) {
            this.positionMs = target
            markSessionDirty()
        } else {
            this.positionMs = previous
            lastError = err
        }
    }

    /** Changes the volume (clamped to 0..=1); muted output stays silent. */
    fun setVolume(volume: Float) {
        volumeAdjusted = true
        this.volume = if (volume.isFinite()) volume.coerceIn(0f, 1f) else 1f
        backend.setVolume(effectiveVolume())
    }

    fun setMuted(muted: Boolean) {
        mutedAdjusted = true
        this.muted = muted
        backend.setVolume(effectiveVolume())
    }

    /**
     * Temporary audio-focus ducking (can-duck): output drops to 20% of the
     * user volume without changing the stored `volume`/`muted` values or the
     * snapshot shown in the UI.
     */
    fun setDucked(ducked: Boolean) {
        if (this.ducked == ducked) return
        this.ducked = ducked
        backend.setVolume(effectiveVolume())
    }

    /** Stops playback and clears the position; the current item is retained. */
    fun stop() {
        val err = backend.stop()
        setStoppedState()
        markSessionDirty()
        interruption = null
        if (err != null) lastError = err
    }

    /** Switches the play mode without changing the queue. */
    fun setMode(mode: PlayMode) {
        modeAdjusted = true
        queue.setMode(mode)
    }

    /** Changes speed without reloading or resetting the stream (sanitized to presets). */
    fun setSpeed(speed: Double) {
        applySpeed(speed, markAdjusted = true)
    }

    /**
     * Applies DSP settings (10-band EQ + loudness) live without reloading or
     * resetting the stream. A fresh backend starts in bit-exact bypass until
     * the first call.
     */
    fun setDsp(settings: com.janeluo.tuneunseal.model.DspSettings) {
        dspAdjusted = true
        backend.setDsp(settings.sanitized())
    }

    private fun applySpeed(speed: Double, markAdjusted: Boolean) {
        val safe = sanitizePlaybackSpeed(speed)
        if (markAdjusted) speedAdjusted = true
        this.speed = safe
        backend.setSpeed(safe)
    }

    // -----------------------------------------------------------------------
    // Sleep timer
    // -----------------------------------------------------------------------

    fun setSleepCountdown(durationMs: Long, nowMs: Long = clockMs()) {
        sleepTimer.setCountdown(durationMs, nowMs)
    }

    fun setSleepAfterCurrent(enabled: Boolean) {
        sleepTimer.setAfterCurrent(enabled)
    }

    fun clearSleepTimer() {
        sleepTimer.clear()
    }

    /** Called by the service when audio focus is lost or headphones disconnect. */
    fun onInterruption(reason: PlaybackInterruption) {
        if (isPlaying) {
            val err = backend.pause()
            if (err == null) {
                isPlaying = false
                positionMs = clampPosition(backend.positionMs())
            } else {
                lastError = err
            }
        }
        interruption = reason
    }

    fun clearInterruption() {
        interruption = null
    }

    /** Clears the cached history top after the user clears play history. */
    fun onHistoryCleared() {
        lastHistoryTop = null
    }

    // -----------------------------------------------------------------------
    // Tick loop (called ~10x/second by the service, and deterministically in tests)
    // -----------------------------------------------------------------------

    fun tick() = tickAt(clockMs())

    fun tickAt(nowMs: Long) {
        val before = lastObserved

        // 1. Sleep countdown expiry pauses playback and keeps the position.
        if (sleepTimer.onTick(nowMs)) {
            if (isPlaying) {
                val err = backend.pause()
                if (err == null) {
                    isPlaying = false
                    positionMs = clampPosition(backend.positionMs())
                } else {
                    lastError = err
                }
            }
            onEvent(PlaybackEvent.SLEEP_COUNTDOWN_EXPIRED)
        }

        // 2. Surface asynchronous backend errors without crashing.
        backend.consumeError()?.let { err ->
            lastError = err
            backend.stop()
            isPlaying = false
            loaded = false
            positionMs = 0L
        }

        // 3. Sync position / duration / buffering and handle natural track end.
        val current = queue.current
        if (current != null && loaded && isPlaying) {
            val backendDuration = backend.durationMs()
            if (backendDuration > 0L && durationMs <= 0L) {
                durationMs = backendDuration
            }
            if (backend.isFinished()) {
                handleNaturalEnd()
            } else {
                positionMs = clampPosition(backend.positionMs())
            }
        }

        // 4. Record real playback history (skip source-labeled remote items).
        // Asynchronous recorders report failure through the callback; a
        // synchronous throw (legacy/fake store) is isolated the same way so a
        // history failure never changes playback state and is retried later.
        val playing = queue.current
        if (isPlaying && playing != null && playing.sourceLabel == null && lastHistoryTop != playing.id) {
            val retryAllowed = nextHistoryRetryAtMs == 0L || clockMs() >= nextHistoryRetryAtMs
            if (!historyWriteInFlight && retryAllowed) {
                val recorder = recordHistory
                if (recorder == null) {
                    lastHistoryTop = playing.id
                    historyTouched = true
                } else {
                    historyWriteInFlight = true
                    historyTouched = true
                    val trackId = playing.id
                    var completed = false
                    val completion: (Boolean) -> Unit = { ok ->
                        if (!completed) {
                            completed = true
                            onHistoryWriteResult(ok, trackId)
                        }
                    }
                    try {
                        recorder.record(trackId, wallClockMs(), completion)
                    } catch (_: Exception) {
                        completion(false)
                    }
                }
            }
        }

        // 5. Persist session using desktop's save policy (state change / seek
        // jump / dirty queue / 2s throttle while playing / immediate when paused).
        val after = observe()
        val currentChanged = before.currentId != after.currentId
        val positionJump = before.currentId == after.currentId &&
            after.isPlaying &&
            kotlin.math.abs(after.positionMs - before.positionMs) > POSITION_JUMP_MS
        val stateChanged = currentChanged ||
            before.queueIndex != after.queueIndex ||
            before.queueLen != after.queueLen ||
            before.isPlaying != after.isPlaying
        val queueReady = queue.len == after.queueLen &&
            (queue.isEmpty || queue.currentIndex != null)
        val snapshotNow = snapshot()
        val persist = stateChanged ||
            positionJump ||
            (sessionDirty && queueReady) ||
            (snapshotNow.isPlaying &&
                nowMs - lastSessionSaveMs >= SESSION_SAVE_INTERVAL_MS &&
                positionMs != lastSavedPositionMs) ||
            (!snapshotNow.isPlaying &&
                snapshotNow.current != null &&
                positionMs != lastSavedPositionMs)
        if (persist) {
            requestSessionPersist(nowMs)
        }
        lastObserved = after
    }

    private fun requestSessionPersist(nowMs: Long) {
        if (sessionWriter == null) return
        if (sessionWriteInFlight) {
            sessionWriteQueued = true
            return
        }
        if (nextSessionRetryAtMs != 0L && nowMs < nextSessionRetryAtMs) return
        persistSessionNow(nowMs)
    }

    /**
     * Requests an asynchronous write of the current queue/index/position. The
     * snapshot is immutable once captured; at most one write is in flight and
     * newer requests are coalesced into one follow-up write after success.
     * Save bookkeeping is only advanced by a successful write, so a failed
     * write keeps the state dirty and retries after [SESSION_RETRY_DELAY_MS].
     */
    fun persistSessionNow(nowMs: Long = clockMs()) {
        val writer = sessionWriter ?: return
        if (sessionWriteInFlight) {
            sessionWriteQueued = true
            return
        }
        val session = SessionState(
            queue = queue.items,
            currentIndex = queue.currentIndex,
            positionMs = positionMs.coerceAtLeast(0L),
        )
        val seq = sessionMutationSeq
        sessionWriteInFlight = true
        // The retry deadline only describes the wait between attempts. Once a
        // write is in flight its completion callback settles the retry: success
        // clears it and failure schedules a new 1 s backoff. Clearing it here
        // keeps sessionRetryDelayMs() null while the write is pending so a
        // paused retry job exits and waits for the callback instead of
        // re-ticking at a stale, already-elapsed deadline.
        nextSessionRetryAtMs = 0L
        var completed = false
        val completion: (Boolean) -> Unit = { ok ->
            if (!completed) {
                completed = true
                onSessionWriteResult(ok, session, seq, nowMs)
            }
        }
        try {
            writer.write(session, completion)
        } catch (_: Exception) {
            completion(false)
        }
    }

    /**
     * True while a failed session write is waiting for its retry backoff and
     * no retry write is currently in flight. Used by the controller to schedule
     * a retry tick while paused, when the tick loop is otherwise not running.
     * An in-flight retry write is settled by its result callback, which either
     * clears the pending retry (success) or arms a new backoff (failure).
     */
    fun hasPendingSessionRetry(): Boolean = nextSessionRetryAtMs != 0L && !sessionWriteInFlight

    /**
     * Milliseconds until the pending session retry is due, or null when no
     * retry is waiting: nothing is pending, or a session write (including a
     * retry attempt) is already in flight and its result callback will re-arm
     * or clear the retry. Callers must not schedule another retry tick while
     * this returns null.
     */
    fun sessionRetryDelayMs(): Long? {
        if (sessionWriteInFlight) return null
        val retryAt = nextSessionRetryAtMs
        if (retryAt == 0L) return null
        return (retryAt - clockMs()).coerceAtLeast(0L)
    }

    private fun onSessionWriteResult(ok: Boolean, written: SessionState, seq: Long, requestedAtMs: Long) {
        sessionWriteInFlight = false
        if (ok) {
            lastSavedPositionMs = written.positionMs
            lastSessionSaveMs = maxOf(requestedAtMs, clockMs())
            nextSessionRetryAtMs = 0L
            if (sessionMutationSeq == seq) {
                sessionDirty = false
                sessionWriteQueued = false
            } else if (sessionWriteQueued) {
                sessionWriteQueued = false
                persistSessionNow()
            }
        } else {
            nextSessionRetryAtMs = clockMs() + SESSION_RETRY_DELAY_MS
            sessionWriteQueued = false
        }
    }

    private fun onHistoryWriteResult(ok: Boolean, trackId: String) {
        historyWriteInFlight = false
        if (ok) {
            lastHistoryTop = trackId
            historyTouched = true
            nextHistoryRetryAtMs = 0L
        } else {
            nextHistoryRetryAtMs = clockMs() + HISTORY_RETRY_DELAY_MS
        }
    }

    /** Immutable snapshot of the session fields for the service-destroy final flush. */
    fun currentSession(): SessionState = SessionState(
        queue = queue.items,
        currentIndex = queue.currentIndex,
        positionMs = positionMs.coerceAtLeast(0L),
    )

    /**
     * Releases backend resources (called on service destroy). The caller is
     * responsible for flushing [currentSession] first; this method stops
     * audio output and performs no disk I/O.
     */
    fun release() {
        backend.stop()
        backend.release()
    }

    // -----------------------------------------------------------------------
    // Internals
    // -----------------------------------------------------------------------

    private fun handleNaturalEnd() {
        if (sleepTimer.afterCurrent) {
            sleepTimer.setAfterCurrent(false)
            backend.stop()
            setStoppedState()
            onEvent(PlaybackEvent.SLEEP_AFTER_CURRENT_STOPPED)
            return
        }
        if (queue.nextForEnd() != null) {
            lastError = null
            interruption = null
            markSessionDirty()
            loadAndPlay(0L)
        } else {
            backend.stop()
            setStoppedState()
        }
    }

    private fun loadAndPlay(startAtMs: Long) {
        val item = queue.current
        if (item == null) {
            setStoppedState()
            return
        }
        val loadErr = backend.load(item)
        if (loadErr != null) {
            backend.stop()
            setStoppedState()
            durationMs = item.durationMs
            lastError = loadErr
            return
        }
        val actualDuration = backend.durationMs()
        durationMs = if (actualDuration > 0L) actualDuration else item.durationMs
        var startAt = clampPosition(startAtMs)
        var seekError: PlaybackError? = null
        if (startAt > 0L) {
            val err = backend.seekTo(startAt)
            if (err != null) {
                seekError = err
                startAt = 0L
            }
        }
        backend.setVolume(effectiveVolume())
        backend.setSpeed(speed)
        val playErr = backend.play()
        if (playErr != null) {
            backend.stop()
            setStoppedState()
            lastError = playErr
            return
        }
        loaded = true
        isPlaying = true
        positionMs = startAt
        lastError = seekError
        interruption = null
        markSessionDirty()
        generation += 1
    }

    private fun setStoppedState() {
        isPlaying = false
        loaded = false
        positionMs = 0L
        generation += 1
    }

    private fun clampPosition(positionMs: Long): Long =
        if (durationMs <= 0L) positionMs else positionMs.coerceIn(0L, durationMs)

    private fun effectiveVolume(): Float = when {
        muted -> 0f
        ducked -> volume * DUCK_FACTOR
        else -> volume
    }

    companion object {
        const val DEFAULT_VOLUME: Double = 0.8
        const val SESSION_SAVE_INTERVAL_MS: Long = 2_000L
        const val SESSION_RETRY_DELAY_MS: Long = 1_000L
        const val HISTORY_RETRY_DELAY_MS: Long = 1_000L
        const val POSITION_JUMP_MS: Long = 200L
        const val DUCK_FACTOR: Float = 0.2f
    }
}
