package com.janeluo.tuneunseal.library

import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.LibraryData
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LibraryEngineTest {

    private fun tempCache(): File = Files.createTempDirectory("tuneunseal-cache").toFile()

    private fun engine(
        io: FakeDocumentIo,
        cache: File = tempCache(),
        platform: PlatformMetadataReader? = null,
    ): LibraryEngine = LibraryEngine(
        docIo = io,
        coverCache = CoverCache(File(cache, "covers")),
        platformMetadata = platform,
        clock = { 1_700_000_000_000L },
    )

    // -----------------------------------------------------------------------
    // Library scanning (desktop library.rs parity)
    // -----------------------------------------------------------------------

    @Test
    fun `scans_nested_audio_and_ignores_unrelated_and_hidden`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        val a = io.addFile(root, "a.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Song A")))
        val sub = io.addDirectories(root, "album/disc1")
        val b = io.addFile(sub, "b.flac", AudioFixtures.flac(title = "Song B", artist = "Artist"))
        io.addFile(root, "notes.txt", "hello".toByteArray())
        io.addFile(root, "noext", byteArrayOf(1, 2, 3))
        val hidden = io.addDirectory(root, ".hidden")
        val hiddenMp3 = io.addFile(hidden, "secret.mp3", AudioFixtures.mp3())
        val encrypted = io.addFile(root, "encrypted.ncm", byteArrayOf(9, 9, 9))
        io.addFile(root, "cover.jpg", AudioFixtures.JPEG)

        val report = engine(io).scanRoot(root)

        assertEquals(2, report.tracks.size)
        assertEquals(listOf(a, b), report.tracks.map { it.path })
        assertEquals(listOf("Song A", "Song B"), report.tracks.map { it.title })
        assertEquals("Artist", report.tracks[1].artist)
        assertEquals(4, report.skipped)
        assertTrue(report.errors.any { it == "不支持的加密音频格式（已跳过）：$encrypted" })
        assertFalse(io.readCalls.contains(encrypted))
        assertFalse(io.readCalls.contains(hiddenMp3))
        assertEquals("flac", report.tracks[1].format)
    }

    @Test
    fun `add_root_dedupes_and_persists_snapshot_roundtrip`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        val mp3 = io.addFile(root, "a.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Song A")))
        val eng = engine(io)

        var library = LibraryData()
        val first = eng.addRoot(library, root)
        assertEquals(listOf(root), first.library.roots)
        assertEquals(1, first.library.tracks.size)
        assertEquals(trackIdForPath(mp3), first.library.tracks[0].id)
        library = first.library

        val second = eng.addRoot(library, root)
        assertEquals(listOf(root), second.library.roots)
        assertEquals(1, second.library.tracks.size)
        assertEquals(first.library.tracks[0].id, second.library.tracks[0].id)
    }

    @Test
    fun `sidecar_lyrics_take_priority`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        val mp3 = AudioFixtures.mp3(
            id3 = AudioFixtures.standardId3Tag("Song", lyrics = "内嵌歌词"),
        )
        val uri = io.addFile(root, "track.mp3", mp3)
        io.addFile(root, "track.lrc", "[00:00.00]外部歌词".toByteArray(Charsets.UTF_8))

        val track = engine(io).scanFile(uri)

        assertEquals("[00:00.00]外部歌词", track.lyrics)
    }

    @Test
    fun `missing_root_reports_error`() {
        val io = FakeDocumentIo()
        val missing = "content://test/revoked"
        val report = engine(io).scanRoot(missing)

        assertTrue(report.tracks.isEmpty())
        assertEquals(listOf("文件夹不存在：$missing"), report.errors)
    }

    @Test
    fun `unreadable_root_keeps_tracks_out_and_reports_read_error`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        val sub = io.addDirectory(root, "locked")
        io.addFile(sub, "a.mp3", AudioFixtures.mp3())
        io.failList = { it == sub }

        val report = engine(io).scanRoot(root)

        assertTrue(report.tracks.isEmpty())
        assertTrue(report.errors.any { it.startsWith("读取目录失败 $sub") })
    }

    @Test
    fun `scan_file_and_rescan_extract_embedded_mp3_and_flac_covers`() {
        val io = FakeDocumentIo()
        val cache = tempCache()
        val root = io.makeRoot("library")
        val mp3 = io.addFile(
            root,
            "with_cover.mp3",
            AudioFixtures.mp3(
                id3 = AudioFixtures.standardId3Tag(
                    title = "MP3 Cover",
                    cover = AudioFixtures.PNG_1X1,
                ),
            ),
        )
        val flac = io.addFile(
            root,
            "with_cover.flac",
            AudioFixtures.flac(
                title = "FLAC Cover",
                durationMs = 2500L,
                cover = AudioFixtures.PNG_1X1,
            ),
        )
        val eng = engine(io, cache)

        val report = eng.scanRoot(root)
        assertEquals(2, report.tracks.size)
        for (track in report.tracks) {
            val coverPath = track.coverPath
            assertNotNull("cover missing for ${track.title}", coverPath)
            val file = File(coverPath!!)
            assertTrue(file.isFile)
            assertEquals(File(File(cache, "covers"), "${track.id}.png").absolutePath, file.absolutePath)
            assertArrayEquals(AudioFixtures.PNG_1X1, file.readBytes())
        }
        val mp3Track = report.tracks.first { it.path == mp3 }
        val flacTrack = report.tracks.first { it.path == flac }
        assertEquals("MP3 Cover", mp3Track.title)
        assertEquals("FLAC Cover", flacTrack.title)
        assertEquals(2500L, flacTrack.durationMs)
    }

    @Test
    fun `encrypted_extensions_are_skipped_and_rejected_without_disk_writes`() {
        val io = FakeDocumentIo()
        val cache = tempCache()
        val root = io.makeRoot("library")
        val encrypted = io.addFile(root, "protected.mflac", ByteArray(1024) { 7 })
        val eng = engine(io, cache)

        val report = eng.scanRoot(root)
        assertTrue(report.tracks.isEmpty())
        assertEquals(1, report.skipped)
        assertTrue(io.readCalls.isEmpty())
        assertFalse(File(cache, "covers").exists())

        val err = runCatching { eng.scanFile(encrypted) }.exceptionOrNull()
        assertTrue(err is CoreError.InvalidInput)
        assertEquals("不支持加密音频格式：$encrypted", err?.message)
        assertTrue(io.readCalls.isEmpty())

        val qmc = io.addFile(root, "protected.qmcflac", ByteArray(8))
        val err2 = runCatching { eng.scanFile(qmc) }.exceptionOrNull()
        assertTrue(err2 is CoreError.InvalidInput)
        assertTrue(io.readCalls.isEmpty())

        val editErr = runCatching {
            eng.editTags(encrypted, TrackTagEdit(title = "x"))
        }.exceptionOrNull()
        assertTrue(editErr is CoreError.InvalidInput)
        assertTrue(io.readCalls.isEmpty())
        assertTrue(io.writeCalls.isEmpty())
        assertTrue(io.createCalls.isEmpty())
        assertEquals(ByteArray(1024) { 7 }.toList(), io.bytesOf(encrypted)!!.toList())
    }

    @Test
    fun `single_file_import_dedupes_and_counts_skipped`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("files")
        val mp3 = io.addFile(root, "song.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Song")))
        val encrypted = io.addFile(root, "lock.ncm", byteArrayOf(1))
        val txt = io.addFile(root, "readme.txt", "x".toByteArray())
        val missing = "content://test/files/missing.mp3"
        val eng = engine(io)

        val change = eng.addFiles(LibraryData(), listOf(mp3, mp3, encrypted, txt, missing))

        assertEquals(1, change.library.tracks.size)
        assertEquals(mp3, change.library.tracks[0].path)
        assertEquals(3, change.report.skipped)
        assertEquals(1, change.report.tracks.size)
        assertTrue(change.report.errors.any { it == "文件不存在：$missing" })
        assertFalse(io.readCalls.contains(encrypted))

        // Adding again merges by id without duplicating.
        val again = eng.addFiles(change.library, listOf(mp3))
        assertEquals(1, again.library.tracks.size)
    }

    @Test
    fun `repair_tag_text_decodes_mislabeled_gbk_and_utf8`() {
        val gbkMoji = String(AudioFixtures.gbk("中文歌曲"), Charsets.ISO_8859_1)
        val utf8Moji = String("中文歌曲".toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
        assertEquals("中文歌曲", repairTagText(gbkMoji))
        assertEquals("中文歌曲", repairTagText(utf8Moji))
        // Accented Latin words are left alone.
        assertEquals("Ångström", repairTagText("Ångström"))
        assertEquals("Plain ASCII", repairTagText("Plain ASCII"))
    }

    @Test
    fun `scans_mp3_with_gbk_tags_mislabeled_as_iso_8859_1`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        val tag = AudioFixtures.id3v2(
            listOf(
                AudioFixtures.id3TextFrame("TIT2", 0, AudioFixtures.gbk("中文标题")),
                AudioFixtures.id3TextFrame("TPE1", 0, AudioFixtures.gbk("测试歌手")),
                AudioFixtures.id3TextFrame("TALB", 0, AudioFixtures.gbk("测试专辑")),
            ),
        )
        val uri = io.addFile(root, "song.mp3", AudioFixtures.mp3(id3 = tag))

        val track = engine(io).scanFile(uri)

        assertEquals("中文标题", track.title)
        assertEquals("测试歌手", track.artist)
        assertEquals("测试专辑", track.album)
    }

    @Test
    fun `missing_fields_fall_back_to_stem_and_empty_strings`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        val uri = io.addFile(root, "My Song.mp3", AudioFixtures.mp3())

        val track = engine(io).scanFile(uri)

        assertEquals("My Song", track.title)
        assertEquals("", track.artist)
        assertEquals("", track.album)
        assertEquals(AudioFixtures.mp3DurationMs(20), track.durationMs)
    }

    @Test
    fun `platform_fallback_fills_unknown_container_metadata`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        val uri = io.addFile(root, "mystery.aac", byteArrayOf(0, 1, 2, 3))
        val platform = PlatformMetadataReader { requested ->
            if (requested == uri) {
                PlatformMetadata(
                    title = "Platform Title",
                    artist = "Platform Artist",
                    album = "Platform Album",
                    durationMs = 123_456L,
                )
            } else {
                null
            }
        }

        val track = engine(io, platform = platform).scanFile(uri)

        assertEquals("Platform Title", track.title)
        assertEquals("Platform Artist", track.artist)
        assertEquals("Platform Album", track.album)
        assertEquals(123_456L, track.durationMs)
        assertEquals("aac", track.format)
    }

    @Test
    fun `rescan_preserves_single_file_tracks_and_drops_missing`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        val inRoot = io.addFile(root, "a.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("A")))
        val sub = io.addDirectory(root, "sub")
        val removedFromRoot = io.addFile(sub, "gone.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Gone")))
        val other = io.makeRoot("single")
        val single = io.addFile(other, "b.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("B")))
        val singleGone = io.addFile(other, "c.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("C")))
        val eng = engine(io)

        var library = eng.addRoot(LibraryData(), root).library
        library = eng.addFiles(library, listOf(single, singleGone)).library
        assertEquals(4, library.tracks.size)

        io.delete(removedFromRoot)
        io.delete(singleGone)
        val added = io.addFile(sub, "new.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("New")))

        val rescanned = eng.rescanRoots(library)
        assertEquals(
            listOf(inRoot, single, added).sorted(),
            rescanned.library.tracks.map { it.path }.sorted(),
        )
        assertEquals(listOf("A", "B", "New"), rescanned.library.tracks.map { it.title }.sorted())

        // Removing the root drops its tracks but keeps the single-file import.
        val withoutRoot = eng.removeRoot(rescanned.library, root)
        assertEquals(emptyList<String>(), withoutRoot.roots)
        assertEquals(listOf(single), withoutRoot.tracks.map { it.path })
    }

    @Test
    fun `rescan_reports_revoked_root_and_drops_its_tracks`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        io.addFile(root, "a.mp3", AudioFixtures.mp3())
        val eng = engine(io)
        val library = eng.addRoot(LibraryData(), root).library
        assertEquals(1, library.tracks.size)

        io.delete(root)
        val rescanned = eng.rescanRoots(library)

        assertTrue(rescanned.library.tracks.isEmpty())
        assertTrue(rescanned.report.errors.any { it == "文件夹不存在：$root" })
        assertEquals(listOf(root), rescanned.library.roots)
    }

    @Test
    fun `cover_cache_hits_cleanup_and_cache_clear_preserve_covers`() {
        val cacheDir = tempCache()
        val covers = File(cacheDir, "covers")
        val cache = CoverCache(covers)
        val id = "0123456789abcdef"

        assertNull(cache.save(id, ByteArray(0), "image/png"))
        assertNull(cache.save(id, null, null))

        val saved = cache.save(id, AudioFixtures.PNG_1X1, "image/png")
        assertEquals(File(covers, "$id.png").absolutePath, saved)
        // Hit: same content, unchanged file.
        val stamp = File(saved!!).lastModified()
        val hit = cache.save(id, AudioFixtures.PNG_1X1, "image/png")
        assertEquals(saved, hit)
        assertEquals(stamp, File(saved).lastModified())

        // Switching extension removes the stale PNG.
        val jpg = cache.save(id, AudioFixtures.JPEG, "image/jpeg")
        assertEquals(File(covers, "$id.jpg").absolutePath, jpg)
        assertFalse(File(covers, "$id.png").exists())

        // Orphan cleanup only removes IDs absent from the library.
        val keep = "fedcba9876543210"
        cache.save(keep, AudioFixtures.PNG_1X1, "image/png")
        assertEquals(1, cache.cleanup(setOf(id)))
        assertTrue(File(covers, "$id.jpg").exists())
        assertFalse(File(covers, "$keep.png").exists())

        // Clearing application cache preserves covers/.
        val store = com.janeluo.tuneunseal.store.Store(File(cacheDir, "data"), cacheDir)
        File(cacheDir, "remote").mkdirs()
        File(File(cacheDir, "remote"), "x.bin").writeBytes(byteArrayOf(1))
        store.clearCache()
        assertTrue(File(covers, "$id.jpg").exists())
    }

    @Test
    fun `cover_cache_find_reports_cached_file`() {
        val cache = CoverCache(File(tempCache(), "covers"))
        assertNull(cache.find("abc"))
        val path = cache.save("abc", AudioFixtures.PNG_1X1, null)
        assertNotNull(path)
        assertEquals(File(path!!), cache.find("abc"))
    }

    @Test
    fun `plain_document_uri_under_tree_canonicalizes_dedupe_lrc_and_edit`() {
        val io = FakeDocumentIo()
        val root = io.makeTreeRoot("library")
        val sub = io.addDirectories(root, "album")
        val canonical = io.addFile(
            sub,
            "song.mp3",
            AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Old", lyrics = "embedded")),
        )
        val lrc = io.addFile(sub, "song.lrc", "[00:00.00]旧歌词".toByteArray(Charsets.UTF_8))
        val plain = io.plainUriFor(canonical)
        val eng = engine(io)

        var library = eng.addRoot(LibraryData(), root).library
        assertEquals(listOf(canonical), library.tracks.map { it.path })
        assertEquals("[00:00.00]旧歌词", library.tracks[0].lyrics)

        // ACTION_OPEN_DOCUMENT plain URI of the same physical file must not
        // create a second track.
        val imported = eng.addFiles(library, listOf(plain))
        library = imported.library
        assertEquals(1, library.tracks.size)
        assertEquals(canonical, library.tracks[0].path)
        assertEquals(trackIdForPath(canonical), library.tracks[0].id)

        val scanned = eng.scanFile(plain)
        assertEquals(canonical, scanned.path)
        assertEquals("[00:00.00]旧歌词", scanned.lyrics)

        // Tag edit through the plain URI resolves the tree parent, finds and
        // updates the .lrc sidecar, and keeps the canonical track path.
        val result = eng.editTags(plain, TrackTagEdit(title = "New", lyrics = "[00:01.00]新歌词"))
        assertEquals(canonical, result.path)
        assertEquals("New", TagReader.read(io.bytesOf(result.path)!!, "mp3")!!.title)
        assertEquals("[00:01.00]新歌词", String(io.bytesOf(lrc)!!, Charsets.UTF_8))

        // A legacy persisted plain-URI track is replaced by the canonical
        // root-scanned track instead of being kept as an outside-root entry.
        val oldTrack = library.tracks[0].copy(path = plain, id = trackIdForPath(plain))
        val legacy = library.copy(tracks = listOf(oldTrack))
        val rescanned = eng.rescanRoots(legacy).library
        assertEquals(1, rescanned.tracks.size)
        assertEquals(listOf(canonical), rescanned.tracks.map { it.path })
        assertEquals("New", rescanned.tracks[0].title)
    }

    @Test
    fun `is_under_root_matches_plain_and_tree_scoped_saf_uris`() {
        val authority = "com.android.externalstorage.documents"
        val root = SafUriIdentity.buildTreeRootUri(authority, "primary:Music")
        val plain = SafUriIdentity.buildDocumentUri(authority, "primary:Music/a.mp3")
        val treeDoc = SafUriIdentity.buildTreeDocumentUri(authority, "primary:Music", "primary:Music/a.mp3")
        val other = SafUriIdentity.buildDocumentUri(authority, "primary:Other/a.mp3")
        assertTrue(LibraryEngine.isUnderRoot(root, root))
        assertTrue(LibraryEngine.isUnderRoot(plain, root))
        assertTrue(LibraryEngine.isUnderRoot(treeDoc, root))
        assertFalse(LibraryEngine.isUnderRoot(other, root))
    }
}
