package com.janeluo.tuneunseal.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistLogicTest {

    private fun playlist(
        id: String,
        name: String,
        trackIds: List<String> = emptyList(),
        createdAtMs: Long = 0L,
    ) = Playlist(id = id, name = name, trackIds = trackIds, createdAtMs = createdAtMs)

    private fun track(id: String, title: String, artist: String, album: String) = Track(
        id = id,
        path = "/storage/emulated/0/Music/$id.mp3",
        title = title,
        artist = artist,
        album = album,
        durationMs = 1000L,
        format = "mp3",
        coverPath = null,
        lyrics = null,
        addedAtMs = 0L,
    )

    @Test
    fun playlist_lifecycle_and_validation() {
        val playlists = mutableListOf<Playlist>()
        val p = PlaylistLogic.createPlaylistAt(playlists, "  我的最爱  ", 1L)
        assertEquals("我的最爱", p.name)
        assertEquals("pl-1", p.id)
        assertEquals(emptyList<String>(), p.trackIds)
        assertEquals(1L, p.createdAtMs)

        val empty = expectThrows<CoreError.InvalidInput> {
            PlaylistLogic.createPlaylistAt(playlists, "   ", 2L)
        }
        assertEquals("歌单名称不能为空", empty.message)
        val duplicate = expectThrows<CoreError.InvalidInput> {
            PlaylistLogic.createPlaylistAt(playlists, "我的最爱", 2L)
        }
        assertEquals("已存在同名歌单", duplicate.message)
        val tooLong = expectThrows<CoreError.InvalidInput> {
            PlaylistLogic.createPlaylistAt(playlists, "a".repeat(61), 2L)
        }
        assertEquals("歌单名称不能超过 60 个字符", tooLong.message)

        val p2 = PlaylistLogic.createPlaylistAt(playlists, "Road Trip", 3L)
        assertEquals("pl-2", p2.id)

        assertTrue(PlaylistLogic.addTrackToPlaylist(playlists, p.id, "t1"))
        assertFalse(PlaylistLogic.addTrackToPlaylist(playlists, p.id, "t1"))
        assertTrue(PlaylistLogic.addTrackToPlaylist(playlists, p.id, "t2"))
        assertEquals(listOf("t1", "t2"), playlists[0].trackIds)
        assertTrue(PlaylistLogic.removeTrackFromPlaylist(playlists, p.id, "t1"))
        assertFalse(PlaylistLogic.removeTrackFromPlaylist(playlists, p.id, "t1"))
        assertEquals(listOf("t2"), playlists[0].trackIds)

        val missingAdd = expectThrows<CoreError.NotFound> {
            PlaylistLogic.addTrackToPlaylist(playlists, "pl-999", "t1")
        }
        assertEquals("歌单不存在：pl-999", missingAdd.message)
        val missingRemove = expectThrows<CoreError.NotFound> {
            PlaylistLogic.removeTrackFromPlaylist(playlists, "pl-999", "t1")
        }
        assertEquals("歌单不存在：pl-999", missingRemove.message)

        assertTrue(PlaylistLogic.deletePlaylist(playlists, p.id))
        assertFalse(PlaylistLogic.deletePlaylist(playlists, p.id))
        assertEquals(1, playlists.size)
        assertEquals("Road Trip", playlists[0].name)
    }

    @Test
    fun create_trims_and_counts_code_points_not_utf16_units() {
        val playlists = mutableListOf<Playlist>()
        // 60 Chinese characters accepted; 61 rejected.
        val sixty = "长".repeat(60)
        val created = PlaylistLogic.createPlaylistAt(playlists, "  $sixty  ", 10L)
        assertEquals(sixty, created.name)
        expectThrows<CoreError.InvalidInput> {
            PlaylistLogic.createPlaylistAt(playlists, "长".repeat(61), 11L)
        }
        // Emoji are surrogate pairs in UTF-16 but single Unicode scalar values.
        val emoji = "\uD83C\uDFB5".repeat(60)
        val emojiPlaylist = PlaylistLogic.createPlaylistAt(playlists, emoji, 12L)
        assertEquals(emoji, emojiPlaylist.name)
        expectThrows<CoreError.InvalidInput> {
            PlaylistLogic.createPlaylistAt(playlists, emoji + "\uD83C\uDFB5", 13L)
        }
    }

    @Test
    fun create_rejects_duplicate_names_case_insensitively() {
        val playlists = mutableListOf<Playlist>()
        PlaylistLogic.createPlaylistAt(playlists, "Road Trip", 1L)
        val ex = expectThrows<CoreError.InvalidInput> {
            PlaylistLogic.createPlaylistAt(playlists, "  road trip  ", 2L)
        }
        assertEquals("已存在同名歌单", ex.message)

        // Comparing against an existing name also trims the existing value.
        playlists.add(playlist("pl-9", "  Padded  "))
        expectThrows<CoreError.InvalidInput> {
            PlaylistLogic.createPlaylistAt(playlists, "padded", 3L)
        }
    }

    @Test
    fun id_allocation_uses_max_numeric_suffix_plus_one() {
        assertEquals("pl-1", PlaylistLogic.nextPlaylistId(emptyList()))
        val playlists = listOf(
            playlist("pl-2", "a"),
            playlist("pl-7", "b"),
            playlist("custom", "c"),
            playlist("pl-x", "d"),
            playlist("pl-3", "e"),
        )
        assertEquals("pl-8", PlaylistLogic.nextPlaylistId(playlists))
    }

    @Test
    fun rename_validates_and_preserves_order_and_tracks() {
        val playlists = mutableListOf<Playlist>()
        val a = PlaylistLogic.createPlaylistAt(playlists, "歌单一", 1L)
        val b = PlaylistLogic.createPlaylistAt(playlists, "歌单二", 2L)
        PlaylistLogic.addTrackToPlaylist(playlists, a.id, "t1")
        PlaylistLogic.addTrackToPlaylist(playlists, a.id, "t2")
        assertEquals("歌单名称不能为空", expectThrows<CoreError.InvalidInput> {
            PlaylistLogic.renamePlaylist(playlists, a.id, "   ")
        }.message)
        assertEquals("歌单名称不能超过 60 个字符", expectThrows<CoreError.InvalidInput> {
            PlaylistLogic.renamePlaylist(playlists, a.id, "a".repeat(61))
        }.message)
        assertEquals("已存在同名歌单", expectThrows<CoreError.InvalidInput> {
            PlaylistLogic.renamePlaylist(playlists, a.id, "歌单二")
        }.message)
        assertEquals("歌单不存在：pl-99", expectThrows<CoreError.NotFound> {
            PlaylistLogic.renamePlaylist(playlists, "pl-99", "新名字")
        }.message)

        val renamed = PlaylistLogic.renamePlaylist(playlists, a.id, "  新歌单  ")
        assertEquals("新歌单", renamed.name)
        assertEquals(a.id, renamed.id)
        assertEquals(1L, renamed.createdAtMs)
        assertEquals(listOf("t1", "t2"), renamed.trackIds)
        assertEquals(listOf("t1", "t2"), playlists[0].trackIds)
        assertEquals("歌单二", playlists[1].name)
        assertEquals(listOf("pl-1", "pl-2"), playlists.map { it.id })
        assertEquals(b, playlists[1])
    }

    @Test
    fun rename_allows_changing_only_case_of_own_name() {
        val playlists = mutableListOf<Playlist>()
        val a = PlaylistLogic.createPlaylistAt(playlists, "Road Trip", 1L)
        PlaylistLogic.addTrackToPlaylist(playlists, a.id, "t1")
        val renamed = PlaylistLogic.renamePlaylist(playlists, a.id, "  road trip ")
        assertEquals("road trip", renamed.name)
        assertEquals(a.id, renamed.id)
        assertEquals(1L, renamed.createdAtMs)
        assertEquals(listOf("t1"), renamed.trackIds)
        assertEquals(1, playlists.size)
    }

    @Test
    fun remove_track_removes_all_legacy_duplicates() {
        val playlists = mutableListOf(
            playlist("pl-1", "Legacy", trackIds = listOf("t1", "t2", "t1", "t3", "t1")),
        )
        assertTrue(PlaylistLogic.removeTrackFromPlaylist(playlists, "pl-1", "t1"))
        assertEquals(listOf("t2", "t3"), playlists[0].trackIds)
        assertFalse(PlaylistLogic.removeTrackFromPlaylist(playlists, "pl-1", "t1"))
        // Adding a removed track again appends at the end.
        assertTrue(PlaylistLogic.addTrackToPlaylist(playlists, "pl-1", "t1"))
        assertEquals(listOf("t2", "t3", "t1"), playlists[0].trackIds)
    }

    @Test
    fun favorites_toggle() {
        val favorites = mutableListOf<String>()
        assertTrue(PlaylistLogic.toggleFavorite(favorites, "a"))
        assertEquals(listOf("a"), favorites)
        assertFalse(PlaylistLogic.toggleFavorite(favorites, "a"))
        assertTrue(favorites.isEmpty())
    }

    @Test
    fun history_dedupe_order_and_cap() {
        val history = mutableListOf<String>()
        for (i in 0 until 150) {
            PlaylistLogic.recordHistory(history, "t$i")
        }
        assertEquals(100, history.size)
        assertEquals("t149", history[0])
        assertEquals("t50", history[99])
        PlaylistLogic.recordHistory(history, "t100")
        assertEquals(100, history.size)
        assertEquals("t100", history[0])
        assertEquals(1, history.count { it == "t100" })
        assertEquals(100, MAX_HISTORY_ITEMS)
    }

    @Test
    fun search_is_case_insensitive_and_takes_all_fields() {
        val tracks = listOf(
            track("1", "Hello World", "Adele", "25"),
            track("2", "合成曲目二", "示例歌手", "示例专辑二"),
            track("3", "Moonlight", "Artist", "GREATEST"),
            track("4", "Good Night", "Singer", "Album"),
        )
        assertEquals(1, PlaylistLogic.searchTracks(tracks, "hello").size)
        assertEquals(1, PlaylistLogic.searchTracks(tracks, "示例歌手").size)
        assertEquals(1, PlaylistLogic.searchTracks(tracks, "greatest").size)
        assertEquals(1, PlaylistLogic.searchTracks(tracks, "night").size)
        assertEquals(1, PlaylistLogic.searchTracks(tracks, "Moon").size)
        // Queries are trimmed before matching.
        assertEquals(1, PlaylistLogic.searchTracks(tracks, "  hello  ").size)
        assertTrue(PlaylistLogic.searchTracks(tracks, "  ").isEmpty())
        assertTrue(PlaylistLogic.searchTracks(tracks, "").isEmpty())
        assertTrue(PlaylistLogic.searchTracks(tracks, "missing").isEmpty())
        // Results preserve library order; "l" matches title, album and artist fields.
        assertEquals(listOf("1", "3", "4"), PlaylistLogic.searchTracks(tracks, "l").map { it.id })
    }

    @Test
    fun unique_playlist_name_appends_serial_and_caps_length() {
        val playlists = mutableListOf<Playlist>()
        PlaylistLogic.createPlaylistAt(playlists, "导入的歌单", 1L)
        PlaylistLogic.createPlaylistAt(playlists, "导入的歌单 (2)", 2L)
        assertEquals("导入的歌单 (3)", PlaylistLogic.uniquePlaylistName(playlists, "导入的歌单"))
        val long = "长".repeat(60)
        PlaylistLogic.createPlaylistAt(playlists, long, 3L)
        val next = PlaylistLogic.uniquePlaylistName(playlists, long)
        assertTrue(PlaylistLogic.charCount(next) <= MAX_PLAYLIST_NAME_CHARS)
        assertTrue(next.endsWith(" (2)"))
        assertEquals(60, PlaylistLogic.charCount(next))
        assertEquals("长".repeat(56) + " (2)", next)

        // Blank base falls back to the imported-playlist default name.
        assertEquals("导入的歌单", PlaylistLogic.uniquePlaylistName(emptyList(), "   "))
        // Case-insensitive taken check.
        val taken = listOf(playlist("pl-1", "Road Trip"))
        assertEquals("road trip (2)", PlaylistLogic.uniquePlaylistName(taken, "road trip"))
        // Input base longer than 60 code points is truncated before checking.
        val truncatedBase = "a".repeat(70)
        assertEquals("a".repeat(60), PlaylistLogic.uniquePlaylistName(emptyList(), truncatedBase))
        // Unicode code points (emoji) are not split by truncation.
        val emojiBase = "\uD83C\uDFB5".repeat(70)
        val emojiUnique = PlaylistLogic.uniquePlaylistName(
            listOf(playlist("pl-1", "\uD83C\uDFB5".repeat(60))),
            emojiBase,
        )
        assertEquals(60, PlaylistLogic.charCount(emojiUnique))
        assertTrue(emojiUnique.endsWith(" (2)"))
    }

    @Test
    fun validatePlaylistName_matches_creation_rules() {
        val playlists = listOf(
            playlist("pl-1", "Road Trip"),
            playlist("pl-2", "华语收藏"),
        )
        // Null means valid.
        assertEquals(null, PlaylistLogic.validatePlaylistName(playlists, "  新歌单  "))
        assertEquals(null, PlaylistLogic.validatePlaylistName(playlists, "road trip", excludeId = "pl-1"))
        assertEquals(PlaylistNameError.EMPTY, PlaylistLogic.validatePlaylistName(playlists, "   "))
        assertEquals(PlaylistNameError.TOO_LONG, PlaylistLogic.validatePlaylistName(playlists, "a".repeat(61)))
        assertEquals(null, PlaylistLogic.validatePlaylistName(playlists, "a".repeat(60)))
        assertEquals(null, PlaylistLogic.validatePlaylistName(playlists, "\uD83C\uDFB5".repeat(60)))
        assertEquals(PlaylistNameError.DUPLICATE, PlaylistLogic.validatePlaylistName(playlists, " road trip "))
        assertEquals(
            PlaylistNameError.DUPLICATE,
            PlaylistLogic.validatePlaylistName(playlists, "华语收藏", excludeId = "other"),
        )
        // Excluding self allows keeping the same name (rename no-op).
        assertEquals(null, PlaylistLogic.validatePlaylistName(playlists, "华语收藏", excludeId = "pl-2"))
    }

    @Test
    fun validatePlaylistNameAgainstNames_and_length_share_ui_rules() {
        val names = listOf("Road Trip", "华语收藏")
        assertEquals(null, PlaylistLogic.validatePlaylistNameAgainstNames(names, "  新歌单  "))
        assertEquals(PlaylistNameError.EMPTY, PlaylistLogic.validatePlaylistNameAgainstNames(names, "   "))
        assertEquals(
            PlaylistNameError.TOO_LONG,
            PlaylistLogic.validatePlaylistNameAgainstNames(names, "a".repeat(61)),
        )
        assertEquals(null, PlaylistLogic.validatePlaylistNameAgainstNames(names, "a".repeat(60)))
        assertEquals(PlaylistNameError.DUPLICATE, PlaylistLogic.validatePlaylistNameAgainstNames(names, " road trip "))
        assertEquals(
            PlaylistNameError.DUPLICATE,
            PlaylistLogic.validatePlaylistNameAgainstNames(names, "华语收藏"),
        )
        // Callers exclude the renamed playlist's own name before calling.
        assertEquals(
            null,
            PlaylistLogic.validatePlaylistNameAgainstNames(
                names.filterNot { it == "华语收藏" },
                "华语收藏",
            ),
        )
        assertEquals(0, PlaylistLogic.playlistNameLength("   "))
        assertEquals(3, PlaylistLogic.playlistNameLength("  新歌单  "))
        assertEquals(60, PlaylistLogic.playlistNameLength("\uD83C\uDFB5".repeat(60)))
    }
}
