package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.model.SessionState
import com.janeluo.tuneunseal.model.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackEngineTest {

    private var now = 1_000_000L

    private fun item(index: Int, durationMs: Long = 1_000L) = QueueItem(
        id = "track-$index",
        title = "Track $index",
        artist = "Artist",
        album = "Album",
        path = "C:/music/track-$index.mp3",
        durationMs = durationMs,
    )

    private fun items(count: Int, durationMs: Long = 1_000L) = (0 until count).map { item(it, durationMs) }

    private fun engine(
        fake: FakePlaybackBackend = FakePlaybackBackend(),
        mode: PlayMode = PlayMode.SEQUENTIAL,
        store: SessionStore? = null,
    ): PlaybackEngine = PlaybackEngine(
        backend = fake,
        mode = mode,
        seed = 42L,
        clockMs = { now },
        wallClockMs = { now },
        sessionWriter = store?.let { s ->
            SessionWriter { session, onResult ->
                s.saveSession(session)
                onResult(true)
            }
        },
        recordHistory = store?.let { s ->
            HistoryRecorder { id, atMs, onResult ->
                s.recordHistory(id, atMs)
                onResult(true)
            }
        },
        initialHistoryTop = store?.historyTop(),
    )

    // ---------------------------------------------------------------------
    // Speed (desktop parity: speed_updates_snapshot_output_and_sanitizes)
    // ---------------------------------------------------------------------

    @Test
    fun speed_updates_snapshot_output_and_sanitizes() {
        val fake = FakePlaybackBackend(fixedDurationMs = 10_000L)
        val engine = engine(fake, PlayMode.SEQUENTIAL)
        fake.fixedDurationMs = 10_000L
        engine.playQueue(items(2, 10_000L), 0)
        assertEquals(1.0, engine.snapshot().speed, 0.0)
        assertEquals(1.0, fake.speed, 0.0)

        engine.setSpeed(1.5)
        assertEquals(1.5, engine.snapshot().speed, 0.0)
        assertEquals(1.5, fake.speed, 0.0)
        assertEquals(1, fake.loadCount)

        fake.advance(2_000L)
        engine.tick()
        assertEquals(2_000L, engine.snapshot().positionMs)

        engine.setSpeed(2.0)
        assertEquals(2.0, fake.speed, 0.0)
        engine.next()
        assertEquals(2.0, engine.snapshot().speed, 0.0)
        assertEquals(2.0, fake.speed, 0.0)

        engine.setSpeed(9.0)
        assertEquals(1.0, engine.snapshot().speed, 0.0)
        assertEquals(1.0, fake.speed, 0.0)
        engine.setSpeed(Double.NaN)
        assertEquals(1.0, engine.snapshot().speed, 0.0)
    }

    // ---------------------------------------------------------------------
    // Sleep timer (desktop engine_parity_tests)
    // ---------------------------------------------------------------------

    @Test
    fun sleep_countdown_pauses_at_deadline_and_clears() {
        val fake = FakePlaybackBackend(30_000L)
        val engine = engine(fake, PlayMode.SEQUENTIAL)
        fake.fixedDurationMs = 30_000L
        engine.playQueue(items(2, 30_000L), 0)
        val base = now
        engine.setSleepCountdown(10_000L, base)
        assertEquals(10_000L, engine.snapshot().sleepRemainingMs)
        assertFalse(engine.snapshot().sleepAfterCurrent)

        fake.advance(3_000L)
        engine.tickAt(base + 3_000L)
        assertEquals(7_000L, engine.snapshot().sleepRemainingMs)
        assertTrue(engine.snapshot().isPlaying)

        engine.tickAt(base + 10_000L)
        val snapshot = engine.snapshot()
        assertFalse(snapshot.isPlaying)
        assertNull(snapshot.sleepRemainingMs)
        assertEquals(3_000L, snapshot.positionMs)
        assertEquals(0, snapshot.queueIndex)
        assertFalse(fake.playing)

        // While already paused, the deadline only clears the timer.
        engine.setSleepCountdown(5_000L, base + 20_000L)
        engine.tickAt(base + 30_000L)
        assertNull(engine.snapshot().sleepRemainingMs)
        assertFalse(engine.snapshot().isPlaying)
        assertEquals(3_000L, engine.snapshot().positionMs)
    }

    @Test
    fun sleep_timer_counts_down_while_paused() {
        val fake = FakePlaybackBackend(30_000L)
        val engine = engine(fake)
        engine.playQueue(items(1, 30_000L), 0)
        engine.setSleepCountdown(10_000L, now)
        engine.togglePlayPause()
        assertFalse(engine.snapshot().isPlaying)
        engine.tickAt(now + 4_000L)
        assertEquals(6_000L, engine.snapshot().sleepRemainingMs)
    }

    @Test
    fun sleep_after_current_stops_without_advancing() {
        val fake = FakePlaybackBackend(5_000L)
        val engine = engine(fake, PlayMode.REPEAT_ALL)
        fake.fixedDurationMs = 5_000L
        engine.playQueue(items(3, 5_000L), 1)
        engine.setSleepAfterCurrent(true)
        assertTrue(engine.snapshot().sleepAfterCurrent)
        assertNull(engine.snapshot().sleepRemainingMs)

        fake.complete()
        engine.tick()
        val snapshot = engine.snapshot()
        assertFalse(snapshot.isPlaying)
        assertFalse(snapshot.sleepAfterCurrent)
        assertEquals(1, snapshot.queueIndex)
        assertEquals("track-1", snapshot.current?.id)
        assertEquals(0L, snapshot.positionMs)
    }

    @Test
    fun sleep_after_current_survives_tick_until_natural_end_and_cancels_on_manual_change() {
        val fake = FakePlaybackBackend(5_000L)
        val engine = engine(fake, PlayMode.SEQUENTIAL)
        engine.playQueue(items(3, 5_000L), 0)
        engine.setSleepAfterCurrent(true)
        engine.next()
        assertFalse(engine.snapshot().sleepAfterCurrent)
        assertEquals(1, engine.snapshot().queueIndex)

        val base = now
        engine.setSleepCountdown(60_000L, base)
        engine.next()
        assertEquals(60_000L, engine.snapshot().sleepRemainingMs)
        assertEquals(2, engine.snapshot().queueIndex)

        engine.setSleepCountdown(60_000L, base)
        engine.playQueue(items(2, 5_000L), 0)
        assertEquals(60_000L, engine.snapshot().sleepRemainingMs)
        engine.setSleepAfterCurrent(true)
        engine.playQueue(items(2, 5_000L), 0)
        assertFalse(engine.snapshot().sleepAfterCurrent)

        engine.clearQueue()
        assertNull(engine.snapshot().sleepRemainingMs)
        assertFalse(engine.snapshot().sleepAfterCurrent)
    }

    @Test
    fun clear_sleep_timer_cancels_both_modes() {
        val fake = FakePlaybackBackend()
        val engine = engine(fake)
        engine.playQueue(items(2), 0)
        engine.setSleepCountdown(10_000L, now)
        engine.clearSleepTimer()
        assertNull(engine.snapshot().sleepRemainingMs)
        engine.setSleepAfterCurrent(true)
        engine.clearSleepTimer()
        assertFalse(engine.snapshot().sleepAfterCurrent)
    }

    // ---------------------------------------------------------------------
    // Queue / restore / engine parity
    // ---------------------------------------------------------------------

    @Test
    fun play_queue_starts_and_pause_resume_keeps_position() {
        val fake = FakePlaybackBackend(10_000L)
        val engine = engine(fake)
        engine.playQueue(items(3, 10_000L), 1)
        val playing = engine.snapshot()
        assertTrue(playing.isPlaying)
        assertEquals("track-1", playing.current?.id)
        assertEquals(3, playing.queueLen)

        fake.advance(2_500L)
        engine.tick()
        assertEquals(2_500L, engine.snapshot().positionMs)

        engine.togglePlayPause()
        fake.advance(1_000L)
        engine.tick()
        assertFalse(engine.snapshot().isPlaying)
        assertEquals(2_500L, engine.snapshot().positionMs)

        engine.togglePlayPause()
        assertTrue(engine.snapshot().isPlaying)
        assertEquals(1, fake.loadCount)
        assertTrue(fake.playing)
    }

    @Test
    fun seek_is_clamped_and_failure_restores_position() {
        val fake = FakePlaybackBackend(10_000L)
        val engine = engine(fake)
        engine.playQueue(items(1, 10_000L), 0)
        engine.seek(20_000L)
        assertEquals(10_000L, engine.snapshot().positionMs)
        engine.seek(-5L)
        assertEquals(0L, engine.snapshot().positionMs)
        engine.seek(4_000L)
        assertEquals(4_000L, engine.snapshot().positionMs)
        fake.failNextSeek = PlaybackError.SEEK_FAILED
        engine.seek(6_000L)
        assertEquals(4_000L, engine.snapshot().positionMs)
        assertEquals(PlaybackError.SEEK_FAILED, engine.snapshot().lastError)
    }

    @Test
    fun volume_is_clamped_and_mute_preserves_stored_volume() {
        val fake = FakePlaybackBackend()
        val engine = engine(fake)
        engine.setVolume(2f)
        assertEquals(1f, engine.snapshot().volume, 0f)
        assertEquals(1f, fake.volume, 0f)
        engine.setVolume(0.4f)
        engine.setMuted(true)
        assertEquals(0f, fake.volume, 0f)
        assertEquals(0.4f, engine.snapshot().volume, 0f)
        engine.setMuted(false)
        assertEquals(0.4f, fake.volume, 0f)
        engine.setVolume(Float.NaN)
        assertEquals(1f, engine.snapshot().volume, 0f)
    }

    @Test
    fun sequential_stops_at_end_but_keeps_current() {
        val fake = FakePlaybackBackend(5_000L)
        val engine = engine(fake, PlayMode.SEQUENTIAL)
        engine.playQueue(items(2, 5_000L), 0)
        fake.complete()
        engine.tick()
        assertEquals(1, engine.snapshot().queueIndex)
        assertTrue(engine.snapshot().isPlaying)
        fake.complete()
        engine.tick()
        val snapshot = engine.snapshot()
        assertFalse(snapshot.isPlaying)
        assertEquals(1, snapshot.queueIndex)
        assertEquals("track-1", snapshot.current?.id)
        assertEquals(0L, snapshot.positionMs)
    }

    @Test
    fun repeat_one_replays_current_on_natural_end_but_manual_next_moves_on() {
        val fake = FakePlaybackBackend(5_000L)
        val engine = engine(fake, PlayMode.REPEAT_ONE)
        engine.playQueue(items(2, 5_000L), 0)
        fake.complete()
        engine.tick()
        assertEquals(0, engine.snapshot().queueIndex)
        assertTrue(engine.snapshot().isPlaying)
        assertFalse(fake.finished)
        assertEquals(2, fake.loadCount)
        engine.next()
        assertEquals(1, engine.snapshot().queueIndex)
    }

    @Test
    fun stop_clears_position_and_current_is_retained() {
        val fake = FakePlaybackBackend(10_000L)
        val engine = engine(fake)
        engine.playQueue(items(1, 10_000L), 0)
        fake.advance(3_000L)
        engine.tick()
        engine.stop()
        val snapshot = engine.snapshot()
        assertFalse(snapshot.isPlaying)
        assertEquals(0L, snapshot.positionMs)
        assertEquals("track-0", snapshot.current?.id)
        // toggle after stop reloads current track and plays
        engine.togglePlayPause()
        assertTrue(engine.snapshot().isPlaying)
        assertEquals(2, fake.loadCount)
    }

    @Test
    fun play_next_keeps_current_and_empty_queue_becomes_sole_current_without_playing() {
        val fake = FakePlaybackBackend()
        val engine = engine(fake)
        engine.playQueue(items(2), 0)
        engine.playNext(item(9))
        assertEquals("track-0", engine.snapshot().current?.id)
        assertEquals(0, engine.snapshot().queueIndex)
        assertEquals(listOf("track-0", "track-9", "track-1"), engine.snapshot().queue.map { it.id })
        assertTrue(engine.snapshot().isPlaying)

        val empty = engine(FakePlaybackBackend())
        empty.playNext(item(5))
        val snapshot = empty.snapshot()
        assertEquals("track-5", snapshot.current?.id)
        assertEquals(0, snapshot.queueIndex)
        assertFalse(snapshot.isPlaying)
    }

    @Test
    fun remove_from_queue_stops_when_current_removed_and_selects_successor_then_previous() {
        val fake = FakePlaybackBackend(5_000L)
        val engine = engine(fake)
        engine.playQueue(items(3, 5_000L), 1)
        fake.advance(2_000L)
        engine.tick()
        engine.removeFromQueue(0)
        assertEquals("track-1", engine.snapshot().current?.id)
        assertEquals(0, engine.snapshot().queueIndex)
        assertTrue(engine.snapshot().isPlaying)
        engine.removeFromQueue(0)
        assertEquals("track-2", engine.snapshot().current?.id)
        assertEquals(0, engine.snapshot().queueIndex)
        assertFalse(engine.snapshot().isPlaying)
        assertEquals(0L, engine.snapshot().positionMs)
        engine.removeFromQueue(0)
        assertTrue(engine.snapshot().isEmpty)
        assertNull(engine.snapshot().current)
    }

    @Test
    fun failed_load_sets_error_and_retry_recovers() {
        val fake = FakePlaybackBackend()
        val engine = engine(fake)
        fake.failNextLoad = PlaybackError.MISSING_SOURCE
        engine.playQueue(items(1), 0)
        assertEquals(PlaybackError.MISSING_SOURCE, engine.snapshot().lastError)
        assertFalse(engine.snapshot().isPlaying)
        engine.retry()
        assertNull(engine.snapshot().lastError)
        assertTrue(engine.snapshot().isPlaying)
    }

    @Test
    fun play_failure_is_reported_and_toggle_retries() {
        val fake = FakePlaybackBackend()
        val engine = engine(fake)
        fake.failNextPlay = PlaybackError.PLAYBACK_FAILED
        engine.playQueue(items(1), 0)
        assertEquals(PlaybackError.PLAYBACK_FAILED, engine.snapshot().lastError)
        assertFalse(engine.snapshot().isPlaying)
        engine.togglePlayPause()
        assertTrue(engine.snapshot().isPlaying)
        assertNull(engine.snapshot().lastError)
    }

    @Test
    fun async_backend_error_is_surfaced_without_crashing() {
        val fake = FakePlaybackBackend()
        val engine = engine(fake)
        engine.playQueue(items(1), 0)
        fake.asyncError = PlaybackError.UNSUPPORTED_FORMAT
        engine.tick()
        assertEquals(PlaybackError.UNSUPPORTED_FORMAT, engine.snapshot().lastError)
        assertFalse(engine.snapshot().isPlaying)
        assertEquals("track-0", engine.snapshot().current?.id)
    }

    @Test
    fun set_speed_does_not_reset_and_next_track_keeps_speed() {
        val fake = FakePlaybackBackend(10_000L)
        val engine = engine(fake)
        engine.playQueue(items(2, 10_000L), 0)
        fake.advance(2_000L)
        engine.tick()
        engine.setSpeed(1.25)
        engine.next()
        assertEquals(1.25, engine.snapshot().speed, 0.0)
        assertEquals(1.25, fake.speed, 0.0)
        assertEquals(0L, engine.snapshot().positionMs)
    }

    // ---------------------------------------------------------------------
    // Session restore / sanitize / throttled saving / history
    // ---------------------------------------------------------------------

    @Test
    fun restore_removes_missing_sources_and_restores_paused_at_clamped_position() {
        val fake = FakePlaybackBackend(5_000L)
        val engine = engine(fake)
        val saved = SessionState(
            queue = listOf(item(0, 5_000L), item(1, 5_000L), item(2, 5_000L)),
            currentIndex = 2,
            positionMs = 99_000L,
        )
        val restored = PlaybackSession.restore(engine, saved) { path -> !path.endsWith("0.mp3") && !path.endsWith("1.mp3") }
        assertEquals(1, restored.queue.size)
        assertEquals(0, restored.currentIndex)
        val snapshot = engine.snapshot()
        assertEquals("track-2", snapshot.current?.id)
        assertEquals(0, snapshot.queueIndex)
        assertEquals(5_000L, snapshot.positionMs)
        assertFalse(snapshot.isPlaying)
        assertEquals(1, snapshot.queueLen)

        engine.togglePlayPause()
        assertEquals(5_000L, fake.position)
        assertTrue(fake.playing)
    }

    @Test
    fun restore_handles_missing_current_and_empty_queue() {
        val fake = FakePlaybackBackend()
        val engine = engine(fake)
        val saved = SessionState(
            queue = listOf(item(0), item(1), item(2)),
            currentIndex = 2,
            positionMs = 500L,
        )
        val restored = PlaybackSession.restore(engine, saved) { !it.endsWith("2.mp3") }
        assertEquals(2, restored.queue.size)
        assertEquals(1, restored.currentIndex)
        assertEquals(0L, restored.positionMs)
        assertEquals("track-1", engine.snapshot().current?.id)

        val empty = PlaybackSession.restore(engine, saved) { false }
        assertTrue(empty.queue.isEmpty())
        assertTrue(engine.snapshot().isEmpty)
        assertFalse(engine.snapshot().isPlaying)
    }

    @Test
    fun corrupt_session_falls_back_to_empty_queue() {
        val fake = FakePlaybackBackend()
        val engine = engine(fake)
        val restored = PlaybackSession.restore(engine, SessionState()) { true }
        assertTrue(restored.queue.isEmpty())
        assertTrue(engine.snapshot().isEmpty)
    }

    @Test
    fun restores_without_autoplay_and_does_not_start_backend() {
        val fake = FakePlaybackBackend()
        val engine = engine(fake)
        PlaybackSession.restore(
            engine,
            SessionState(queue = items(2), currentIndex = 1, positionMs = 400L),
        ) { true }
        assertFalse(engine.snapshot().isPlaying)
        assertEquals(0, fake.playCount)
        assertEquals(0, fake.loadCount)
        assertEquals(400L, engine.snapshot().positionMs)
    }

    @Test
    fun session_throttled_to_every_two_seconds_while_playing_and_saved_on_state_change() {
        val fake = FakePlaybackBackend(30_000L)
        val store = InMemorySessionStore()
        val engine = engine(fake, PlayMode.SEQUENTIAL, store)
        engine.playQueue(items(2, 30_000L), 0)
        // First tick after playQueue persists (dirty state).
        engine.tick()
        val savesAfterStart = store.saveCount
        assertTrue(savesAfterStart >= 1)
        assertEquals("track-0", store.saved.queue[store.saved.currentIndex!!].id)

        // Tick at the service's ~10 Hz cadence so no single tick looks like a seek jump.
        repeat(5) {
            fake.advance(100L)
            now += 100L
            engine.tick()
        }
        assertEquals(savesAfterStart, store.saveCount)

        repeat(20) {
            fake.advance(100L)
            now += 100L
            engine.tick()
        }
        assertEquals(savesAfterStart + 1, store.saveCount)
        assertEquals(2_000L, store.saved.positionMs)

        // Pausing saves immediately with the position at pause time.
        engine.togglePlayPause()
        engine.tick()
        assertEquals(savesAfterStart + 2, store.saveCount)
        assertEquals(2_500L, store.saved.positionMs)

        // State change (next) saves on next tick.
        engine.next()
        engine.tick()
        assertEquals("track-1", store.saved.queue[store.saved.currentIndex!!].id)
    }

    @Test
    fun seek_persists_session_via_position_jump() {
        val fake = FakePlaybackBackend(30_000L)
        val store = InMemorySessionStore()
        val engine = engine(fake, PlayMode.SEQUENTIAL, store)
        engine.playQueue(items(1, 30_000L), 0)
        engine.tick()
        val before = store.saveCount
        engine.seek(12_000L)
        engine.tick()
        assertEquals(before + 1, store.saveCount)
        assertEquals(12_000L, store.saved.positionMs)
    }

    @Test
    fun history_records_real_playback_and_dedupes_top() {
        val fake = FakePlaybackBackend(5_000L)
        val store = InMemorySessionStore()
        val engine = engine(fake, PlayMode.REPEAT_ALL, store)
        engine.playQueue(items(2, 5_000L), 0)
        engine.tick()
        engine.tick()
        assertEquals(listOf("track-0"), store.historyWrites.map { it.first })
        engine.next()
        engine.tick()
        assertEquals(listOf("track-0", "track-1"), store.historyWrites.map { it.first })
        engine.setMode(PlayMode.REPEAT_ONE)
        engine.next() // moves to 0 in repeat one manual
        engine.tick()
        assertEquals("track-0", store.historyWrites.last().first)
        assertEquals(3, store.historyWrites.size)
    }

    @Test
    fun history_skips_remote_source_label_items() {
        val fake = FakePlaybackBackend(5_000L)
        val store = InMemorySessionStore()
        val engine = engine(fake, PlayMode.SEQUENTIAL, store)
        val remote = item(0).copy(sourceLabel = "plugin")
        engine.playQueue(listOf(remote), 0)
        engine.tick()
        assertTrue(store.historyWrites.isEmpty())
    }

    @Test
    fun persisted_session_matches_desktop_schema_fields() {
        val fake = FakePlaybackBackend(10_000L)
        val store = InMemorySessionStore()
        val engine = engine(fake, PlayMode.SEQUENTIAL, store)
        engine.playQueue(items(2, 10_000L), 1)
        fake.advance(1_500L)
        engine.tick()
        val saved = store.saved
        assertEquals(listOf("track-0", "track-1"), saved.queue.map { it.id })
        assertEquals(1, saved.currentIndex)
        assertEquals(1_500L, saved.positionMs)
    }

    @Test
    fun empty_and_invalid_queue_replacements_stop_cleanly() {
        val fake = FakePlaybackBackend()
        val engine = engine(fake)
        engine.playQueue(items(2), 0)
        engine.playQueue(emptyList(), 0)
        assertTrue(engine.snapshot().isEmpty)
        assertFalse(engine.snapshot().isPlaying)
        assertEquals(0L, engine.snapshot().durationMs)
        engine.togglePlayPause()
        engine.next()
        engine.previous()
        engine.seek(1_000L)
        engine.tick()
        assertFalse(engine.snapshot().isPlaying)
        engine.playQueue(items(2), 5)
        assertNull(engine.snapshot().current)
        assertNull(engine.snapshot().queueIndex)
        assertEquals(2, engine.snapshot().queueLen)
        assertFalse(engine.snapshot().isPlaying)
        engine.togglePlayPause()
        assertFalse(engine.snapshot().isPlaying)
    }

    @Test
    fun update_metadata_updates_queue_items() {
        val fake = FakePlaybackBackend()
        val store = InMemorySessionStore()
        val engine = engine(fake, PlayMode.SEQUENTIAL, store)
        engine.playQueue(items(2), 0)
        assertTrue(engine.updateTrackMetadata("track-0", "Title", "Artist2", "Album2"))
        assertEquals("Title", engine.snapshot().current?.title)
        assertNotNull(engine.snapshot().queue.firstOrNull { it.title == "Title" })
    }

    @Test
    fun release_does_not_write_and_current_session_carries_position() {
        val fake = FakePlaybackBackend(10_000L)
        val store = InMemorySessionStore()
        val engine = engine(fake, PlayMode.SEQUENTIAL, store)
        engine.playQueue(items(1, 10_000L), 0)
        fake.advance(700L)
        engine.tick()
        val savesBeforeRelease = store.saveCount
        assertEquals(700L, engine.currentSession().positionMs)
        engine.release()
        assertEquals(savesBeforeRelease, store.saveCount)
        assertEquals(700L, store.saved.positionMs)
    }

    @Test
    fun in_flight_write_failure_keeps_dirty_and_retries_after_throttle() {
        val fake = FakePlaybackBackend(30_000L)
        val writer = ManualSessionWriter()
        val engine = PlaybackEngine(
            backend = fake,
            mode = PlayMode.SEQUENTIAL,
            seed = 42L,
            clockMs = { now },
            wallClockMs = { now },
            sessionWriter = writer,
        )
        engine.playQueue(items(1, 30_000L), 0)
        engine.tick()
        assertEquals(1, writer.requests.size)
        assertEquals(0L, writer.requests[0].first.positionMs)

        // A tick while the write is in flight coalesces, never overlaps writes.
        fake.advance(500L)
        now += 500L
        engine.tick()
        assertEquals(1, writer.requests.size)

        // Failure: bookkeeping is not advanced, state stays dirty, retry is throttled.
        writer.requests[0].second(false)
        now += 100L
        engine.tick()
        assertEquals(1, writer.requests.size)
        assertEquals(500L, engine.snapshot().positionMs)

        // After the 1s retry delay the next tick writes the newest snapshot.
        now += 900L
        engine.tick()
        assertEquals(2, writer.requests.size)
        assertEquals(500L, writer.requests[1].first.positionMs)
        writer.requests[1].second(true)

        // Success cleared dirty: no immediate extra write inside the 2s window.
        fake.advance(100L)
        now += 100L
        engine.tick()
        assertEquals(2, writer.requests.size)
    }

    @Test
    fun mutation_during_in_flight_write_is_persisted_by_the_follow_up_write() {
        val fake = FakePlaybackBackend(10_000L)
        val writer = ManualSessionWriter()
        val engine = PlaybackEngine(
            backend = fake,
            mode = PlayMode.SEQUENTIAL,
            seed = 42L,
            clockMs = { now },
            wallClockMs = { now },
            sessionWriter = writer,
        )
        engine.playQueue(items(2, 10_000L), 0)
        engine.tick()
        assertEquals(1, writer.requests.size)
        assertEquals("Track 0", writer.requests[0].first.queue.first().title)

        assertTrue(engine.updateTrackMetadata("track-0", "Edited", "Artist 2", "Album 2"))
        engine.tick()
        assertEquals(1, writer.requests.size) // still in flight

        // Completing the stale write triggers exactly one queued follow-up with new metadata.
        writer.requests[0].second(true)
        assertEquals(2, writer.requests.size)
        val second = writer.requests[1].first.queue.first { it.id == "track-0" }
        assertEquals("Edited", second.title)
        assertEquals("Artist 2", second.artist)
        assertEquals("Album 2", second.album)

        writer.requests[1].second(true)
        engine.tick()
        assertEquals(2, writer.requests.size)
    }

    @Test
    fun throwing_history_recorder_is_isolated_and_retried_with_throttle() {
        val fake = FakePlaybackBackend(5_000L)
        var attempts = 0
        var fail = true
        val engine = PlaybackEngine(
            backend = fake,
            mode = PlayMode.REPEAT_ALL,
            seed = 42L,
            clockMs = { now },
            wallClockMs = { now },
            recordHistory = HistoryRecorder { _, _, onResult ->
                attempts += 1
                if (fail) throw IllegalStateException("disk full") else onResult(true)
            },
        )
        engine.playQueue(items(1, 5_000L), 0)
        engine.tick()
        assertEquals(1, attempts)
        assertTrue(engine.snapshot().isPlaying)
        assertEquals(1, engine.snapshot().queueLen)
        assertNull(engine.snapshot().lastError)

        now += 100L
        engine.tick()
        assertEquals(1, attempts) // throttled

        fail = false
        now += 1_000L
        engine.tick()
        assertEquals(2, attempts)

        now += 100L
        engine.tick()
        assertEquals(2, attempts) // deduped after success
        assertTrue(engine.snapshot().isPlaying)
    }

    @Test
    fun async_history_failure_keeps_playback_state_and_retries_later() {
        val fake = FakePlaybackBackend(5_000L)
        val completions = ArrayList<(Boolean) -> Unit>()
        val engine = PlaybackEngine(
            backend = fake,
            mode = PlayMode.REPEAT_ALL,
            seed = 42L,
            clockMs = { now },
            wallClockMs = { now },
            recordHistory = HistoryRecorder { _, _, onResult -> completions.add(onResult) },
        )
        engine.playQueue(items(1, 5_000L), 0)
        engine.tick()
        assertEquals(1, completions.size)
        completions[0](false)
        assertTrue(engine.snapshot().isPlaying)
        assertEquals(1, engine.snapshot().queueLen)

        now += 500L
        engine.tick()
        assertEquals(1, completions.size)

        now += 500L
        engine.tick()
        assertEquals(2, completions.size)
        completions[1](true)
        now += 100L
        engine.tick()
        assertEquals(2, completions.size)
        assertTrue(engine.snapshot().isPlaying)
    }

    @Test
    fun apply_persisted_preferences_updates_settings_without_replacing_live_session() {
        val fake = FakePlaybackBackend(10_000L)
        val engine = engine(fake, PlayMode.SEQUENTIAL)
        engine.playQueue(items(2, 10_000L), 0)
        fake.advance(1_500L)
        engine.tick()

        engine.applyPersistedPreferences(
            Settings(
                volume = 0.25,
                muted = true,
                playMode = PlayMode.REPEAT_ONE,
                playbackSpeed = 1.5,
            ),
            historyTop = "track-0",
        )

        val snapshot = engine.snapshot()
        assertEquals(listOf("track-0", "track-1"), snapshot.queue.map { it.id })
        assertEquals(0, snapshot.queueIndex)
        assertEquals("track-0", snapshot.current?.id)
        assertEquals(1_500L, snapshot.positionMs)
        assertTrue(snapshot.isPlaying)
        assertEquals(PlayMode.REPEAT_ONE, snapshot.mode)
        assertEquals(1.5, snapshot.speed, 0.0)
        assertEquals(1.5, fake.speed, 0.0)
        assertEquals(0.25f, snapshot.volume, 0.0001f)
        assertTrue(snapshot.muted)
        assertEquals(0f, fake.volume, 0.0001f)
    }

    @Test
    fun apply_persisted_preferences_does_not_overwrite_settings_changed_during_startup() {
        val fake = FakePlaybackBackend(10_000L)
        val engine = engine(fake, PlayMode.SEQUENTIAL)

        // User interacts while the asynchronous startup load is in flight.
        engine.setMode(PlayMode.REPEAT_ONE)
        engine.setSpeed(1.25)
        engine.setVolume(0.4f)
        // muted was not changed by the user and is still applied.

        engine.applyPersistedPreferences(
            Settings(
                volume = 0.25,
                muted = true,
                playMode = PlayMode.SHUFFLE,
                playbackSpeed = 1.5,
            ),
            historyTop = null,
        )

        val snapshot = engine.snapshot()
        assertEquals(PlayMode.REPEAT_ONE, snapshot.mode)
        assertEquals(1.25, snapshot.speed, 0.0)
        assertEquals(1.25, fake.speed, 0.0)
        assertEquals(0.4f, snapshot.volume, 0.0001f)
        assertTrue(snapshot.muted)
        // Persisted mute applied on top of the user volume -> output silent.
        assertEquals(0f, fake.volume, 0.0001f)
    }

    @Test
    fun apply_persisted_preferences_applies_history_top_only_before_history_is_touched() {
        val fake = FakePlaybackBackend(10_000L)
        var attempts = 0
        val completions = ArrayList<(Boolean) -> Unit>()
        val engine = PlaybackEngine(
            backend = fake,
            mode = PlayMode.SEQUENTIAL,
            seed = 42L,
            clockMs = { now },
            wallClockMs = { now },
            recordHistory = HistoryRecorder { _, _, onResult ->
                attempts += 1
                completions.add(onResult)
            },
        )

        // Before any history attempt: persisted history top dedupes playback.
        engine.applyPersistedPreferences(Settings(), historyTop = "track-0")
        engine.playQueue(items(1, 10_000L), 0)
        engine.tick()
        assertEquals(0, attempts)

        // After a history attempt (even one that failed), a late startup
        // history top must not suppress the retry for the current track.
        val second = PlaybackEngine(
            backend = FakePlaybackBackend(10_000L),
            mode = PlayMode.SEQUENTIAL,
            seed = 42L,
            clockMs = { now },
            wallClockMs = { now },
            recordHistory = HistoryRecorder { _, _, onResult ->
                attempts += 1
                completions.add(onResult)
            },
        )
        second.playQueue(items(1, 10_000L), 0)
        second.tick()
        assertEquals(1, attempts)
        completions[0](false)
        second.applyPersistedPreferences(Settings(), historyTop = "track-0")
        now += 1_000L
        second.tick()
        assertEquals(2, attempts)
    }

    @Test
    fun failed_session_write_while_paused_exposes_retry_and_succeeds_after_delay() {
        val fake = FakePlaybackBackend(30_000L)
        val writer = ManualSessionWriter()
        val engine = PlaybackEngine(
            backend = fake,
            mode = PlayMode.SEQUENTIAL,
            seed = 42L,
            clockMs = { now },
            wallClockMs = { now },
            sessionWriter = writer,
        )
        engine.playQueue(items(1, 30_000L), 0)
        engine.tick()
        assertEquals(1, writer.requests.size)
        writer.requests[0].second(true)

        engine.pause()
        engine.tick()
        assertEquals(2, writer.requests.size)
        assertFalse(engine.hasPendingSessionRetry())
        assertNull(engine.sessionRetryDelayMs())

        writer.requests[1].second(false)
        assertTrue(engine.hasPendingSessionRetry())
        assertEquals(1_000L, engine.sessionRetryDelayMs())

        // Throttled within the retry delay.
        now += 100L
        engine.tick()
        assertEquals(2, writer.requests.size)
        assertEquals(900L, engine.sessionRetryDelayMs())

        // Due after the 1s delay: paused tick retries the write.
        now += 900L
        engine.tick()
        assertEquals(3, writer.requests.size)
        // The retry write is now in flight. No retry delay is exposed while the
        // write is pending, so a paused retry loop must exit and wait for the
        // result callback instead of re-ticking at a stale elapsed deadline.
        assertFalse(engine.hasPendingSessionRetry())
        assertNull(engine.sessionRetryDelayMs())
        writer.requests[2].second(true)
        assertFalse(engine.hasPendingSessionRetry())
        assertNull(engine.sessionRetryDelayMs())
    }

    @Test
    fun failed_retry_write_while_paused_arms_new_backoff_from_result_callback() {
        val fake = FakePlaybackBackend(30_000L)
        val writer = ManualSessionWriter()
        val engine = PlaybackEngine(
            backend = fake,
            mode = PlayMode.SEQUENTIAL,
            seed = 42L,
            clockMs = { now },
            wallClockMs = { now },
            sessionWriter = writer,
        )
        engine.playQueue(items(1, 30_000L), 0)
        engine.tick()
        writer.requests[0].second(true)
        engine.pause()
        engine.tick()
        assertEquals(2, writer.requests.size)
        writer.requests[1].second(false)

        // Retry attempt starts after the 1 s backoff.
        now += 1_000L
        engine.tick()
        assertEquals(3, writer.requests.size)
        assertNull(engine.sessionRetryDelayMs())
        assertFalse(engine.hasPendingSessionRetry())

        // The in-flight retry fails: a fresh 1 s backoff is armed by the
        // callback (the controller re-arms its paused retry job from there).
        writer.requests[2].second(false)
        assertTrue(engine.hasPendingSessionRetry())
        assertEquals(1_000L, engine.sessionRetryDelayMs())

        // Throttled until the new deadline.
        now += 400L
        engine.tick()
        assertEquals(3, writer.requests.size)
        assertEquals(600L, engine.sessionRetryDelayMs())

        // Next attempt succeeds and clears the pending retry.
        now += 600L
        engine.tick()
        assertEquals(4, writer.requests.size)
        assertNull(engine.sessionRetryDelayMs())
        writer.requests[3].second(true)
        assertFalse(engine.hasPendingSessionRetry())
        assertNull(engine.sessionRetryDelayMs())
    }

    private class ManualSessionWriter : SessionWriter {
        val requests = ArrayList<Pair<SessionState, (Boolean) -> Unit>>()

        override fun write(session: SessionState, onResult: (Boolean) -> Unit) {
            requests.add(session to onResult)
        }
    }

    @Test
    fun audio_focus_policy_handles_transient_duck_and_noisy() {
        val policy = AudioFocusPolicy()
        assertTrue(policy.onFocusChange(AudioFocusPolicy.Event.LOSS_TRANSIENT, playing = true).pause)
        assertTrue(policy.onFocusChange(AudioFocusPolicy.Event.GAIN, playing = false).resume)
        assertFalse(policy.onFocusChange(AudioFocusPolicy.Event.GAIN, playing = false).resume)

        assertTrue(policy.onFocusChange(AudioFocusPolicy.Event.CAN_DUCK, playing = true).duck)
        assertTrue(policy.onFocusChange(AudioFocusPolicy.Event.GAIN, playing = true).restoreVolume)

        val loss = policy.onFocusChange(AudioFocusPolicy.Event.LOSS, playing = true)
        assertTrue(loss.pause)
        assertTrue(loss.abandonFocus)
        assertEquals(PlaybackInterruption.FOCUS_LOSS, loss.interruption)

        val noisy = policy.onFocusChange(AudioFocusPolicy.Event.BECOMING_NOISY, playing = true)
        assertTrue(noisy.pause)
        assertEquals(PlaybackInterruption.HEADPHONE_DISCONNECTED, noisy.interruption)
    }

    @Test
    fun interruption_pauses_and_sets_notice() {
        val fake = FakePlaybackBackend(10_000L)
        val engine = engine(fake)
        engine.playQueue(items(1, 10_000L), 0)
        fake.advance(2_000L)
        engine.onInterruption(PlaybackInterruption.HEADPHONE_DISCONNECTED)
        val snapshot = engine.snapshot()
        assertFalse(snapshot.isPlaying)
        assertEquals(2_000L, snapshot.positionMs)
        assertEquals(PlaybackInterruption.HEADPHONE_DISCONNECTED, snapshot.interruption)
        engine.clearInterruption()
        assertNull(engine.snapshot().interruption)
    }

    @Test
    fun ducking_lowers_output_to_twenty_percent_without_touching_volume_state() {
        val fake = FakePlaybackBackend(10_000L)
        val engine = PlaybackEngine(fake, PlayMode.SEQUENTIAL, 42L, clockMs = { now })
        engine.setVolume(0.5f)
        engine.playQueue(items(1, 10_000L), 0)
        assertEquals(0.5f, fake.volume, 0.0001f)

        engine.setDucked(true)
        assertEquals(0.1f, fake.volume, 0.0001f)
        assertEquals(0.5f, engine.snapshot().volume, 0.0001f)

        engine.setDucked(false)
        assertEquals(0.5f, fake.volume, 0.0001f)

        engine.setMuted(true)
        engine.setDucked(true)
        assertEquals(0f, fake.volume, 0.0001f)
        engine.setMuted(false)
        assertEquals(0.1f, fake.volume, 0.0001f)
    }

    @Test
    fun sleep_events_are_emitted_for_countdown_expiry_and_after_current_stop() {
        val fake = FakePlaybackBackend(1_000L)
        val events = ArrayList<PlaybackEvent>()
        val engine = PlaybackEngine(
            backend = fake,
            mode = PlayMode.SEQUENTIAL,
            seed = 42L,
            clockMs = { now },
            onEvent = { events.add(it) },
        )
        engine.playQueue(items(2, 1_000L), 0)
        engine.setSleepCountdown(5_000L)
        now += 5_000L
        engine.tick()
        assertFalse(engine.snapshot().isPlaying)
        assertEquals(listOf(PlaybackEvent.SLEEP_COUNTDOWN_EXPIRED), events)

        fake.advance(500L)
        engine.play()
        engine.setSleepAfterCurrent(true)
        fake.advance(1_000L)
        fake.complete()
        engine.tick()
        assertFalse(engine.snapshot().isPlaying)
        assertEquals(0, engine.snapshot().queueIndex)
        assertEquals(PlaybackEvent.SLEEP_AFTER_CURRENT_STOPPED, events.last())
    }
}
