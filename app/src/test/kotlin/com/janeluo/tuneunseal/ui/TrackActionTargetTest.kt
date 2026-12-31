package com.janeluo.tuneunseal.ui

import com.janeluo.tuneunseal.designsystem.model.TrackUiModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackActionTargetTest {

    private fun track(id: String) = TrackUiModel(id = id, title = id)

    @Test
    fun non_playlist_entry_clears_playlist_context() {
        val fromPlaylist = playlistTrackActionTarget("pl-1", track("t1"))
        assertEquals("pl-1", fromPlaylist.playlistId)

        // Replacing the target from a non-playlist screen drops the old context.
        val fromLibrary = trackActionTarget(track("t1"))
        assertNull(fromLibrary.playlistId)
        assertEquals("t1", fromLibrary.trackId)
    }

    @Test
    fun playlist_entry_keeps_its_own_playlist_context() {
        val target = playlistTrackActionTarget("pl-2", track("t1"))
        assertEquals("pl-2", target.playlistId)
        assertEquals("t1", target.trackId)
    }

    @Test
    fun saved_target_round_trips_track_and_context_together() {
        val withContext = playlistTrackActionTarget("pl-9", track("t9"))
        assertEquals(withContext, trackActionTargetFromSaved(withContext.toSaved()))

        val withoutContext = trackActionTarget(track("t9"))
        assertEquals(withoutContext, trackActionTargetFromSaved(withoutContext.toSaved()))

        assertNull(trackActionTargetFromSaved((null as TrackActionTarget?).toSaved()))
        // A saved string list without a track id cannot invent a playlist context.
        assertNull(trackActionTargetFromSaved(listOf("", "pl-9")))
    }

    @Test
    fun player_more_target_keeps_play_actions_hidden_after_save_restore() {
        val hidden = trackActionTarget(track("t1"), showPlayActions = false)
        val restored = trackActionTargetFromSaved(hidden.toSaved())
        assertEquals(hidden, restored)
        assertFalse(restored!!.showPlayActions)

        val shown = trackActionTarget(track("t1"))
        assertEquals(shown, trackActionTargetFromSaved(shown.toSaved()))
        assertTrue(trackActionTargetFromSaved(shown.toSaved())!!.showPlayActions)
    }

    @Test
    fun legacy_two_slot_saved_target_defaults_to_showing_play_actions() {
        val restored = trackActionTargetFromSaved(listOf("t1", "pl-1"))
        assertEquals("t1", restored?.trackId)
        assertEquals("pl-1", restored?.playlistId)
        assertTrue(restored!!.showPlayActions)
    }
}
