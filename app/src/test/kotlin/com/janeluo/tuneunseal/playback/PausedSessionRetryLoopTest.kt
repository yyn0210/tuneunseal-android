package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.model.SessionState
import com.janeluo.tuneunseal.model.Settings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ArrayDeque

/**
 * Controller-layer regression tests for the paused session-write retry loop.
 *
 * They drive the real [PlaybackEngine], real [PlaybackStorage] (with a manual
 * IO executor and manual main-thread queue so write results are delivered via
 * `postToMain` exactly like production) and [runPausedSessionRetryLoop], which
 * is the suspend loop launched by `PlaybackController.schedulePausedSessionRetry`.
 */
class PausedSessionRetryLoopTest {

    private var now = 1_000_000L

    private class StubBackend : PlaybackBackend {
        private var playing = false
        private var loaded = false
        private var position = 0L
        private val duration = 30_000L

        override fun load(item: QueueItem): PlaybackError? {
            loaded = true
            position = 0L
            return null
        }

        override fun play(): PlaybackError? {
            if (!loaded) return PlaybackError.LOAD_FAILED
            playing = true
            return null
        }

        override fun pause(): PlaybackError? {
            playing = false
            return null
        }

        override fun seekTo(positionMs: Long): PlaybackError? {
            position = positionMs.coerceAtLeast(0L)
            return null
        }

        override fun stop(): PlaybackError? {
            playing = false
            loaded = false
            position = 0L
            return null
        }

        override fun setSpeed(speed: Double) = Unit

        override fun setVolume(volume: Float) = Unit

        override fun positionMs(): Long = position

        override fun durationMs(): Long = if (loaded) duration else 0L

        override fun isPlaying(): Boolean = playing
    }

    private class ManualIoExecutor : SerialIoExecutor {
        private val tasks = ArrayDeque<() -> Unit>()
        val pending: Int get() = tasks.size

        override fun submit(task: () -> Unit) {
            tasks.addLast(task)
        }

        override fun flush(timeoutMs: Long): Boolean {
            runAll()
            return true
        }

        override fun shutdown() = Unit

        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().invoke()
        }
    }

    private class MainQueue {
        private val tasks = ArrayDeque<() -> Unit>()
        val pending: Int get() = tasks.size

        fun post(task: () -> Unit) {
            tasks.addLast(task)
        }

        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().invoke()
        }
    }

    private class FakeStorageBackend : PlaybackStorageBackend {
        var failNextSave = false
        var saveCalls = 0
        val savedSessions = ArrayList<SessionState>()

        override fun loadSettings(): Settings = Settings()

        override fun saveSettings(settings: Settings) = Unit

        override fun loadSession(): SessionState = SessionState()

        override fun saveSession(session: SessionState) {
            saveCalls += 1
            if (failNextSave) {
                failNextSave = false
                throw IllegalStateException("disk full")
            }
            savedSessions.add(session)
        }

        override fun loadHistoryTop(): String? = null

        override fun recordHistory(trackId: String, atMs: Long) = Unit
    }

    private fun item(index: Int) = QueueItem(
        id = "track-$index",
        title = "Track $index",
        artist = "Artist",
        album = "Album",
        path = "content://music/$index",
        durationMs = 30_000L,
    )

    private inner class Harness {
        val io = ManualIoExecutor()
        val main = MainQueue()
        val storageBackend = FakeStorageBackend()
        val delayedRequests = ArrayList<Long>()
        val errors = ArrayList<String>()

        val storage = PlaybackStorage(
            backend = storageBackend,
            io = io,
            postToMain = { main.post(it) },
            onError = { operation, _ -> errors.add(operation) },
        )

        /** Mirrors PlaybackController's paused retry scheduling decision. */
        fun schedulePausedRetry(): Long? {
            val snap = engine.snapshot()
            val delay = pausedSessionRetryDelayMs(
                isPlaying = snap.isPlaying,
                sleepRemainingMs = snap.sleepRemainingMs,
                retryDelayMs = engine.sessionRetryDelayMs(),
            ) ?: return null
            delayedRequests.add(delay)
            return delay
        }

        val engine = PlaybackEngine(
            backend = StubBackend(),
            mode = PlayMode.SEQUENTIAL,
            seed = 42L,
            clockMs = { now },
            wallClockMs = { now },
            sessionWriter = SessionWriter { session, onResult ->
                storage.saveSession(session) { ok ->
                    onResult(ok)
                    // Same wrapper as PlaybackController.buildEngine: an
                    // asynchronous failure re-arms the paused retry job.
                    if (!ok) schedulePausedRetry()
                }
            },
        )

        fun drainIoAndMain() {
            io.runAll()
            main.runAll()
        }

        fun runScheduledLoop(initialDelayMs: Long): List<Long> {
            val delays = ArrayList<Long>()
            runBlocking {
                runPausedSessionRetryLoop(
                    initialDelayMs = initialDelayMs,
                    engine = engine,
                    delayFn = { ms ->
                        delays.add(ms)
                        now += ms
                    },
                )
            }
            return delays
        }
    }

    @Test
    fun paused_failure_retry_write_in_flight_exits_loop_then_callback_rearms_and_success_ends() {
        val h = Harness()
        val engine = h.engine

        // Initial playing session write succeeds.
        engine.playQueue(listOf(item(0)), 0)
        engine.tick()
        h.drainIoAndMain()
        assertEquals(1, h.storageBackend.saveCalls)

        // Pausing issues a write that fails asynchronously; its result is
        // posted to the main queue (not delivered on the IO thread).
        engine.pause()
        h.storageBackend.failNextSave = true
        engine.tick()
        assertEquals(1, h.io.pending)
        assertTrue(engine.hasPendingSessionRetry().not())
        h.io.runAll()
        // Result posted but not yet delivered on main: still in flight.
        assertEquals(1, h.main.pending)
        assertTrue(engine.hasPendingSessionRetry().not())
        assertNull(engine.sessionRetryDelayMs())
        h.main.runAll()

        // Failure callback sets the 1 s backoff and schedules one paused retry.
        assertTrue(engine.hasPendingSessionRetry())
        assertEquals(1_000L, engine.sessionRetryDelayMs())
        assertEquals(listOf(1_000L), h.delayedRequests)
        assertEquals(2, h.storageBackend.saveCalls)

        // Retry tick runs after the backoff and issues an asynchronous write.
        val firstDelays = h.runScheduledLoop(1_000L)
        assertEquals(listOf(1_000L), firstDelays)
        // Exactly one save was enqueued and the loop exited; it did not spin
        // or synchronously re-enter tick() while the write was in flight.
        assertEquals(1, h.io.pending)
        assertNull(engine.sessionRetryDelayMs())
        assertFalse(engine.hasPendingSessionRetry())
        assertTrue(h.storageBackend.savedSessions.isNotEmpty())

        // Deliver the in-flight retry result as a failure on the main queue:
        // the engine arms a fresh 1 s backoff and the wrapper re-arms the loop.
        h.storageBackend.failNextSave = true
        h.drainIoAndMain()
        assertTrue(engine.hasPendingSessionRetry())
        assertEquals(1_000L, engine.sessionRetryDelayMs())
        assertEquals(listOf(1_000L, 1_000L), h.delayedRequests)
        assertEquals(3, h.storageBackend.saveCalls)

        // Second retry tick issues a write that succeeds on main; the pending
        // retry is cleared and no further loop is scheduled.
        val secondDelays = h.runScheduledLoop(1_000L)
        assertEquals(listOf(1_000L), secondDelays)
        assertEquals(1, h.io.pending)
        assertNull(engine.sessionRetryDelayMs())
        h.drainIoAndMain()
        assertFalse(engine.hasPendingSessionRetry())
        assertNull(engine.sessionRetryDelayMs())
        assertEquals(listOf(1_000L, 1_000L), h.delayedRequests)
        assertEquals(4, h.storageBackend.saveCalls)
    }

    @Test
    fun due_zero_initial_delay_still_suspends_before_the_single_retry_tick() {
        val h = Harness()
        val engine = h.engine
        engine.playQueue(listOf(item(0)), 0)
        engine.tick()
        h.drainIoAndMain()

        engine.pause()
        h.storageBackend.failNextSave = true
        engine.tick()
        h.drainIoAndMain()
        assertTrue(engine.hasPendingSessionRetry())

        // Advance the clock to the deadline: engine clamps the remaining delay
        // to 0 and the scheduler records 0 as the initial delay.
        now += 1_000L
        assertEquals(0L, engine.sessionRetryDelayMs())
        val initial = h.schedulePausedRetry()
        assertEquals(0L, initial)

        // The loop must ask the scheduler to suspend for a positive delay
        // before ticking; after the single in-flight retry tick it exits.
        val delays = h.runScheduledLoop(initial!!)
        assertEquals(listOf(1L), delays)
        assertNull(engine.sessionRetryDelayMs())
        assertEquals(1, h.io.pending)
        h.drainIoAndMain()
        assertFalse(engine.hasPendingSessionRetry())
        assertNull(engine.sessionRetryDelayMs())
    }

    @Test
    fun synchronous_failure_during_retry_tick_rearms_with_positive_delay_then_ends_on_success() {
        // A writer that completes synchronously models a failure callback
        // delivered while the retry loop is still active: the loop itself must
        // re-arm with the new positive backoff instead of looping on 0.
        var attempts = 0
        val delays = ArrayList<Long>()
        val writer = SessionWriter { _, onResult ->
            attempts += 1
            // writes: 1 initial play success, 2 pause failure, 3 retry failure, 4 retry success
            onResult(attempts == 1 || attempts == 4)
        }
        val engine = PlaybackEngine(
            backend = StubBackend(),
            mode = PlayMode.SEQUENTIAL,
            seed = 42L,
            clockMs = { now },
            wallClockMs = { now },
            sessionWriter = writer,
        )
        engine.playQueue(listOf(item(0)), 0)
        engine.tick()
        engine.pause()
        engine.tick()
        assertEquals(2, attempts)
        assertTrue(engine.hasPendingSessionRetry())
        assertEquals(1_000L, engine.sessionRetryDelayMs())

        runBlocking {
            runPausedSessionRetryLoop(
                initialDelayMs = engine.sessionRetryDelayMs()!!,
                engine = engine,
                delayFn = { ms ->
                    delays.add(ms)
                    now += ms
                },
            )
        }
        // First retry tick fails synchronously and arms a new 1 s backoff; the
        // loop re-arms rather than spinning, then the second tick succeeds.
        assertEquals(listOf(1_000L, 1_000L), delays)
        assertEquals(4, attempts)
        assertFalse(engine.hasPendingSessionRetry())
        assertNull(engine.sessionRetryDelayMs())
    }
}
