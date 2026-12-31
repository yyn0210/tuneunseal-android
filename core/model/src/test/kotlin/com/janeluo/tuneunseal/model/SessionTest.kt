package com.janeluo.tuneunseal.model

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionTest {

    private fun item(i: Int, durationMs: Long) = QueueItem(
        id = "t$i",
        title = "T$i",
        artist = "",
        album = "",
        path = "/storage/emulated/0/Music/$i.mp3",
        durationMs = durationMs,
        sourceLabel = null,
    )

    @Test
    fun sanitize_filters_missing_tracks_and_fixes_index() {
        val session = SessionState(
            queue = listOf(item(0, 1000), item(1, 2000), item(2, 3000)),
            currentIndex = 2,
            positionMs = 9000,
        )

        // Current item survives: index adjusted and position clamped to duration.
        val kept = sanitizeSession(session) { it != "/storage/emulated/0/Music/1.mp3" }
        assertEquals(2, kept.queue.size)
        assertEquals(1, kept.currentIndex)
        assertEquals("t2", kept.queue[1].id)
        assertEquals(3000L, kept.positionMs)

        // Current item missing: clamp index into the remaining queue, reset position.
        val dropped = sanitizeSession(session) { it != "/storage/emulated/0/Music/2.mp3" }
        assertEquals(2, dropped.queue.size)
        assertEquals(1, dropped.currentIndex)
        assertEquals("t1", dropped.queue[1].id)
        assertEquals(0L, dropped.positionMs)

        // Empty surviving queue -> default session.
        val empty = sanitizeSession(
            SessionState(queue = listOf(item(0, 1000)), currentIndex = 0, positionMs = 100),
        ) { false }
        assertEquals(SessionState(), empty)
    }

    @Test
    fun sanitize_without_current_index_selects_first_and_resets_position() {
        val session = SessionState(
            queue = listOf(item(0, 1000), item(1, 2000)),
            currentIndex = null,
            positionMs = 700,
        )
        val result = sanitizeSession(session) { true }
        assertEquals(0, result.currentIndex)
        assertEquals(0L, result.positionMs)
        assertEquals(2, result.queue.size)
    }

    @Test
    fun sanitize_keeps_position_when_duration_unknown() {
        val session = SessionState(
            queue = listOf(item(0, 0)),
            currentIndex = 0,
            positionMs = 1234,
        )
        val result = sanitizeSession(session) { true }
        assertEquals(0, result.currentIndex)
        assertEquals(1234L, result.positionMs)
    }

    @Test
    fun sanitize_clamps_out_of_range_index_when_current_dropped() {
        val session = SessionState(
            queue = listOf(item(0, 1000), item(1, 2000)),
            currentIndex = 5,
            positionMs = 100,
        )
        val result = sanitizeSession(session) { true }
        assertEquals(1, result.currentIndex)
        assertEquals(0L, result.positionMs)
        assertEquals(2, result.queue.size)
    }

    @Test
    fun default_session_is_empty() {
        val s = SessionState()
        assertEquals(emptyList<QueueItem>(), s.queue)
        assertEquals(null, s.currentIndex)
        assertEquals(0L, s.positionMs)
    }
}
