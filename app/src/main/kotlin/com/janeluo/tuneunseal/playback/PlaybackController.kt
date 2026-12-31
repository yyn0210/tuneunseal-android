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
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import com.janeluo.tuneunseal.R
import com.janeluo.tuneunseal.core.designsystem.R as DsR
import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.model.Settings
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
 * - restores `session.json` lazily at startup (missing sources removed, paused
 *   at the clamped saved position) and never auto-plays;
 * - runs the engine tick loop (~10 Hz) while playing or while a sleep countdown
 *   is active (real-time countdown also while paused);
 * - requests/abandons audio focus and applies [AudioFocusPolicy] decisions
 *   (pause on loss, resume after transient loss only when the user did not
 *   pause, duck to 20% on can-duck, pause on headphone/BT disconnect);
 * - persists play mode, speed and volume in `settings.json` and records real
 *   playback history through the same [Store] as M1 (`history.json` /
 *   `history_times.json`).
 *
 * All engine mutations run on the main thread; caller threads are posted to
 * the main looper.
 */
@OptIn(UnstableApi::class)
class PlaybackController private constructor(
    private val appContext: Context,
    private val store: Store,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _snapshot = MutableStateFlow(PlaybackSnapshot())
    val snapshot: StateFlow<PlaybackSnapshot> = _snapshot.asStateFlow()

    private val _events = MutableSharedFlow<PlaybackEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<PlaybackEvent> = _events.asSharedFlow()

    private val _historyEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val historyEvents: SharedFlow<Unit> = _historyEvents.asSharedFlow()

    private val backend = Media3Backend(appContext)
    private val sessionStore = AndroidSessionStore(store) {
        _historyEvents.tryEmit(Unit)
    }
    private val focusPolicy = AudioFocusPolicy()
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** Current engine; replaced with a fresh restored instance when the service stops. */
    internal var engine: PlaybackEngine
        private set

    internal val player: EnginePlayer = EnginePlayer(this)

    private var tickJob: Job? = null
    private var serviceAttached = false
    private var hasAudioFocus = false
    private var lastPublishedKey: String? = null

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

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                onBecomingNoisy()
            }
        }
    }

    init {
        val settings = store.loadSettings()
        engine = buildEngine(settings)
        PlaybackSession.restore(engine, store.loadSession(), backend::sourceExists)
        engine.setVolume(settings.volume.toFloat())
        engine.setMuted(settings.muted)
        engine.setSpeed(settings.playbackSpeed)

        ContextCompat.registerReceiver(
            appContext,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        _snapshot.value = engine.snapshot()
        lastPublishedKey = structureKey(_snapshot.value)
    }

    // -----------------------------------------------------------------------
    // Engine construction & persistence helpers
    // -----------------------------------------------------------------------

    private fun buildEngine(settings: Settings): PlaybackEngine = PlaybackEngine(
        backend = backend,
        mode = settings.playMode,
        clockMs = { System.currentTimeMillis() },
        sessionWriter = sessionStore::saveSession,
        recordHistory = sessionStore::recordHistory,
        initialHistoryTop = sessionStore.historyTop(),
        onEvent = { event -> _events.tryEmit(event) },
    )

    private fun persistSettings(transform: (Settings) -> Settings) {
        try {
            store.saveSettings(transform(store.loadSettings()))
        } catch (_: Exception) {
            // Settings persistence must never crash playback.
        }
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
        engine.persistSessionNow()
        engine.release()
        abandonAudioFocusInternal()
        resetEngineFromSession()
    }

    private fun resetEngineFromSession() {
        val settings = store.loadSettings()
        val fresh = buildEngine(settings)
        PlaybackSession.restore(fresh, store.loadSession(), backend::sourceExists)
        fresh.setVolume(settings.volume.toFloat())
        fresh.setMuted(settings.muted)
        fresh.setSpeed(settings.playbackSpeed)
        engine = fresh
        lastPublishedKey = null
        publishSnapshot(forcePlayer = true)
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
        if (!snap.isPlaying && snap.sleepRemainingMs == null) return
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                engine.tick()
                syncFocusWithState()
                publishSnapshot()
                val after = engine.snapshot()
                if (!after.isPlaying && after.sleepRemainingMs == null) break
            }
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
        focusPolicy.onUserPauseOrStop()
        engine.pause()
        abandonAudioFocusInternal()
        commit()
    }

    fun togglePlayPause() = runOnMain {
        if (engine.snapshot().isPlaying) {
            focusPolicy.onUserPauseOrStop()
            engine.pause()
            abandonAudioFocusInternal()
            commit()
        } else {
            play()
        }
    }

    fun next() = runOnMain { nextInternal() }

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

    fun previous() = runOnMain { previousInternal() }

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
        if (engine.snapshot().current == null) return@runOnMain
        engine.seek(positionMs)
        commit(forcePlayer = true)
    }

    fun retry() = runOnMain {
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
        focusPolicy.onUserPauseOrStop()
        engine.stop()
        abandonAudioFocusInternal()
        commit()
    }

    /** Clears every sleep timer (e.g. queue cleared). */
    fun clearQueue() = runOnMain {
        focusPolicy.onUserPauseOrStop()
        engine.clearQueue()
        abandonAudioFocusInternal()
        commit()
    }

    fun removeFromQueue(index: Int) = runOnMain {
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
        engine.playNext(item)
        // If the queue was empty the item becomes a stopped current item; a
        // countdown timer is left untouched (setAfterCurrent is cleared by the engine).
        commit()
    }

    fun appendToQueue(items: List<QueueItem>) = runOnMain {
        if (items.isEmpty()) return@runOnMain
        engine.appendToQueue(items)
        commit()
    }

    fun updateTrackMetadata(id: String, title: String, artist: String, album: String) = runOnMain {
        if (engine.updateTrackMetadata(id, title, artist, album)) {
            commit(forcePlayer = true)
        }
    }

    fun setMode(mode: PlayMode) = runOnMain {
        engine.setMode(mode)
        persistSettings { it.copy(playMode = mode) }
        commit(tick = false)
    }

    fun cycleMode() = runOnMain {
        val next = engine.snapshot().mode.next()
        engine.setMode(next)
        persistSettings { it.copy(playMode = next) }
        commit(tick = false)
    }

    fun setSpeed(speed: Double) = runOnMain {
        val safe = sanitizePlaybackSpeed(speed)
        engine.setSpeed(safe)
        persistSettings { it.copy(playbackSpeed = safe) }
        commit(tick = false)
    }

    fun setVolume(volume: Float) = runOnMain {
        engine.setVolume(volume)
        val safe = if (volume.isFinite()) volume.coerceIn(0f, 1f) else 1f
        persistSettings { it.copy(volume = safe.toDouble()) }
        commit(tick = false)
    }

    fun setMuted(muted: Boolean) = runOnMain {
        engine.setMuted(muted)
        persistSettings { it.copy(muted = muted) }
        commit(tick = false)
    }

    // -----------------------------------------------------------------------
    // Sleep timer
    // -----------------------------------------------------------------------

    fun setSleepCountdown(minutes: Int) = runOnMain {
        engine.setSleepCountdown(minutes * 60_000L)
        commit(tick = false)
    }

    fun setSleepAfterCurrent() = runOnMain {
        engine.setSleepAfterCurrent(true)
        commit(tick = false)
    }

    fun clearSleepTimer() = runOnMain {
        engine.clearSleepTimer()
        commit(tick = false)
    }

    fun clearInterruption() = runOnMain {
        engine.clearInterruption()
        publishSnapshot()
    }

    fun onHistoryCleared() = runOnMain {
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
