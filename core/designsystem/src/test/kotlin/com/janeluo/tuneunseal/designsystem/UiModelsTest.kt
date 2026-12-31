package com.janeluo.tuneunseal.designsystem

import com.janeluo.tuneunseal.designsystem.model.SearchFilter
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel
import com.janeluo.tuneunseal.designsystem.model.buildAlbumUiModels
import com.janeluo.tuneunseal.designsystem.model.buildArtistUiModels
import com.janeluo.tuneunseal.designsystem.model.buildPlaylistUiModels
import com.janeluo.tuneunseal.designsystem.model.searchLibrary
import com.janeluo.tuneunseal.designsystem.model.subtitle
import com.janeluo.tuneunseal.model.Playlist
import com.janeluo.tuneunseal.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiModelsTest {

    private fun track(
        id: String,
        title: String,
        artist: String = "",
        album: String = "",
        durationMs: Long = 1000L,
    ) = TrackUiModel(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        format = "mp3",
    )

    @Test
    fun trackUiModel_from_domainTrack_and_displayFallbacks() {
        val domain = Track(
            id = "t1",
            path = "content://tree/t1.mp3",
            title = "夜曲",
            artist = "",
            album = " ",
            durationMs = 205_000L,
            format = "mp3",
            coverPath = "cover.jpg",
            lyrics = "歌词",
            addedAtMs = 5L,
        )
        val ui = TrackUiModel.from(domain, isFavorite = true)
        assertEquals("t1", ui.id)
        assertEquals("夜曲", ui.title)
        assertEquals("未知歌手", ui.displayArtist)
        assertEquals("未知专辑", ui.displayAlbum)
        assertEquals("未知歌手 · 未知专辑", ui.subtitle())
        assertEquals("cover.jpg", ui.coverPath)
        assertEquals("歌词", ui.lyrics)
        assertTrue(ui.isFavorite)
        assertTrue(ui.isEditable)
    }

    @Test
    fun albums_group_by_name_sorted_and_skip_blank() {
        val tracks = listOf(
            track("1", "A", artist = "Zed", album = "Beta", durationMs = 1000L),
            track("2", "B", artist = "Amy", album = "Alpha", durationMs = 2000L),
            track("3", "C", artist = "Zed", album = "Beta", durationMs = 3000L),
            track("4", "D", artist = "NoAlbum", album = ""),
        )
        val albums = buildAlbumUiModels(tracks)
        assertEquals(listOf("Alpha", "Beta"), albums.map { it.name })
        val beta = albums.first { it.name == "Beta" }
        assertEquals(2, beta.trackCount)
        assertEquals(4000L, beta.totalDurationMs)
        assertEquals("Zed", beta.artist)
        assertEquals(listOf("1", "3"), beta.tracks.map { it.id })
    }

    @Test
    fun artists_group_by_name_sorted_and_count_albums() {
        val tracks = listOf(
            track("1", "A", artist = "Zed", album = "Beta"),
            track("2", "B", artist = "Amy", album = "Alpha"),
            track("3", "C", artist = "Zed", album = "Gamma"),
            track("4", "D", artist = "Zed", album = "Beta"),
            track("5", "E", artist = "  ", album = "Hidden"),
        )
        val artists = buildArtistUiModels(tracks)
        assertEquals(listOf("Amy", "Zed"), artists.map { it.name })
        val zed = artists.first { it.name == "Zed" }
        assertEquals(3, zed.trackCount)
        assertEquals(2, zed.albumCount)
        assertEquals(listOf("Beta", "Gamma"), zed.albums.map { it.name })
        assertEquals("Z", zed.initial)
    }

    @Test
    fun playlists_derive_total_duration_from_tracks() {
        val tracks = listOf(track("1", "A", durationMs = 1000L), track("2", "B", durationMs = 2000L))
        val playlists = listOf(
            Playlist(id = "p1", name = "Mix", trackIds = listOf("2", "missing", "1"), createdAtMs = 9L),
            Playlist(id = "p2", name = "Empty"),
        )
        val ui = buildPlaylistUiModels(playlists, tracks)
        assertEquals(listOf("p1", "p2"), ui.map { it.id })
        assertEquals(3, ui[0].trackCount)
        assertEquals(3000L, ui[0].totalDurationMs)
        assertEquals(0, ui[1].trackCount)
        assertEquals(0L, ui[1].totalDurationMs)
    }

    @Test
    fun search_matches_caseInsensitive_and_blank_query_is_empty() {
        val tracks = listOf(
            track("1", "Hello World", artist = "Ada", album = "First"),
            track("2", "Bye", artist = "Bob", album = "Second"),
        )
        val albums = buildAlbumUiModels(tracks)
        val artists = buildArtistUiModels(tracks)

        assertTrue(searchLibrary(tracks, albums, artists, "   ").isEmpty)
        assertTrue(searchLibrary(tracks, albums, artists, "zzz").isEmpty)

        val byTitle = searchLibrary(tracks, albums, artists, "  HELLO ")
        assertEquals(listOf("1"), byTitle.tracks.map { it.id })
        assertTrue(byTitle.albums.isEmpty())
        assertTrue(byTitle.artists.isEmpty())

        val byArtistAndAlbum = searchLibrary(tracks, albums, artists, "  ada ")
        assertEquals(listOf("1"), byArtistAndAlbum.tracks.map { it.id })
        assertEquals(listOf("First"), byArtistAndAlbum.albums.map { it.name })
        assertEquals(listOf("Ada"), byArtistAndAlbum.artists.map { it.name })

        val byArtist = searchLibrary(tracks, albums, artists, "bob")
        assertEquals(listOf("2"), byArtist.tracks.map { it.id })
        assertEquals(listOf("Second"), byArtist.albums.map { it.name })
        assertEquals(listOf("Bob"), byArtist.artists.map { it.name })

        val byAlbum = searchLibrary(tracks, albums, artists, "first")
        assertEquals(listOf("1"), byAlbum.tracks.map { it.id })
        assertEquals(listOf("First"), byAlbum.albums.map { it.name })

        val none = searchLibrary(tracks, albums, artists, "nothing")
        assertTrue(none.isEmpty)
        assertFalse(none.isEmpty.not())
    }

    @Test
    fun searchFilter_has_all_categories() {
        assertEquals(
            listOf(SearchFilter.ALL, SearchFilter.TRACKS, SearchFilter.ALBUMS, SearchFilter.ARTISTS),
            SearchFilter.entries.toList(),
        )
    }
}
