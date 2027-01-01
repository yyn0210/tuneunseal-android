package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.QueueItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Direct port of desktop `crates/tuneunseal-core/src/queue.rs` unit tests.
 * The desktop test name is noted on each case; the mapping table lives in
 * `docs/parity-differences.md`.
 */
class PlayQueueTest {

    private fun queueItem(i: Int) = QueueItem(
        id = "t$i",
        title = "Track $i",
        artist = "Artist",
        album = "Album",
        path = "C:/music/$i.mp3",
        durationMs = 1000L,
    )

    private fun queue(mode: PlayMode) = PlayQueue(mode, 42L).apply {
        replace(listOf(queueItem(0), queueItem(1), queueItem(2)), 0)
    }

    @Test
    fun sequential_stops_at_end() {
        val q = queue(PlayMode.SEQUENTIAL)
        assertEquals(1, q.nextForEnd())
        assertEquals(2, q.nextForEnd())
        assertNull(q.nextForEnd())
        assertEquals(2, q.currentIndex)
        assertEquals("t2", q.current?.id)
    }

    @Test
    fun repeat_all_wraps() {
        val q = queue(PlayMode.REPEAT_ALL)
        assertEquals(1, q.nextForEnd())
        assertEquals(2, q.nextForEnd())
        assertEquals(0, q.nextForEnd())
    }

    @Test
    fun repeat_one_replays_current() {
        val q = queue(PlayMode.REPEAT_ONE)
        q.jump(1)
        assertEquals(1, q.nextForEnd())
        assertEquals(2, q.nextManual())
    }

    @Test
    fun shuffle_never_repeats_current_immediately() {
        val q = queue(PlayMode.SHUFFLE)
        var prev = 0
        repeat(100) {
            val next = q.nextForEnd()!!
            assertNotEquals(prev, next)
            prev = next
        }
        assertEquals(3, q.items.size)
    }

    @Test
    fun shuffle_previous_uses_history() {
        val q = queue(PlayMode.SHUFFLE)
        val first = q.currentIndex!!
        val second = q.nextManual()!!
        assertNotEquals(first, second)
        assertEquals(first, q.previousManual())
    }

    @Test
    fun previous_wraps_for_repeat_all() {
        val q = queue(PlayMode.REPEAT_ALL)
        assertEquals(2, q.previousManual())
        assertEquals(1, q.previousManual())
    }

    @Test
    fun jump_and_replace_validation() {
        val q = queue(PlayMode.SEQUENTIAL)
        assertNull(q.jump(9))
        assertEquals(2, q.jump(2))
        q.replace(listOf(queueItem(7)), 5)
        assertNull(q.currentIndex)
        q.replace(emptyList(), 0)
        assertTrue(q.isEmpty)
        assertNull(q.nextForEnd())
    }

    @Test
    fun insert_next_after_current_and_on_empty_queue() {
        val q = queue(PlayMode.SEQUENTIAL)
        q.jump(1)
        val inserted = q.insertNext(queueItem(9))
        assertEquals(2, inserted)
        assertEquals(4, q.items.size)
        assertEquals("t1", q.current?.id)
        assertEquals(listOf("t0", "t1", "t9", "t2"), q.items.map { it.id })

        val empty = PlayQueue(PlayMode.REPEAT_ALL, 1L)
        val index = empty.insertNext(queueItem(5))
        assertEquals(0, index)
        assertEquals(0, empty.currentIndex)
        assertEquals(1, empty.items.size)
    }

    @Test
    fun remove_at_adjusts_current_index() {
        val q = queue(PlayMode.SEQUENTIAL)
        q.jump(1)
        assertTrue(q.removeAt(0) != null)
        assertEquals(0, q.currentIndex)
        assertEquals("t1", q.current?.id)
        assertTrue(q.removeAt(0) != null)
        assertEquals(0, q.currentIndex)
        assertEquals("t2", q.current?.id)
        assertTrue(q.removeAt(0) != null)
        assertNull(q.currentIndex)
        assertTrue(q.isEmpty)
        assertNull(q.removeAt(0))
    }

    @Test
    fun remove_middle_preserves_current_and_clear_resets() {
        val q = queue(PlayMode.SHUFFLE)
        q.jump(0)
        q.nextManual()
        q.jump(0)
        assertTrue(q.removeAt(2) != null)
        assertEquals(0, q.currentIndex)
        assertEquals(2, q.items.size)
        q.clear()
        assertTrue(q.isEmpty)
        assertNull(q.currentIndex)
    }

    // ---------------------------------------------------------------------
    // Android additions covering desktop semantics not asserted above
    // ---------------------------------------------------------------------

    @Test
    fun structural_edits_and_mode_change_clear_shuffle_history() {
        val q = queue(PlayMode.SHUFFLE)
        q.nextManual()
        q.nextManual()
        assertEquals(2, q.copyState().shuffleHistorySize)
        q.insertAt(0, queueItem(9))
        assertEquals(0, q.copyState().shuffleHistorySize)
        submittedCheck(q)

        q.nextManual()
        q.nextManual()
        assertTrue(q.copyState().shuffleHistorySize > 0)
        q.setMode(PlayMode.SHUFFLE)
        assertTrue(q.copyState().shuffleHistorySize > 0)
        q.setMode(PlayMode.REPEAT_ALL)
        assertEquals(0, q.copyState().shuffleHistorySize)

        q.setMode(PlayMode.SHUFFLE)
        q.nextManual()
        q.nextManual()
        q.removeAt(q.len - 1)
        assertEquals(0, q.copyState().shuffleHistorySize)

        q.nextManual()
        q.nextManual()
        q.jump(0)
        assertEquals(0, q.copyState().shuffleHistorySize)

        q.nextManual()
        q.replace(listOf(queueItem(0), queueItem(1)), 0)
        assertEquals(0, q.copyState().shuffleHistorySize)
    }

    private fun submittedCheck(q: PlayQueue) {
        // sanity: queue still has a valid current after inserting before it
        assertTrue(q.currentIndex != null)
    }

    @Test
    fun insert_at_shifts_current_and_clamps_index() {
        val q = queue(PlayMode.SEQUENTIAL)
        q.jump(1)
        assertEquals(1, q.insertAt(1, queueItem(8)))
        assertEquals(2, q.currentIndex)
        assertEquals("t1", q.current?.id)
        assertEquals(4, q.insertAt(99, queueItem(10)))
        assertEquals(2, q.currentIndex)
        assertEquals(5, q.len)
        assertEquals(0, q.insertAt(-3, queueItem(11)))
        assertEquals(3, q.currentIndex)
    }

    @Test
    fun insert_next_allows_duplicates_and_keeps_current() {
        val q = queue(PlayMode.SEQUENTIAL)
        q.jump(1)
        q.insertNext(queueItem(1))
        q.insertNext(queueItem(1))
        assertEquals("t1", q.current?.id)
        assertEquals(1, q.currentIndex)
        assertEquals(listOf("t0", "t1", "t1", "t1", "t2"), q.items.map { it.id })
        assertEquals(5, q.len)
    }

    @Test
    fun insert_next_without_current_appends_without_selecting() {
        val q = PlayQueue(PlayMode.SEQUENTIAL, 42L)
        q.replace(listOf(queueItem(0), queueItem(1)), 5)
        assertNull(q.currentIndex)
        val idx = q.insertNext(queueItem(2))
        assertEquals(2, idx)
        assertNull(q.currentIndex)
    }

    @Test
    fun remove_current_picks_previous_when_removing_last_item() {
        val q = queue(PlayMode.SEQUENTIAL)
        q.jump(2)
        q.removeAt(2)
        assertEquals(1, q.currentIndex)
        assertEquals("t1", q.current?.id)
    }

    @Test
    fun update_metadata_updates_all_matching_items() {
        val q = queue(PlayMode.SEQUENTIAL)
        q.insertNext(queueItem(1))
        assertTrue(q.updateMetadata("t1", "New", "New Artist", "New Album"))
        assertEquals(2, q.items.count { it.title == "New" && it.artist == "New Artist" && it.album == "New Album" })
        assertFalse(q.updateMetadata("nope", "x", "y", "z"))
    }

    @Test
    fun shuffle_order_is_deterministic_for_same_seed() {
        val a = queue(PlayMode.SHUFFLE)
        val b = queue(PlayMode.SHUFFLE)
        val orderA = (0 until 20).map { a.nextForEnd() }
        val orderB = (0 until 20).map { b.nextForEnd() }
        assertEquals(orderA, orderB)
    }

    @Test
    fun previous_in_shuffle_with_single_item_returns_current() {
        val q = PlayQueue(PlayMode.SHUFFLE, 42L)
        q.replace(listOf(queueItem(0)), 0)
        assertEquals(0, q.nextManual())
        assertEquals(0, q.previousManual())
    }
}
