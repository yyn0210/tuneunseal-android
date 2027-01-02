package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.SessionState
import com.janeluo.tuneunseal.model.Settings
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Raw persistence operations used by [PlaybackStorage]. Every method is
 * invoked on the storage's serial IO executor, never on the main thread:
 * settings/session/history reads, `sourceExists` SAF/file probes (through
 * `sanitizeSession`), and session/history writes including `JsonStore`'s
 * fsync all happen off the main thread.
 */
internal interface PlaybackStorageBackend {
    fun loadSettings(): Settings
    fun saveSettings(settings: Settings)
    fun loadSession(): SessionState
    fun saveSession(session: SessionState)
    fun loadHistoryTop(): String?
    fun recordHistory(trackId: String, atMs: Long)
    fun loadLyricOffsets(): Map<String, Long> = emptyMap()
    fun saveLyricOffsets(offsets: Map<String, Long>) = Unit
}

internal data class StartupPlaybackState(
    val settings: Settings,
    val session: SessionState,
    val historyTop: String?,
    val lyricOffsets: Map<String, Long> = emptyMap(),
)

/** Serial background executor used for all playback persistence work. */
internal interface SerialIoExecutor {
    fun submit(task: () -> Unit)

    /** Blocks until all previously submitted tasks finish or [timeoutMs] elapses. */
    fun flush(timeoutMs: Long): Boolean

    fun shutdown()
}

/**
 * Production single-worker-thread executor. Tasks run strictly in submission
 * order on one daemon thread; [flush] waits for the pending task count to
 * reach zero.
 */
internal class ThreadSerialIoExecutor(
    name: String,
) : SerialIoExecutor {
    private val queue = LinkedBlockingQueue<Runnable>()
    private val idleLock = ReentrantLock()
    private val idleCondition = idleLock.newCondition()
    private var pending = 0

    @Volatile
    private var running = true

    private val worker = Thread({
        while (true) {
            val task = try {
                queue.take()
            } catch (_: InterruptedException) {
                break
            }
            try {
                task.run()
            } catch (_: Throwable) {
                // Storage tasks already convert failures into results; never
                // let one task kill the serial worker.
            } finally {
                idleLock.withLock {
                    pending -= 1
                    if (pending == 0) idleCondition.signalAll()
                }
            }
        }
    }, name).apply {
        isDaemon = true
        start()
    }

    override fun submit(task: () -> Unit) {
        idleLock.withLock { pending += 1 }
        queue.put(Runnable { task() })
    }

    override fun flush(timeoutMs: Long): Boolean {
        idleLock.withLock {
            var remainingNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0L))
            while (pending > 0) {
                if (remainingNanos <= 0L) return false
                try {
                    remainingNanos = idleCondition.awaitNanos(remainingNanos)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
            return true
        }
    }

    override fun shutdown() {
        running = false
        worker.interrupt()
    }
}

/**
 * Serial, off-main-thread persistence coordinator for playback settings,
 * session snapshots and history.
 *
 * - Startup loads (settings, session + source-existence sanitization, history
 *   top) run on the IO executor and post one immutable [StartupPlaybackState]
 *   back to the main thread;
 * - settings writes are read-modify-write transforms applied in order on the
 *   IO executor against its cached settings snapshot;
 * - session/history writes are enqueued on the serial executor and report
 *   success/failure back on the main thread via callbacks;
 * - [saveSessionBlocking] serializes behind queued writes and blocks (used
 *   only by service destroy to await the final flush).
 *
 * The engine state machine remains on the main thread and only hands over
 * immutable snapshots and completion callbacks.
 */
internal class PlaybackStorage(
    private val backend: PlaybackStorageBackend,
    private val io: SerialIoExecutor,
    private val postToMain: (() -> Unit) -> Unit,
    private val onHistoryChanged: () -> Unit = {},
    private val onSettingsChanged: (Settings) -> Unit = {},
    private val onError: (operation: String, error: Throwable) -> Unit = { _, _ -> },
) {
    /** Guarded by the serial IO executor (only touched from IO tasks). */
    private var cachedSettings: Settings? = null

    fun loadStartup(
        sanitizeSession: (SessionState) -> SessionState = { it },
        onLoaded: (StartupPlaybackState) -> Unit,
    ) {
        io.submit {
            val settings = try {
                backend.loadSettings()
            } catch (t: Throwable) {
                onError("loadSettings", t)
                Settings()
            }
            cachedSettings = settings
            onSettingsChanged(settings)
            val rawSession = try {
                backend.loadSession()
            } catch (t: Throwable) {
                onError("loadSession", t)
                SessionState()
            }
            val sanitized = try {
                sanitizeSession(rawSession)
            } catch (t: Throwable) {
                onError("sanitizeSession", t)
                SessionState()
            }
            val historyTop = try {
                backend.loadHistoryTop()
            } catch (t: Throwable) {
                onError("loadHistoryTop", t)
                null
            }
            val lyricOffsets = try {
                backend.loadLyricOffsets()
            } catch (t: Throwable) {
                onError("loadLyricOffsets", t)
                emptyMap()
            }
            val loaded = StartupPlaybackState(settings, sanitized, historyTop, lyricOffsets)
            postToMain { onLoaded(loaded) }
        }
    }

    /** Enqueues a read-modify-write settings update on the IO executor. */
    fun updateSettings(transform: (Settings) -> Settings) {
        io.submit {
            val current = cachedSettings ?: try {
                backend.loadSettings()
            } catch (t: Throwable) {
                onError("loadSettings", t)
                Settings()
            }
            val next = try {
                transform(current)
            } catch (t: Throwable) {
                onError("transformSettings", t)
                current
            }
            cachedSettings = next
            onSettingsChanged(next)
            try {
                backend.saveSettings(next)
            } catch (t: Throwable) {
                onError("saveSettings", t)
            }
        }
    }

    /** Enqueues a settings update and reports the persisted (sanitized) value. */
    fun updateSettings(transform: (Settings) -> Settings, onSaved: (Settings) -> Unit) {
        io.submit {
            val current = cachedSettings ?: try {
                backend.loadSettings()
            } catch (t: Throwable) {
                onError("loadSettings", t)
                Settings()
            }
            val next = try {
                transform(current)
            } catch (t: Throwable) {
                onError("transformSettings", t)
                current
            }
            cachedSettings = next
            onSettingsChanged(next)
            try {
                backend.saveSettings(next)
            } catch (t: Throwable) {
                onError("saveSettings", t)
            }
            postToMain { onSaved(next) }
        }
    }

    /**
     * Enqueues a settings update that first reloads `settings.json`, so values
     * written by other components (e.g. plugin enable/disable state) are kept.
     */
    fun updateSettingsFresh(transform: (Settings) -> Settings, onSaved: (Settings) -> Unit) {
        io.submit {
            val current = try {
                backend.loadSettings()
            } catch (t: Throwable) {
                onError("loadSettings", t)
                cachedSettings ?: Settings()
            }
            val next = try {
                transform(current)
            } catch (t: Throwable) {
                onError("transformSettings", t)
                current
            }
            cachedSettings = next
            onSettingsChanged(next)
            try {
                backend.saveSettings(next)
            } catch (t: Throwable) {
                onError("saveSettings", t)
            }
            postToMain { onSaved(next) }
        }
    }

    fun saveSession(session: SessionState, onResult: (Boolean) -> Unit) {
        io.submit {
            val ok = try {
                backend.saveSession(session)
                true
            } catch (t: Throwable) {
                onError("saveSession", t)
                false
            }
            postToMain { onResult(ok) }
        }
    }

    /**
     * Final service-destroy flush: enqueued behind any in-flight/queued
     * writes so ordering is preserved, then awaited on the calling thread
     * with a bounded timeout.
     */
    fun saveSessionBlocking(session: SessionState, timeoutMs: Long): Boolean {
        val latch = CountDownLatch(1)
        var ok = false
        io.submit {
            ok = try {
                backend.saveSession(session)
                true
            } catch (t: Throwable) {
                onError("saveSession", t)
                false
            }
            latch.countDown()
        }
        return try {
            latch.await(timeoutMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS) && ok
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    fun recordHistory(trackId: String, atMs: Long, onResult: (Boolean) -> Unit) {
        io.submit {
            val ok = try {
                backend.recordHistory(trackId, atMs)
                true
            } catch (t: Throwable) {
                onError("recordHistory", t)
                false
            }
            postToMain {
                if (ok) onHistoryChanged()
                onResult(ok)
            }
        }
    }

    /** Replaces `lyric_offsets.json` with the given per-track offset map. */
    fun saveLyricOffsets(offsets: Map<String, Long>) {
        io.submit {
            try {
                backend.saveLyricOffsets(offsets)
            } catch (t: Throwable) {
                onError("saveLyricOffsets", t)
            }
        }
    }

    fun flush(timeoutMs: Long): Boolean = io.flush(timeoutMs)

    fun shutdown() {
        io.shutdown()
    }
}
