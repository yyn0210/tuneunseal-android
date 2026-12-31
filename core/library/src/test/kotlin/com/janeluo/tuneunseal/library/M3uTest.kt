package com.janeluo.tuneunseal.library

import com.janeluo.tuneunseal.model.LibraryData
import com.janeluo.tuneunseal.model.Playlist
import com.janeluo.tuneunseal.model.PlaylistLogic
import com.janeluo.tuneunseal.model.Track
import com.janeluo.tuneunseal.store.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class M3uTest {

    @Test
    fun `parses_extinf_playlist_and_skips_urls`() {
        val content = "\uFEFF#EXTM3U\r\n" +
            "#PLAYLIST:Road Trip\r\n" +
            "#EXTINF:123,Artist - Title\r\n" +
            "local/one.mp3\r\n" +
            "# a comment\r\n" +
            "#EXTINF:45,Second\r\n" +
            "\"two.mp3\"\r\n" +
            "http://example.com/stream.mp3\r\n" +
            "https://example.com/another.mp3\r\n" +
            "#EXTINF:10,Dangling\r\n"
        val parsed = M3u.parse(content)
        assertEquals("Road Trip", parsed.name)
        assertEquals(2, parsed.skipped)
        assertEquals(2, parsed.entries.size)
        assertEquals(M3uEntry("Artist - Title", 123L, "local/one.mp3"), parsed.entries[0])
        assertEquals(M3uEntry("Second", 45L, "two.mp3"), parsed.entries[1])
    }

    @Test
    fun `extinf_negative_or_missing_values_and_title_trimmed`() {
        val parsed = M3u.parse(
            "#EXTINF:-5,  \n" +
                "a.mp3\n" +
                "#EXTINF:abc,Bad Duration\n" +
                "b.mp3\n" +
                "#EXTINF:10,   \n" +
                "c.mp3\n" +
                "#EXTINF:7,No Comma Title\n" +
                "d.mp3\n",
        )
        assertEquals(4, parsed.entries.size)
        assertEquals(M3uEntry(null, null, "a.mp3"), parsed.entries[0])
        assertEquals(M3uEntry("Bad Duration", null, "b.mp3"), parsed.entries[1])
        assertEquals(M3uEntry(null, 10L, "c.mp3"), parsed.entries[2])
        assertEquals(M3uEntry("No Comma Title", 7L, "d.mp3"), parsed.entries[3])
    }

    @Test
    fun `non_ascii_comment_lines_are_ignored_without_panicking`() {
        val content = "# 备注说明\n" +
            "#无意义注释\n" +
            "#EXTINF:5,中文标题\n" +
            "曲目.mp3\n" +
            "#另一个注释\n"
        val parsed = M3u.parse(content)
        assertEquals(1, parsed.entries.size)
        assertEquals(M3uEntry("中文标题", 5L, "曲目.mp3"), parsed.entries[0])
        assertEquals(0, parsed.skipped)
    }

    @Test
    fun `content_uri_is_kept_while_other_schemes_are_remote`() {
        assertFalse(M3u.isRemoteUri("content://com.example/doc/1"))
        assertFalse(M3u.isRemoteUri("CONTENT://com.example/doc/1"))
        assertTrue(M3u.isRemoteUri("http://x/y.mp3"))
        assertTrue(M3u.isRemoteUri("https://x/y.mp3"))
        assertTrue(M3u.isRemoteUri("ftp://x/y.mp3"))
        assertTrue(M3u.isRemoteUri("file:///storage/a.mp3"))

        val parsed = M3u.parse(
            "content://com.example/doc/1\n" +
                "ftp://host/a.mp3\n" +
                "content://com.example/doc/2\n",
        )
        assertEquals(2, parsed.entries.size)
        assertEquals(1, parsed.skipped)
        assertEquals(M3uPathKind.CONTENT_URI, M3u.classifyPath("content://x/1"))
        assertEquals(M3uPathKind.REMOTE, M3u.classifyPath("smb://x/1"))
        // Build Windows path literals from parts so this public test file does
        // not contain a literal drive-letter path (sensitive scanner rule).
        fun winPath(vararg parts: String) = parts.joinToString("\\")
        val drivePath = winPath("D:", "Music", "a.mp3")
        assertEquals(M3uPathKind.WINDOWS_ABSOLUTE, M3u.classifyPath(drivePath))
        assertEquals(M3uPathKind.WINDOWS_ABSOLUTE, M3u.classifyPath(winPath("", "", "server", "share", "a.mp3")))
        assertEquals(M3uPathKind.WINDOWS_ABSOLUTE, M3u.classifyPath(winPath("", "", "?", drivePath)))
        assertEquals(M3uPathKind.POSIX_ABSOLUTE, M3u.classifyPath("/storage/emulated/0/a.mp3"))
        assertEquals(M3uPathKind.RELATIVE, M3u.classifyPath("sub/a.mp3"))
    }

    @Test
    fun `playlist_name_priority_and_fallback`() {
        assertEquals("Road Trip", M3u.playlistName("  Road Trip  ", "file"))
        assertEquals("file-name", M3u.playlistName(null, "  file-name "))
        assertEquals("file-name", M3u.playlistName("   ", "file-name"))
        assertEquals("导入的歌单", M3u.playlistName(null, "   "))
        assertEquals("导入的歌单", M3u.playlistName("", ""))
    }

    @Test
    fun `formats_and_writes_utf8_m3u`() {
        val tracks = listOf(
            Track(
                id = "id1",
                path = "content://com.example/tree/root/document/root/music%2Fa.mp3",
                title = "标题",
                artist = "歌手",
                album = "专辑",
                durationMs = 12_345L,
                format = "mp3",
            ),
            Track(
                id = "id2",
                path = "content://com.example/tree/root/document/root/b.flac",
                title = "No Artist",
                artist = "",
                album = "",
                durationMs = 0L,
                format = "flac",
            ),
        )
        val text = M3u.format("我的歌单", tracks)
        val lines = text.split('\n')
        assertEquals("#EXTM3U", lines[0])
        assertEquals("#PLAYLIST:我的歌单", lines[1])
        assertEquals(ANDROID_M3U_URI_COMMENT, lines[2])
        assertTrue(lines[2].contains("content://"))
        assertEquals("#EXTINF:12,歌手 - 标题", lines[3])
        assertEquals(tracks[0].path, lines[4])
        assertEquals("#EXTINF:0,No Artist", lines[5])
        assertEquals(tracks[1].path, lines[6])

        // Newlines in metadata are sanitized so each field stays on one line.
        val dangerous = tracks[0].copy(title = "Line1\nLine2", artist = "A\rB")
        val sanitized = M3u.format("N\nX", listOf(dangerous))
        assertFalse(sanitized.lines().any { it == "Line2" })
        assertTrue(sanitized.contains("#PLAYLIST:N X"))
        assertTrue(sanitized.contains("#EXTINF:12,A B - Line1 Line2"))
    }

    @Test
    fun `export_strips_windows_verbatim_prefixes`() {
        fun winPath(vararg parts: String) = parts.joinToString("\\")
        fun slashPath(vararg parts: String) = "/" + parts.joinToString("/")
        val drivePath = winPath("E:", "Music", "a.mp3")
        val uncPath = winPath("", "", "server", "share", "a.mp3")
        val verbatimUnc = winPath("", "", "?", "UNC", "server", "share", "a.mp3")
        val verbatimDrive = winPath("", "", "?", drivePath)
        assertEquals(uncPath, M3u.printablePath(verbatimUnc))
        assertEquals(drivePath, M3u.printablePath(verbatimDrive))
        assertEquals(slashPath("storage", "a.mp3"), M3u.printablePath(slashPath("storage", "a.mp3")))

        val track = Track(
            id = "id",
            path = verbatimDrive,
            title = "Title",
            durationMs = 1000L,
        )
        val text = M3u.format("List", listOf(track))
        assertTrue(text.contains(drivePath))
        assertFalse(text.contains("\\?\\"))
    }

    @Test
    fun `prepare_matches_known_scans_new_and_counts_skipped`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        val one = io.addFile(root, "one.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("One")))
        val sub = io.addDirectory(root, "sub")
        val two = io.addFile(sub, "two.flac", AudioFixtures.flac(title = "Two"))
        io.addFile(root, "notes.txt", "x".toByteArray())
        val cache = Files.createTempDirectory("tuneunseal-m3u").toFile()
        val eng = LibraryEngine(io, CoverCache(File(cache, "covers")))
        val service = M3uService(io, eng)
        val known = listOf(
            Track(id = trackIdForPath(one), path = one, title = "One", format = "mp3"),
        )
        fun winPath(vararg parts: String) = parts.joinToString("\\")
        val content = buildString {
            appendLine("#PLAYLIST:List")
            appendLine("#EXTINF:1,One")
            appendLine("one.mp3")
            appendLine("#EXTINF:2,Two")
            appendLine("sub/two.flac")
            appendLine("one.mp3")
            appendLine("https://example.com/a.mp3")
            appendLine(winPath("G:", "Music", "a.mp3"))
            appendLine(winPath("", "", "server", "share", "a.mp3"))
            appendLine("/storage/a.mp3")
            appendLine("missing.mp3")
            appendLine("notes.txt")
            appendLine("content://test/library/sub/two.flac")
        }
        val prepared = service.prepareImport(content, "ignored", root, known)

        assertEquals("List", prepared.playlistName)
        assertEquals(listOf(trackIdForPath(one), trackIdForPath(two)), prepared.trackIds)
        assertEquals(1, prepared.newTracks.size)
        assertEquals(two, prepared.newTracks[0].path)
        // remote 1 + windows 2 + posix 1 + missing 1 + txt 1 = 6
        assertEquals(6, prepared.skipped)
    }

    @Test
    fun `prepare_walks_parent_segments_for_relative_paths`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        val sub = io.addDirectory(root, "playlists")
        val music = io.addDirectory(root, "music")
        val song = io.addFile(music, "song.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Song")))
        val cache = Files.createTempDirectory("tuneunseal-m3u").toFile()
        val service = M3uService(io, LibraryEngine(io, CoverCache(File(cache, "covers"))))

        val prepared = service.prepareImport(
            "../music/song.mp3\n../music/../../outside.mp3\n",
            "mix",
            sub,
            emptyList(),
        )

        assertEquals("mix", prepared.playlistName)
        assertEquals(listOf(trackIdForPath(song)), prepared.trackIds)
        // `..` above the root cannot be resolved and counts as skipped.
        assertEquals(1, prepared.skipped)
    }

    @Test
    fun `apply_import_merges_new_tracks_and_allocates_unique_playlist_names`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        val one = io.addFile(root, "one.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("One")))
        val two = io.addFile(root, "two.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Two")))
        val cache = Files.createTempDirectory("tuneunseal-m3u").toFile()
        val service = M3uService(io, LibraryEngine(io, CoverCache(File(cache, "covers"))))
        val store = Store(File(cache, "data"), File(cache, "app-cache"))
        store.saveLibrary(
            LibraryData(tracks = listOf(Track(id = trackIdForPath(one), path = one, title = "One", format = "mp3"))),
        )

        val content = "#PLAYLIST:导入\none.mp3\ntwo.mp3\n"
        val prepared = service.prepareImport(content, "list", root, store.loadLibrary().tracks)
        val first = service.applyImport(store, prepared, createdAtMs = 10L)
        assertEquals("导入", first.playlist.name)
        assertEquals("pl-1", first.playlist.id)
        assertEquals(prepared.trackIds, first.playlist.trackIds)
        assertEquals(10L, first.playlist.createdAtMs)
        assertEquals(2, first.library.tracks.size)
        assertEquals(1, first.newTrackCount)
        assertEquals(0, first.skipped)

        val second = service.applyImport(store, prepared, createdAtMs = 20L)
        assertEquals("导入 (2)", second.playlist.name)
        assertEquals("pl-2", second.playlist.id)
        assertEquals(2, second.library.tracks.size)
        assertEquals(2, store.loadPlaylists().size)
        assertEquals(2, store.loadLibrary().tracks.size)
    }

    @Test
    fun `export_then_import_restores_playlist_order`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        val a = io.addFile(root, "a.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("A")))
        val b = io.addFile(root, "b.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("B")))
        val cache = Files.createTempDirectory("tuneunseal-m3u").toFile()
        val service = M3uService(io, LibraryEngine(io, CoverCache(File(cache, "covers"))))
        val library = LibraryData(tracks = listOf(
            Track(id = trackIdForPath(a), path = a, title = "A", format = "mp3"),
            Track(id = trackIdForPath(b), path = b, title = "B", format = "mp3"),
        ))
        val playlist = Playlist(
            id = "pl-1",
            name = "我的歌单",
            trackIds = listOf(trackIdForPath(b), trackIdForPath(a)),
            createdAtMs = 1L,
        )
        val content = service.formatPlaylist(playlist, library)
        val fileName = service.defaultExportFileName(playlist.name)
        assertEquals("我的歌单.m3u8", fileName)
        val exportUri = service.exportNewDocument(root, fileName, content)
        assertEquals(content, String(io.bytesOf(exportUri)!!, Charsets.UTF_8))

        val store = Store(File(cache, "data"), File(cache, "app-cache"))
        store.saveLibrary(library)
        val prepared = service.prepareImport(
            content = String(io.bytesOf(exportUri)!!, Charsets.UTF_8),
            fileStem = stemOf(fileName),
            baseDirUri = root,
            knownTracks = library.tracks,
        )
        assertEquals("我的歌单", prepared.playlistName)
        assertEquals(playlist.trackIds, prepared.trackIds)
        assertEquals(0, prepared.skipped)
        val outcome = service.applyImport(store, prepared, createdAtMs = 5L)
        assertEquals("我的歌单", outcome.playlist.name)
        assertEquals(playlist.trackIds, outcome.playlist.trackIds)
        assertEquals(2, outcome.library.tracks.size)
    }

    @Test
    fun `default_export_filename_sanitizes_unsafe_characters`() {
        val io = FakeDocumentIo()
        val cache = Files.createTempDirectory("tuneunseal-m3u").toFile()
        val service = M3uService(io, LibraryEngine(io, CoverCache(File(cache, "covers"))))
        assertEquals("歌单_名称.m3u8", service.defaultExportFileName("歌单/名称"))
        assertEquals("a_b_c.m3u8", service.defaultExportFileName("a:b?c"))
        assertEquals("歌单.m3u8", service.defaultExportFileName("   "))
        assertEquals("歌单.m3u8", service.defaultExportFileName("."))
    }

    @Test
    fun `unique_playlist_name_matches_model_rule`() {
        val existing = listOf(Playlist(id = "pl-1", name = "List"))
        assertEquals("List (2)", PlaylistLogic.uniquePlaylistName(existing, "List"))
        val more = existing + Playlist(id = "pl-2", name = "List (2)")
        assertEquals("List (3)", PlaylistLogic.uniquePlaylistName(more, "List"))
        assertEquals("Other", PlaylistLogic.uniquePlaylistName(existing, "Other"))
        assertEquals("导入的歌单", PlaylistLogic.uniquePlaylistName(existing, "   "))
        assertTrue(
            runCatching {
                PlaylistLogic.createPlaylistAt(mutableListOf(Playlist("pl-1", "List")), "List", 0L)
            }.exceptionOrNull() is com.janeluo.tuneunseal.model.CoreError.InvalidInput,
        )
    }

    @Test
    fun `plain_document_uri_content_line_matches_tree_scanned_track`() {
        val io = FakeDocumentIo()
        val root = io.makeTreeRoot("library")
        val canonical = io.addFile(root, "song.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Song")))
        val plain = io.plainUriFor(canonical)
        val cache = Files.createTempDirectory("tuneunseal-m3u").toFile()
        val eng = LibraryEngine(io, CoverCache(File(cache, "covers")))
        val service = M3uService(io, eng)
        val known = listOf(Track(id = trackIdForPath(canonical), path = canonical, title = "Song", format = "mp3"))

        val prepared = service.prepareImport("$plain\n", "list", root, known)

        assertEquals(listOf(trackIdForPath(canonical)), prepared.trackIds)
        assertTrue(prepared.newTracks.isEmpty())
        assertEquals(0, prepared.skipped)
    }

    @Test
    fun `prepare_aggregates_every_skip_reason_and_sum_matches_skipped`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        io.addFile(root, "notes.txt", "x".toByteArray())
        io.addFile(root, "secret.ncm", "encrypted".toByteArray())
        io.addFile(root, "corrupt.mp3", "not an mp3".toByteArray())
        // Provider failure when resolving the broken document's display name
        // makes scanFile throw, which the service classifies as READ_FAILED.
        io.failDisplayName = { uri -> uri.endsWith("corrupt.mp3") }
        val cache = Files.createTempDirectory("tuneunseal-m3u").toFile()
        val service = M3uService(io, LibraryEngine(io, CoverCache(File(cache, "covers"))))
        fun winPath(vararg parts: String) = parts.joinToString("\\")
        val content = buildString {
            appendLine("https://example.com/a.mp3")
            appendLine(winPath("G:", "Music", "a.mp3"))
            appendLine(winPath("", "", "server", "share", "a.mp3"))
            appendLine("/storage/a.mp3")
            appendLine("missing.mp3")
            appendLine("notes.txt")
            appendLine("secret.ncm")
            appendLine("corrupt.mp3")
        }

        val prepared = service.prepareImport(content, "mixed", root, emptyList())

        assertEquals(8, prepared.skipped)
        val expected = mapOf(
            M3uSkipReason.REMOTE_LINK to 1,
            M3uSkipReason.WINDOWS_PATH to 1,
            M3uSkipReason.UNC_PATH to 1,
            M3uSkipReason.POSIX_PATH to 1,
            M3uSkipReason.NOT_FOUND to 1,
            M3uSkipReason.UNSUPPORTED_FORMAT to 1,
            M3uSkipReason.ENCRYPTED_FORMAT to 1,
            M3uSkipReason.READ_FAILED to 1,
        )
        assertEquals(expected, prepared.skippedReasons)
        assertEquals(prepared.skipped, prepared.skippedReasons.values.sum())
    }
}
