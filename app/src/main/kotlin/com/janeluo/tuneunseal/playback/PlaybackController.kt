package com.janeluo.tuneunseal.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import com.janeluo.tuneunseal.R
import com.janeluo.tuneunseal.core.designsystem.R as DsR
import com.janeluo.tuneunseal.model.DspSettings
import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.model.Settings
import com.janeluo.tuneunseal.model.clampLyricOffset
import com.janeluo.tuneunseal.playback.dsp.SPECTRUM_BANDS
import com.janeluo.tuneunseal.model.sanitizePlaybackSpeed
import com.janeluo.tuneunseal.store.Store
import com.janeluo.tuneunseal.store.StoreRoots
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Process-wide playback coordinator shared by the Compose UI, the Media3
 * session service and system callbacks (audio focus, becoming noisy, media
 * keys).
 *
 * Responsibilities:
 * - owns the pure [PlaybackEngine] + [Media3Backend] and exposes an immutable
 *   [StateFlow] snapshot to the UI;
 * - restores `session.json` asynchronously: settings/session/history reads and
 *   SAF/file `sourceExists` probes run on the serial IO executor of
 *   [PlaybackStorage]; the sanitized session is applied on the main thread only
 *   if the user has not interacted with playback meanwhile. If an interaction
 *   happened first, the live engine/session is kept and only the persisted
 *   settings/history preferences are applied to it (never lost);
 * - runs the engine tick loop (~10 Hz) while playing or while a sleep countdown
 *   is active (real-time countdown also while paused), plus a one-shot retry
 *   when a paused session write failed; engine mutations stay on the main
 *   thread and only immutable snapshots/async write requests cross to the IO
 *   executor;
 * - requests/abandons audio focus and applies [AudioFocusPolicy] decisions
 *   (pause on loss, resume after transient loss only when the user did not
 *   pause, duck to 20% on can-duck, pause on headphone/BT disconnect);
 * - persists play mode, speed and volume in `settings.json` (read-modify-write
 *   on the IO executor) and records real playback history through the same
 *   [Store] as M1 (`history.json` / `history_times.json`);
 * - on service destroy awaits the final session flush (bounded timeout) before
 *   reloading the paused restored state.
 *
 * All engine mutations run on the main thread; caller threads are posted to
 * the main looper.
 */
@OptIn(UnstableApi::class)
class PlaybackController private constructor(
    private val appContext: Context,
    private val store: Store,
    private val seedProvider: () -> Long = { ShuffleSeed.next() },
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _snapshot = MutableStateFlow(PlaybackSnapshot())
    val snapshot: StateFlow<PlaybackSnapshot> = _snapshot.asStateFlow()

    private val _events = MutableSharedFlow<PlaybackEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<PlaybackEvent> = _events.asSharedFlow()

    private val _historyEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val historyEvents: SharedFlow<Unit> = _historyEvents.asSharedFlow()

    /** Live DSP settings (10-band EQ + loudness), persisted in `settings.json`. */
    private val _dsp = MutableStateFlow(Settings().dsp())
    val dsp: StateFlow<DspSettings> = _dsp.asStateFlow()

    /** Latest persisted settings snapshot (online sources/limit/download dir etc.). */
    private val _settings = MutableStateFlow(Settings())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    /** Per-track lyric offsets in ms (`lyric_offsets.json`), non-zero only. */
    private val _lyricOffsets = MutableStateFlow<Map<String, Long>>(emptyMap())
    val lyricOffsets: StateFlow<Map<String, Long>> = _lyricOffsets.asStateFlow()

    /** 32-band post-DSP spectrum snapshot, updated at ~30 fps while the player UI is visible and playing. */
    private val _spectrum = MutableStateFlow(FloatArray(SPECTRUM_BANDS))
    val spectrum: StateFlow<FloatArray> = _spectrum.asStateFlow()

    private val backend = Media3Backend(appContext)
    private val storage = PlaybackStorage(
        backend = AndroidPlaybackStorageBackend(store),
        io = ThreadSerialIoExecutor("tuneunseal-playback-io"),
        postToMain = { task -> mainHandler.post(task) },
        onHistoryChanged = { _historyEvents.tryEmit(Unit) },
        onSettingsChanged = { next -> _settings.value = next },
        onError = { operation, error ->
            Log.w(TAG, "Playback storage $operation failed", error)
        },
    )
    private val focusPolicy = AudioFocusPolicy()
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** Current engine; replaced with a fresh restored instance after async loads. */
    internal var engine: PlaybackEngine
        private set

    internal val player: EnginePlayer = EnginePlayer(this)

    private var tickJob: Job? = null
    private var sessionRetryJob: Job? = null
    private var spectrumJob: Job? = null
    /** True only while the player page is visible/resumed and collecting the spectrum. */
    private var spectrumConsumerActive = false
    private var dspUserAdjusted = false
    private var lyricOffsetsAdjusted = false
    private var serviceAttached = false
    private var hasAudioFocus = false
    private var lastPublishedKey: String? = null

    /** Bumped by any user/system interaction so late startup loads never clobber it. */
    private var interactionGeneration = 0L

    private val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        onFocusChange(focusChange)
    }

    private val focusRequest: AudioFocusRequest by lazy {
        val attrs = android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusListener, mainHandler)
            .build()
    }

    /**
     * Registered once on the application context with RECEIVER_NOT_EXPORTED.
     * The controller is a process-lifetime singleton, so the receiver lives for
     * the process lifetime (documented in `docs/parity-differences.md`); it is
     * never leaked through an Activity/Service context.
     */
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                onBecomingNoisy()
            }
        }
    }

    init {
        engine = buildEngine(Settings(), initialHistoryTop = null)

        ContextCompat.registerReceiver(
            appContext,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        _snapshot.value = engine.snapshot()
        lastPublishedKey = structureKey(_snapshot.value)
        loadPersistedState(initial = true)
    }

    // -----------------------------------------------------------------------
    // Engine construction & persistence helpers
    // -----------------------------------------------------------------------

    private fun buildEngine(settings: Settings, initialHistoryTop: String?): PlaybackEngine =
        PlaybackEngineBootstrap.build(
            backend = backend,
            settings = settings,
            seed = seedProvider(),
            // Monotonic clock for timers/throttles; wall clock only for history timestamps.
            clockMs = { SystemClock.elapsedRealtime() },
            wallClockMs = { System.currentTimeMillis() },
            sessionWriter = SessionWriter { session, onResult ->
                storage.saveSession(session) { ok ->
                    onResult(ok)
                    if (!ok) schedulePausedSessionRetry()
                }
            },
            recordHistory = HistoryRecorder { trackId, atMs, onResult ->
                storage.recordHistory(trackId, atMs, onResult)
            },
            initialHistoryTop = initialHistoryTop,
            onEvent = { event -> _events.tryEmit(event) },
        )

    /**
     * Loads settings, the sanitized session (source probes run on the IO
     * executor) and history top, then applies them on the main thread.
     *
     * If user/system interaction happened while startup IO was in flight, the
     * stale saved session restore is skipped so startup never clobbers fresh
     * state — but persisted settings and history top are still applied to the
     * live engine through [PlaybackEngine.applyPersistedPreferences].
     */
    private fun loadPersistedState(initial: Boolean) {
        val generation = interactionGeneration
        storage.loadStartup(
            sanitizeSession = { saved -> PlaybackSession.sanitize(saved, backend::sourceExists) },
        ) { loaded ->
            if (!lyricOffsetsAdjusted) {
                _lyricOffsets.value = loaded.lyricOffsets
            }
            if (interactionGeneration != generation) {
                if (!dspUserAdjusted) {
                    val safeDsp = loaded.settings.dsp().sanitized()
                    _dsp.value = safeDsp
                    backend.setDsp(safeDsp)
                }
                engine.applyPersistedPreferences(loaded.settings, loaded.historyTop)
                lastPublishedKey = null
                publishSnapshot()
                if (!initial) ensureTickLoop()
                return@loadStartup
            }
            val initialDsp = loaded.settings.dsp().sanitized()
            _dsp.value = initialDsp
            backend.setDsp(initialDsp)
            val fresh = buildEngine(loaded.settings, loaded.historyTop)
            fresh.setVolume(loaded.settings.volume.toFloat())
            fresh.setMuted(loaded.settings.muted)
            fresh.setSpeed(loaded.settings.playbackSpeed)
            PlaybackSession.restore(fresh, loaded.session) { true }
            engine = fresh
            lastPublishedKey = null
            publishSnapshot(forcePlayer = true)
            if (!initial) ensureTickLoop()
        }
    }

    private fun persistSettings(transform: (Settings) -> Settings) {
        // Read-modify-write is serialized on the storage IO executor; settings
        // persistence failures are logged there and must never crash playback.
        storage.updateSettings(transform)
    }

    /**
     * Updates persisted settings through the same serialized read-modify-write
     * pipeline as playback preferences (M5 online sources/limit/download dir).
     * [onSaved] runs on the main thread after the write was attempted.
     */
    fun updateSettings(transform: (Settings) -> Settings, onSaved: (Settings) -> Unit = {}) {
        storage.updateSettings(transform, onSaved)
    }

    /**
     * Like [updateSettings] but reloads persisted settings first (M5 online
     * selection/limit/download dir) so plugin enable state is never clobbered.
     */
    fun updateSettingsFresh(transform: (Settings) -> Settings, onSaved: (Settings) -> Unit = {}) {
        storage.updateSettingsFresh(transform, onSaved)
    }

    private fun noteUserInteraction() {
        interactionGeneration += 1
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    // -----------------------------------------------------------------------
    // UI / service lifecycle
    // -----------------------------------------------------------------------

    internal fun onServiceCreated() = runOnMain {
        serviceAttached = true
    }

    internal fun onServiceDestroyed() = runOnMain {
        if (!serviceAttached) return@runOnMain
        serviceAttached = false
        tickJob?.cancel()
        tickJob = null
        sessionRetryJob?.cancel()
        sessionRetryJob = null
        spectrumJob?.cancel()
        spectrumJob = null
        spectrumConsumerActive = false
        backend.clearSpectrum()
        publishSpectrum(FloatArray(SPECTRUM_BANDS))
        // Capture the final immutable session, serialize it behind queued
        // writes on the IO executor and await its completion with a short
        // bounded timeout (the write continues on IO if it overruns) before
        // releasing the backend and reloading the paused restored state.
        val finalSession = engine.currentSession()
        storage.saveSessionBlocking(finalSession, SERVICE_DESTROY_FLUSH_TIMEOUT_MS)
        engine.release()
        abandonAudioFocusInternal()
        loadPersistedState(initial = false)
    }

    // -----------------------------------------------------------------------
    // Snapshot publishing & tick loop
    // -----------------------------------------------------------------------

    private fun structureKey(s: PlaybackSnapshot): String = buildString {
        append(s.current?.id).append('|')
        append(s.queueIndex).append('|')
        append(s.queueLen).append('|')
        append(s.queue.hashCode()).append('|')
        append(s.isPlaying).append('|')
        append(s.isBuffering).append('|')
        append(s.isLoaded).append('|')
        append(s.durationMs).append('|')
        append(s.speed).append('|')
        append(s.volume).append('|')
        append(s.muted).append('|')
        append(s.mode).append('|')
        append(s.lastError).append('|')
        append(s.interruption).append('|')
        append(s.generation)
    }

    private fun publishSnapshot(forcePlayer: Boolean = false) {
        val snap = engine.snapshot()
        _snapshot.value = snap
        val key = structureKey(snap)
        if (forcePlayer || key != lastPublishedKey) {
            lastPublishedKey = key
            player.refreshState()
        }
    }

    /** Runs after any engine mutation: tick, focus sync, publish, service + tick loop. */
    private fun commit(tick: Boolean = true, forcePlayer: Boolean = false) {
        if (tick) {
            engine.tick()
            syncFocusWithState()
        }
        publishSnapshot(forcePlayer)
        startServiceIfPlaying()
        ensureTickLoop()
        syncSpectrumLoop()
    }

    /**
     * Enables/disables the spectrum poll loop from the player page lifecycle.
     * The loop only runs while the player UI is visible AND playback is
     * active; the FFT itself runs off the main thread with reused buffers.
     */
    fun setSpectrumConsumerActive(active: Boolean) = runOnMain {
        if (spectrumConsumerActive == active) return@runOnMain
        spectrumConsumerActive = active
        syncSpectrumLoop()
    }

    /**
     * Keeps the ~30 fps spectrum job aligned with the playback state and the
     * player UI visibility. While paused/stopped or while no UI is collecting
     * the spectrum, the job is cancelled, the ring buffer cleared and the
     * published snapshot reset to all zeros.
     */
    private fun syncSpectrumLoop() {
        if (!spectrumConsumerActive || !engine.snapshot().isPlaying) {
            spectrumJob?.cancel()
            spectrumJob = null
            backend.clearSpectrum()
            publishSpectrum(FloatArray(SPECTRUM_BANDS))
            return
        }
        if (spectrumJob?.isActive == true) return
        spectrumJob = scope.launch {
            while (isActive) {
                if (!spectrumConsumerActive || !engine.snapshot().isPlaying) break
                val playing = engine.snapshot().isPlaying
                val levels = kotlinx.coroutines.withContext(Dispatchers.Default) {
                    backend.spectrumSnapshot(playing)
                }
                if (!spectrumConsumerActive || !engine.snapshot().isPlaying) break
                publishSpectrum(levels)
                delay(SPECTRUM_FRAME_MS)
            }
            spectrumJob = null
            backend.clearSpectrum()
            publishSpectrum(FloatArray(SPECTRUM_BANDS))
        }
    }

    private fun publishSpectrum(levels: FloatArray) {
        val current = _spectrum.value
        if (current.size == levels.size && current.contentEquals(levels)) return
        _spectrum.value = levels
    }

    private fun startServiceIfPlaying() {
        if (engine.snapshot().isPlaying) {
            ensureServiceStarted()
        }
    }

    private fun ensureServiceStarted() {
        PlaybackService.start(appContext)
    }

    private fun ensureTickLoop() {
        val snap = engine.snapshot()
        if (!snap.isPlaying && snap.sleepRemainingMs == null) {
            schedulePausedSessionRetry()
            return
        }
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                engine.tick()
                syncFocusWithState()
                publishSnapshot()
                syncSpectrumLoop()
                val after = engine.snapshot()
                if (!after.isPlaying && after.sleepRemainingMs == null) {
                    // The loop is about to stop while paused; hand any pending
                    // session-write retry over to the one-shot paused retry job.
                    schedulePausedSessionRetry()
                    break
                }
            }
        }
    }

    /**
     * Paused session writes fail without the tick loop running (it only runs
     * while playing or counting down a sleep timer), so schedule a retry job
     * at the engine's retry deadline. The job always suspends before ticking
     * and stops as soon as the engine reports no positive remaining delay:
     * while a retry write is in flight [PlaybackEngine.sessionRetryDelayMs]
     * returns null, so the job exits and the write-result callback re-arms it
     * on failure (or clears the retry on success). A synchronous failure
     * callback delivered during the tick leaves a fresh positive deadline that
     * the loop re-arms directly. This guarantees the loop never re-enters
     * `tick()` without suspension and the main looper can deliver
     * `postToMain` write results.
     */
    private fun schedulePausedSessionRetry() {
        val retryEngine = engine
        val snap = retryEngine.snapshot()
        val delayMs = pausedSessionRetryDelayMs(
            isPlaying = snap.isPlaying,
            sleepRemainingMs = snap.sleepRemainingMs,
            retryDelayMs = retryEngine.sessionRetryDelayMs(),
        ) ?: return
        if (sessionRetryJob?.isActive == true) return
        sessionRetryJob = scope.launch {
            runPausedSessionRetryLoop(
                initialDelayMs = delayMs,
                engine = retryEngine,
                onAfterTick = {
                    syncFocusWithState()
                    publishSnapshot()
                },
            )
        }
    }

    // -----------------------------------------------------------------------
    // Audio focus / becoming noisy
    // -----------------------------------------------------------------------

    private fun requestFocusForPlay(): Boolean {
        if (hasAudioFocus) return true
        val result = try {
            audioManager.requestAudioFocus(focusRequest)
        } catch (_: Exception) {
            AudioManager.AUDIOFOCUS_REQUEST_FAILED
        }
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            hasAudioFocus = true
            return true
        }
        return false
    }

    private fun abandonAudioFocusInternal() {
        engine.setDucked(false)
        focusPolicy.reset()
        if (!hasAudioFocus) return
        hasAudioFocus = false
        try {
            audioManager.abandonAudioFocusRequest(focusRequest)
        } catch (_: Exception) {
            // Focus abandonment is best-effort.
        }
    }

    /** Abandons focus when playback stopped for any reason other than a transient loss. */
    private fun syncFocusWithState() {
        val snap = engine.snapshot()
        if (!snap.isPlaying && hasAudioFocus && !focusPolicy.resumeOnFocusGain) {
            abandonAudioFocusInternal()
        }
    }

    private fun onFocusChange(focusChange: Int) = runOnMain {
        val event = when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> AudioFocusPolicy.Event.GAIN
            AudioManager.AUDIOFOCUS_LOSS -> AudioFocusPolicy.Event.LOSS
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> AudioFocusPolicy.Event.LOSS_TRANSIENT
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> AudioFocusPolicy.Event.LOSS_TRANSIENT_CAN_DUCK
            else -> return@runOnMain
        }
        noteUserInteraction()
        val decision = focusPolicy.onFocusChange(event, engine.snapshot().isPlaying)
        if (decision.restoreVolume) engine.setDucked(false)
        if (decision.duck) engine.setDucked(true)
        if (decision.pause && engine.snapshot().isPlaying) {
            engine.onInterruption(decision.interruption ?: PlaybackInterruption.FOCUS_LOSS)
        }
        if (decision.resume && !engine.snapshot().isPlaying) {
            engine.clearInterruption()
            engine.play()
        }
        if (decision.abandonFocus) {
            // Focus policy already cleared its state; only release the system request.
            if (hasAudioFocus) {
                hasAudioFocus = false
                try {
                    audioManager.abandonAudioFocusRequest(focusRequest)
                } catch (_: Exception) {
                    // Best-effort.
                }
            }
        }
        commit(tick = true, forcePlayer = false)
    }

    private fun onBecomingNoisy() = runOnMain {
        noteUserInteraction()
        val decision = focusPolicy.onFocusChange(
            AudioFocusPolicy.Event.BECOMING_NOISY,
            engine.snapshot().isPlaying,
        )
        if (decision.restoreVolume) engine.setDucked(false)
        if (decision.pause && engine.snapshot().isPlaying) {
            engine.onInterruption(PlaybackInterruption.HEADPHONE_DISCONNECTED)
        }
        abandonAudioFocusInternal()
        commit(tick = true)
    }

    // -----------------------------------------------------------------------
    // Playback actions (UI)
    // -----------------------------------------------------------------------

    fun playQueue(items: List<QueueItem>, start: Int = 0) = runOnMain {
        noteUserInteraction()
        if (items.isEmpty()) {
            focusPolicy.onUserPauseOrStop()
            engine.playQueue(emptyList(), 0)
            abandonAudioFocusInternal()
            commit()
            return@runOnMain
        }
        if (!requestFocusForPlay()) {
            focusPolicy.reset()
            engine.onInterruption(PlaybackInterruption.FOCUS_DENIED)
            commit(tick = false)
            return@runOnMain
        }
        focusPolicy.onUserPlay()
        engine.playQueue(items, start)
        commit()
    }

    fun play() = runOnMain {
        noteUserInteraction()
        if (engine.snapshot().current == null) return@runOnMain
        if (!requestFocusForPlay()) {
            focusPolicy.reset()
            engine.onInterruption(PlaybackInterruption.FOCUS_DENIED)
            commit(tick = false)
            return@runOnMain
        }
        focusPolicy.onUserPlay()
        engine.play()
        commit()
    }

    fun pause() = runOnMain {
        noteUserInteraction()
        focusPolicy.onUserPauseOrStop()
        engine.pause()
        abandonAudioFocusInternal()
        commit()
    }

    fun togglePlayPause() = runOnMain {
        noteUserInteraction()
        if (engine.snapshot().isPlaying) {
            focusPolicy.onUserPauseOrStop()
            engine.pause()
            abandonAudioFocusInternal()
            commit()
        } else {
            if (engine.snapshot().current == null) return@runOnMain
            if (!requestFocusForPlay()) {
                focusPolicy.reset()
                engine.onInterruption(PlaybackInterruption.FOCUS_DENIED)
                commit(tick = false)
                return@runOnMain
            }
            focusPolicy.onUserPlay()
            engine.play()
            commit()
        }
    }

    fun next() = runOnMain {
        noteUserInteraction()
        nextInternal()
    }

    private fun nextInternal() {
        if (engine.snapshot().current == null) return
        if (!requestFocusForPlay()) {
            focusPolicy.reset()
            engine.onInterruption(PlaybackInterruption.FOCUS_DENIED)
            commit(tick = false)
            return
        }
        focusPolicy.onUserPlay()
        engine.next()
        commit()
    }

    fun previous() = runOnMain {
        noteUserInteraction()
        previousInternal()
    }

    private fun previousInternal() {
        if (engine.snapshot().current == null) return
        if (!requestFocusForPlay()) {
            focusPolicy.reset()
            engine.onInterruption(PlaybackInterruption.FOCUS_DENIED)
            commit(tick = false)
            return
        }
        focusPolicy.onUserPlay()
        engine.previous()
        commit()
    }

    fun jumpTo(index: Int): Boolean {
        var result = false
        runOnMainSync {
            noteUserInteraction()
            if (index < 0 || index >= engine.snapshot().queueLen) return@runOnMainSync
            if (!requestFocusForPlay()) {
                focusPolicy.reset()
                engine.onInterruption(PlaybackInterruption.FOCUS_DENIED)
                commit(tick = false)
                return@runOnMainSync
            }
            focusPolicy.onUserPlay()
            engine.setDucked(false)
            result = engine.jumpTo(index)
            commit()
        }
        return result
    }

    fun seek(positionMs: Long) = runOnMain {
        noteUserInteraction()
        if (engine.snapshot().current == null) return@runOnMain
        engine.seek(positionMs)
        commit(forcePlayer = true)
    }

    fun retry() = runOnMain {
        noteUserInteraction()
        if (engine.snapshot().current == null) return@runOnMain
        if (!requestFocusForPlay()) {
            focusPolicy.reset()
            engine.onInterruption(PlaybackInterruption.FOCUS_DENIED)
            commit(tick = false)
            return@runOnMain
        }
        focusPolicy.onUserPlay()
        engine.retry()
        commit()
    }

    /** Explicit stop (notification stop action, media key stop, UI stop). */
    fun stop() = runOnMain {
        noteUserInteraction()
        focusPolicy.onUserPauseOrStop()
        engine.stop()
        abandonAudioFocusInternal()
        commit()
    }

    /** Clears every sleep timer (e.g. queue cleared). */
    fun clearQueue() = runOnMain {
        noteUserInteraction()
        focusPolicy.onUserPauseOrStop()
        engine.clearQueue()
        abandonAudioFocusInternal()
        commit()
    }

    fun removeFromQueue(index: Int) = runOnMain {
        noteUserInteraction()
        val snap = engine.snapshot()
        if (index < 0 || index >= snap.queueLen) return@runOnMain
        val wasCurrent = snap.queueIndex == index
        engine.removeFromQueue(index)
        if (wasCurrent) {
            focusPolicy.onUserPauseOrStop()
            abandonAudioFocusInternal()
        }
        commit()
    }

    fun playNext(item: QueueItem) = runOnMain {
        noteUserInteraction()
        engine.playNext(item)
        // If the queue was empty the item becomes a stopped current item; a
        // countdown timer is left untouched (setAfterCurrent is cleared by the engine).
        commit()
    }

    fun appendToQueue(items: List<QueueItem>) = runOnMain {
        noteUserInteraction()
        if (items.isEmpty()) return@runOnMain
        engine.appendToQueue(items)
        commit()
    }

    /**
     * Refreshes queue/current metadata after a successful tag edit and marks
     * the session dirty (the committed tick persists the updated queue).
     */
    fun updateTrackMetadata(id: String, title: String, artist: String, album: String) = runOnMain {
        noteUserInteraction()
        if (engine.updateTrackMetadata(id, title, artist, album)) {
            commit(forcePlayer = true)
        }
    }

    fun setMode(mode: PlayMode) = runOnMain {
        noteUserInteraction()
        engine.setMode(mode)
        persistSettings { it.copy(playMode = mode) }
        commit(tick = false)
    }

    fun cycleMode() = runOnMain {
        noteUserInteraction()
        val next = engine.snapshot().mode.next()
        engine.setMode(next)
        persistSettings { it.copy(playMode = next) }
        commit(tick = false)
    }

    fun setSpeed(speed: Double) = runOnMain {
        noteUserInteraction()
        val safe = sanitizePlaybackSpeed(speed)
        engine.setSpeed(safe)
        persistSettings { it.copy(playbackSpeed = safe) }
        commit(tick = false)
    }

    fun setVolume(volume: Float) = runOnMain {
        noteUserInteraction()
        engine.setVolume(volume)
        val safe = if (volume.isFinite()) volume.coerceIn(0f, 1f) else 1f
        persistSettings { it.copy(volume = safe.toDouble()) }
        commit(tick = false)
    }

    fun setMuted(muted: Boolean) = runOnMain {
        noteUserInteraction()
        engine.setMuted(muted)
        persistSettings { it.copy(muted = muted) }
        commit(tick = false)
    }

    /**
     * Applies DSP settings immediately (live on the audio thread) and
     * persists them to `settings.json`. Defaults (flat gains, loudness off)
     * keep the audio path in bit-exact bypass.
     */
    fun setDsp(settings: DspSettings) = runOnMain {
        noteUserInteraction()
        dspUserAdjusted = true
        val safe = settings.sanitized()
        _dsp.value = safe
        engine.setDsp(safe)
        persistSettings { it.applyDsp(safe) }
        commit(tick = false)
    }

    /**
     * Sets the per-track lyric offset (clamped to ±10 s, zero removes the
     * entry) and persists `lyric_offsets.json` on the storage IO executor.
     */
    fun setLyricOffset(trackId: String, offsetMs: Long) = runOnMain {
        if (trackId.isBlank()) return@runOnMain
        lyricOffsetsAdjusted = true
        val clamped = clampLyricOffset(offsetMs)
        val next = _lyricOffsets.value.toMutableMap()
        if (clamped == 0L) next.remove(trackId) else next[trackId] = clamped
        _lyricOffsets.value = next
        storage.saveLyricOffsets(next)
    }

    // -----------------------------------------------------------------------
    // Sleep timer
    // -----------------------------------------------------------------------

    fun setSleepCountdown(minutes: Int) = runOnMain {
        noteUserInteraction()
        engine.setSleepCountdown(minutes * 60_000L)
        commit(tick = false)
    }

    fun setSleepAfterCurrent() = runOnMain {
        noteUserInteraction()
        engine.setSleepAfterCurrent(true)
        commit(tick = false)
    }

    fun clearSleepTimer() = runOnMain {
        noteUserInteraction()
        engine.clearSleepTimer()
        commit(tick = false)
    }

    fun clearInterruption() = runOnMain {
        noteUserInteraction()
        engine.clearInterruption()
        publishSnapshot()
    }

    fun onHistoryCleared() = runOnMain {
        noteUserInteraction()
        engine.onHistoryCleared()
    }

    // -----------------------------------------------------------------------
    // External controller / media key handlers (via EnginePlayer)
    // -----------------------------------------------------------------------

    internal fun onExternalPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) play() else pause()
    }

    internal fun onExternalStop() {
        stop()
    }

    internal fun onExternalSpeed(speed: Double) {
        setSpeed(speed)
    }

    internal fun onExternalVolume(volume: Float) {
        setVolume(volume)
    }

    internal fun onExternalSeek(mediaItemIndex: Int, positionMs: Long, command: Int) {
        runOnMain {
            noteUserInteraction()
            val snap = engine.snapshot()
            when (command) {
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                -> nextInternal()

                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                -> previousInternal()

                Player.COMMAND_SEEK_TO_MEDIA_ITEM -> jumpTo(mediaItemIndex)

                Player.COMMAND_SEEK_TO_DEFAULT_POSITION -> seek(0L)

                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                -> if (positionMs != C.TIME_UNSET) seek(positionMs)

                else -> when {
                    mediaItemIndex in 0 until snap.queueLen && mediaItemIndex != snap.queueIndex ->
                        jumpTo(mediaItemIndex)
                    positionMs != C.TIME_UNSET -> seek(positionMs)
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Strings / URIs for the MediaSession adapter
    // -----------------------------------------------------------------------

    fun unknownArtist(): String = appContext.getString(DsR.string.unknown_artist)

    fun unknownAlbum(): String = appContext.getString(DsR.string.unknown_album)

    fun displayTitle(item: QueueItem): String {
        val raw = item.title.trim()
        if (raw.isNotEmpty()) return raw
        val segment = runCatching { Uri.parse(item.path).lastPathSegment }.getOrNull().orEmpty()
        val name = segment.substringAfterLast('/').substringAfterLast(':').trim()
        val base = if (name.contains('.')) name.substringBeforeLast('.') else name
        return base.ifEmpty { appContext.getString(R.string.notification_unknown_title) }
    }

    fun mediaUri(path: String): Uri {
        val parsed = Uri.parse(path)
        return if (parsed.scheme == null) Uri.fromFile(File(path)) else parsed
    }

    private inline fun runOnMainSync(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            val latch = java.util.concurrent.CountDownLatch(1)
            mainHandler.post {
                try {
                    block()
                } finally {
                    latch.countDown()
                }
            }
            latch.await()
        }
    }

    companion object {
        private const val TICK_MS = 100L
        private const val SPECTRUM_FRAME_MS = 33L
        private const val SERVICE_DESTROY_FLUSH_TIMEOUT_MS = 500L
        private const val TAG = "TuneUnsealPlayback"

        fun create(context: Context): PlaybackController {
            val appContext = context.applicationContext
            val store = Store(StoreRoots.appPrivate(appContext.filesDir, appContext.cacheDir))
            return PlaybackController(appContext, store)
        }
    }
}

/** Process-wide holder so the UI and [PlaybackService] share one controller. */
object PlaybackControllerHolder {
    @Volatile
    private var instance: PlaybackController? = null

    fun get(context: Context): PlaybackController {
        instance?.let { return it }
        synchronized(this) {
            return instance ?: PlaybackController.create(context.applicationContext).also { instance = it }
        }
    }
}

/**
 * Delay until the next paused session-write retry should run, or null when no
 * retry is needed (playing, sleep countdown active, or no pending retry).
 * Extracted so the re-arm decision after each paused [PlaybackEngine.tick] is
 * unit tested without Android scheduler dependencies.
 */
internal fun pausedSessionRetryDelayMs(
    isPlaying: Boolean,
    sleepRemainingMs: Long?,
    retryDelayMs: Long?,
): Long? = if (isPlaying || sleepRemainingMs != null) null else retryDelayMs
