package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.model.SessionState
import com.janeluo.tuneunseal.model.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ArrayDeque

class PlaybackStorageTest {

    private class ManualIoExecutor : SerialIoExecutor {
        private val tasks = ArrayDeque<() -> Unit>()
        var insideIo = false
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
            insideIo = true
            try {
                while (tasks.isNotEmpty()) tasks.removeFirst().invoke()
            } finally {
                insideIo = false
            }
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

    private class FakeBackend : PlaybackStorageBackend {
        val calls = ArrayList<String>()
        var settings = Settings(volume = 0.3, playMode = PlayMode.SHUFFLE, playbackSpeed = 1.5)
        var session = SessionState(
            queue = listOf(
                QueueItem(
                    id = "track-0",
                    title = "Track 0",
                    artist = "Artist",
                    album = "Album",
                    path = "content://music/0",
                    durationMs = 1_000L,
                ),
            ),
            currentIndex = 0,
            positionMs = 1234L,
        )
        var historyTop: String? = "track-0"
        var lyricOffsets: Map<String, Long> = mapOf("track-0" to 500L)
        var failNextLoadSettings = false
        var failNextSave = false
        var failNextHistory = false
        val savedSettings = ArrayList<Settings>()
        val savedSessions = ArrayList<SessionState>()
        val recorded = ArrayList<Pair<String, Long>>()
        val savedLyricOffsets = ArrayList<Map<String, Long>>()

        override fun loadSettings(): Settings {
            calls.add("loadSettings")
            if (failNextLoadSettings) {
                failNextLoadSettings = false
                throw IllegalStateException("read failed")
            }
            return settings
        }

        override fun saveSettings(settings: Settings) {
            calls.add("saveSettings")
            savedSettings.add(settings)
            this.settings = settings
        }

        override fun loadSession(): SessionState {
            calls.add("loadSession")
            return session
        }

        override fun saveSession(session: SessionState) {
            calls.add("saveSession:${session.positionMs}")
            if (failNextSave) {
                failNextSave = false
                throw IllegalStateException("disk full")
            }
            savedSessions.add(session)
            this.session = session
        }

        override fun loadHistoryTop(): String? {
            calls.add("loadHistoryTop")
            return historyTop
        }

        override fun recordHistory(trackId: String, atMs: Long) {
            calls.add("recordHistory:$trackId")
            if (failNextHistory) {
                failNextHistory = false
                throw IllegalStateException("disk full")
            }
            recorded.add(trackId to atMs)
        }

        override fun loadLyricOffsets(): Map<String, Long> {
            calls.add("loadLyricOffsets")
            return lyricOffsets
        }

        override fun saveLyricOffsets(offsets: Map<String, Long>) {
            calls.add("saveLyricOffsets")
            savedLyricOffsets.add(offsets)
            lyricOffsets = offsets
        }
    }

    private class Harness {
        val io = ManualIoExecutor()
        val main = MainQueue()
        val backend = FakeBackend()
        val errors = ArrayList<String>()
        val historyNotifications = ArrayList<Unit>()

        val storage = PlaybackStorage(
            backend = backend,
            io = io,
            postToMain = { main.post(it) },
            onHistoryChanged = { historyNotifications.add(Unit) },
            onError = { operation, _ -> errors.add(operation) },
        )
    }

    @Test
    fun startup_load_and_source_probes_run_only_on_io_executor() {
        val h = Harness()
        var loaded: StartupPlaybackState? = null
        var sanitizeCalledInsideIo = false
        var sanitizeCalled = false
        h.storage.loadStartup(
            sanitizeSession = { saved ->
                sanitizeCalled = true
                sanitizeCalledInsideIo = h.io.insideIo
                saved
            },
            onLoaded = { loaded = it },
        )

        // Nothing touched the backend or main thread before the IO task ran.
        assertTrue(h.backend.calls.isEmpty())
        assertFalse(sanitizeCalled)
        assertNull(loaded)

        h.io.runAll()

        assertEquals(
            listOf("loadSettings", "loadSession", "loadHistoryTop", "loadLyricOffsets"),
            h.backend.calls,
        )
        assertTrue(sanitizeCalled)
        assertTrue(sanitizeCalledInsideIo)
        // Result is posted to main, not applied on the IO thread.
        assertNull(loaded)
        assertEquals(1, h.main.pending)

        h.main.runAll()
        assertEquals(h.backend.settings, loaded!!.settings)
        assertEquals(h.backend.session, loaded!!.session)
        assertEquals("track-0", loaded!!.historyTop)
        assertEquals(mapOf("track-0" to 500L), loaded!!.lyricOffsets)
    }

    @Test
    fun lyric_offset_writes_run_on_io_and_preserve_order() {
        val h = Harness()
        h.storage.loadStartup { }
        h.storage.saveLyricOffsets(mapOf("track-0" to 500L))
        h.storage.saveLyricOffsets(emptyMap())

        assertTrue(h.backend.savedLyricOffsets.isEmpty())
        h.io.runAll()

        assertEquals(listOf(mapOf("track-0" to 500L), emptyMap<String, Long>()), h.backend.savedLyricOffsets)
    }

    @Test
    fun startup_load_failure_falls_back_to_defaults_and_reports_error() {
        val h = Harness()
        h.backend.failNextLoadSettings = true
        var loaded: StartupPlaybackState? = null
        h.storage.loadStartup(
            sanitizeSession = { throw IllegalStateException("probe failed") },
            onLoaded = { loaded = it },
        )
        h.io.runAll()
        h.main.runAll()

        assertEquals(Settings(), loaded!!.settings)
        assertEquals(SessionState(), loaded!!.session)
        assertEquals("track-0", loaded!!.historyTop)
        assertEquals(listOf("loadSettings", "sanitizeSession"), h.errors)
    }

    @Test
    fun settings_updates_are_serialized_read_modify_write_on_io() {
        val h = Harness()
        h.storage.loadStartup { }
        h.storage.updateSettings { it.copy(volume = 0.5) }
        h.storage.updateSettings { it.copy(muted = true) }

        // No disk read/write on the calling thread before the IO executor runs.
        assertTrue(h.backend.savedSettings.isEmpty())
        assertTrue(h.backend.calls.isEmpty())

        h.io.runAll()

        // Single load (cached snapshot) + two ordered saves, second builds on the first.
        assertEquals(1, h.backend.calls.count { it == "loadSettings" })
        assertEquals(2, h.backend.savedSettings.size)
        val first = h.backend.savedSettings[0]
        val second = h.backend.savedSettings[1]
        // Started from loaded settings (volume 0.3, shuffle): first update changes only
        // volume; the second builds on the first and adds muted=true.
        assertEquals(0.5, first.volume, 0.0)
        assertEquals(PlayMode.SHUFFLE, first.playMode)
        assertFalse(first.muted)
        assertEquals(0.5, second.volume, 0.0)
        assertTrue(second.muted)
        assertEquals(PlayMode.SHUFFLE, second.playMode)
    }

    @Test
    fun settings_transform_failure_keeps_previous_value_and_does_not_break_following_updates() {
        val h = Harness()
        h.storage.loadStartup { }
        h.io.runAll()
        h.backend.calls.clear()
        var failOnce = true
        // Replace backend behavior via a failing transform: simulate save failure separately
        // by toggling failNextSave is session-only, so use a throwing transform instead.
        h.storage.updateSettings {
            if (failOnce) {
                failOnce = false
                throw IllegalStateException("bad transform")
            }
            it.copy(volume = 0.7)
        }
        h.storage.updateSettings { it.copy(volume = 0.9) }
        h.io.runAll()

        assertEquals(listOf("transformSettings"), h.errors)
        assertEquals(2, h.backend.savedSettings.size)
        assertEquals(0.3, h.backend.savedSettings[0].volume, 0.0)
        assertEquals(0.9, h.backend.savedSettings[1].volume, 0.0)
    }

    @Test
    fun session_writes_preserve_order_and_report_failure_on_main() {
        val h = Harness()
        val first = SessionState(positionMs = 100L)
        val second = SessionState(positionMs = 200L)
        val results = ArrayList<Boolean>()
        h.backend.failNextSave = true

        h.storage.saveSession(first) { results.add(it) }
        h.storage.saveSession(second) { results.add(it) }

        assertTrue(h.backend.savedSessions.isEmpty())
        assertTrue(results.isEmpty())

        h.io.runAll()
        // Results are delivered on the main queue, not on the IO thread.
        assertTrue(results.isEmpty())
        assertEquals(2, h.main.pending)
        h.main.runAll()

        assertEquals(listOf(false, true), results)
        assertEquals(listOf(second), h.backend.savedSessions)
        assertEquals(listOf("saveSession"), h.errors)
    }

    @Test
    fun history_write_failure_reports_false_without_notification_and_success_notifies() {
        val h = Harness()
        val results = ArrayList<Boolean>()
        h.backend.failNextHistory = true

        h.storage.recordHistory("track-a", 10L) { results.add(it) }
        h.storage.recordHistory("track-b", 20L) { results.add(it) }

        h.io.runAll()
        h.main.runAll()

        assertEquals(listOf(false, true), results)
        assertEquals(listOf("track-b" to 20L), h.backend.recorded)
        assertEquals(1, h.historyNotifications.size)
        assertEquals(listOf("recordHistory"), h.errors)
    }

    @Test
    fun save_session_blocking_runs_after_queued_writes_and_waits_for_completion() {
        val saved = ArrayList<Long>()
        val backend = object : PlaybackStorageBackend {
            override fun loadSettings(): Settings = Settings()

            override fun saveSettings(settings: Settings) = Unit

            override fun loadSession(): SessionState = SessionState()

            override fun saveSession(session: SessionState) {
                Thread.sleep(30L)
                synchronized(saved) { saved.add(session.positionMs) }
            }

            override fun loadHistoryTop(): String? = null

            override fun recordHistory(trackId: String, atMs: Long) = Unit
        }
        val io = ThreadSerialIoExecutor("playback-storage-test")
        try {
            val storage = PlaybackStorage(
                backend = backend,
                io = io,
                postToMain = { },
            )
            val queuedResult = ArrayList<Boolean>()
            storage.saveSession(SessionState(positionMs = 100L)) { queuedResult.add(it) }
            val ok = storage.saveSessionBlocking(SessionState(positionMs = 200L), timeoutMs = 2_000L)
            assertTrue(ok)
            synchronized(saved) {
                assertEquals(listOf(100L, 200L), saved.toList())
            }
            assertTrue(storage.flush(1_000L))
        } finally {
            io.shutdown()
        }
    }

    @Test
    fun save_session_blocking_reports_false_when_final_write_fails() {
        val io = ThreadSerialIoExecutor("playback-storage-test-fail")
        try {
            val backend = object : PlaybackStorageBackend {
                override fun loadSettings(): Settings = Settings()

                override fun saveSettings(settings: Settings) = Unit

                override fun loadSession(): SessionState = SessionState()

                override fun saveSession(session: SessionState) {
                    throw IllegalStateException("disk full")
                }

                override fun loadHistoryTop(): String? = null

                override fun recordHistory(trackId: String, atMs: Long) = Unit
            }
            val errors = ArrayList<String>()
            val storage = PlaybackStorage(
                backend = backend,
                io = io,
                postToMain = { },
                onError = { op, _ -> errors.add(op) },
            )
            assertFalse(storage.saveSessionBlocking(SessionState(positionMs = 400L), timeoutMs = 1_000L))
            assertEquals(listOf("saveSession"), errors)
        } finally {
            io.shutdown()
        }
    }
}
