package com.janeluo.tuneunseal.ui

import com.janeluo.tuneunseal.library.TagEditResult
import com.janeluo.tuneunseal.library.TrackTagEdit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TagSaveCoordinatorTest {

    @Test
    fun successful_save_updates_playback_with_final_normalized_values_then_refreshes_library() = runBlocking {
        val events = ArrayList<String>()
        var savedPlaybackArgs: List<String>? = null
        val reloaded = ArrayList<String>()
        val coordinator = TagSaveCoordinator(
            editTags = { trackId, edit ->
                events.add("edit:$trackId")
                // Simulates LibraryManager returning normalized/trimmed final tags.
                TagEditResult(
                    edit = edit.copy(
                        title = edit.title.trim(),
                        artist = edit.artist.trim(),
                        album = edit.album.trim(),
                    ),
                    path = "content://music/$trackId",
                )
            },
            refreshLibrary = { events.add("refresh") },
            updatePlaybackMetadata = { id, title, artist, album ->
                events.add("playback:$id")
                savedPlaybackArgs = listOf(id, title, artist, album)
            },
            reloadLyrics = { trackId ->
                events.add("lyrics:$trackId")
                reloaded.add(trackId)
            },
        )

        coordinator.save(
            "t1",
            TrackTagEdit(title = "  New Title  ", artist = " New Artist ", album = " New Album ", lyrics = ""),
        )

        assertEquals(listOf("t1", "New Title", "New Artist", "New Album"), savedPlaybackArgs)
        // Lyrics are force-reloaded after the library refresh for the edited
        // track so Ready/NoLyrics/Error states all pick up new embedded lyrics.
        assertEquals(listOf("t1"), reloaded)
        assertEquals(listOf("edit:t1", "playback:t1", "refresh", "lyrics:t1"), events)
    }

    @Test
    fun failed_edit_does_not_touch_playback_or_library() = runBlocking {
        val events = ArrayList<String>()
        val coordinator = TagSaveCoordinator(
            editTags = { _, _ ->
                events.add("edit")
                throw IllegalStateException("read-only")
            },
            refreshLibrary = { events.add("refresh") },
            updatePlaybackMetadata = { _, _, _, _ -> events.add("playback") },
            reloadLyrics = { events.add("lyrics:$it") },
        )

        var thrown: Throwable? = null
        try {
            coordinator.save("t1", TrackTagEdit(title = "x"))
        } catch (t: Throwable) {
            thrown = t
        }
        assertTrue(thrown is IllegalStateException)
        assertEquals(listOf("edit"), events)
    }
}
