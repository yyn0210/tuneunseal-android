package com.janeluo.tuneunseal.library

import com.janeluo.tuneunseal.model.CoreError
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TagWriterTest {

    private fun engine(io: FakeDocumentIo): LibraryEngine {
        val cache = Files.createTempDirectory("tuneunseal-tags").toFile()
        return LibraryEngine(io, CoverCache(File(cache, "covers")), clock = { 1_700_000_000_000L })
    }

    private fun names(io: FakeDocumentIo, root: String): List<String> =
        io.childNames(root).sorted()

    @Test
    fun `writes_tags_to_mp3_copy_and_rejects_blank_title`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("music")
        val original = AudioFixtures.mp3(
            frameCount = 30,
            id3 = AudioFixtures.standardId3Tag(
                title = "Old",
                artist = "Old Artist",
                album = "Old Album",
                lyrics = "old lyrics",
                cover = AudioFixtures.PNG_1X1,
            ),
            id3v1Title = "V1 Title",
            id3v1Artist = "V1 Artist",
        )
        val uri = io.addFile(root, "song.mp3", original)
        val eng = engine(io)

        // Blank title is rejected before any write.
        val blank = runCatching {
            eng.editTags(uri, TrackTagEdit(title = "   ", artist = "x"))
        }.exceptionOrNull()
        assertTrue(blank is CoreError.InvalidInput)
        assertEquals("标题不能为空", blank?.message)
        assertTrue(io.writeCalls.isEmpty())
        assertArrayEquals(original, io.bytesOf(uri))
        assertEquals(listOf("song.mp3"), names(io, root))

        val edit = TrackTagEdit(
            title = "新标题",
            artist = "新歌手",
            album = "新专辑",
            lyrics = "[00:01.00]新歌词",
        )
        val result = eng.editTags(uri, edit)
        assertEquals(edit, result.edit)
        assertEquals(uri, result.path)
        assertArrayEquals(original, original) // unchanged fixture reference
        val written = io.bytesOf(uri)!!
        val parsed = TagReader.read(written, "mp3")!!
        assertEquals("新标题", parsed.title)
        assertEquals("新歌手", parsed.artist)
        assertEquals("新专辑", parsed.album)
        assertEquals("[00:01.00]新歌词", parsed.lyrics)
        // Audio duration still parses after the rewrite (30 frames + no ID3v1
        // frame confusion: ID3v1 tail remains, so duration ignores last 128 B).
        assertEquals(AudioFixtures.mp3DurationMs(30), parsed.durationMs)
        // Existing cover art is preserved (desktop lofty mutates the tag in place).
        assertArrayEquals(AudioFixtures.PNG_1X1, parsed.coverBytes)
        assertEquals("image/png", parsed.coverMime)
        assertEquals(listOf("song.mp3"), names(io, root))
        assertTrue(io.createCalls.any { it.contains(".tagtmp-") })

        // Clearing artist/album writes an ID3v2 tag that no longer exposes the
        // ID3v1 fallback values.
        val cleared = eng.editTags(uri, TrackTagEdit(title = "Only Title"))
        val parsedCleared = TagReader.read(io.bytesOf(cleared.path)!!, "mp3")!!
        assertEquals("Only Title", parsedCleared.title)
        assertEquals("", parsedCleared.artist ?: "")
        assertEquals("", parsedCleared.album ?: "")
        assertEquals("", parsedCleared.lyrics ?: "")
    }

    @Test
    fun `inserts_id3v2_tag_into_untagged_mp3`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("music")
        val original = AudioFixtures.mp3(frameCount = 10)
        val uri = io.addFile(root, "raw.mp3", original)
        val eng = engine(io)

        val result = eng.editTags(uri, TrackTagEdit(title = "Inserted", artist = "A"))
        val parsed = TagReader.read(io.bytesOf(result.path)!!, "mp3")!!
        assertEquals("Inserted", parsed.title)
        assertEquals("A", parsed.artist)
        assertEquals(AudioFixtures.mp3DurationMs(10), parsed.durationMs)
    }

    @Test
    fun `syncs_existing_lrc_sidecar_and_clears_it`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("music")
        val uri = io.addFile(
            root,
            "song.mp3",
            AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("T", lyrics = "old embedded")),
        )
        val lrcUri = io.addFile(root, "song.lrc", "[00:00.00]旧歌词".toByteArray(Charsets.UTF_8))
        val eng = engine(io)

        val edit = TrackTagEdit(title = "T", lyrics = "[00:10.00]新歌词\n[00:20.00]第二行")
        val result = eng.editTags(uri, edit)

        assertEquals(edit.lyrics, TagReader.read(io.bytesOf(result.path)!!, "mp3")!!.lyrics)
        assertEquals(edit.lyrics, String(io.bytesOf(lrcUri)!!, Charsets.UTF_8))
        assertEquals(listOf("song.lrc", "song.mp3"), names(io, root))

        // Clearing lyrics writes an empty sidecar (desktop parity).
        val cleared = eng.editTags(uri, TrackTagEdit(title = "T", lyrics = ""))
        assertEquals("", TagReader.read(io.bytesOf(cleared.path)!!, "mp3")!!.lyrics ?: "")
        // Note: TagReader treats an empty USLT as empty string; sidecar is empty.
        assertEquals("", String(io.bytesOf(lrcUri)!!, Charsets.UTF_8))
        // Scanning after clearing falls back to no lyrics (blank sidecar ignored).
        val rescanned = eng.scanFile(uri)
        assertEquals(null, rescanned.lyrics)
        assertEquals(listOf("song.lrc", "song.mp3"), names(io, root))
    }

    @Test
    fun `does_not_create_lrc_sidecar_when_none_exists`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("music")
        val uri = io.addFile(root, "song.mp3", AudioFixtures.mp3())
        val eng = engine(io)

        eng.editTags(uri, TrackTagEdit(title = "T", lyrics = "new lyrics"))

        assertEquals(listOf("song.mp3"), names(io, root))
    }

    @Test
    fun `rejects_encrypted_missing_and_unsupported_files`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("music")
        val encrypted = io.addFile(root, "lock.mflac", byteArrayOf(1, 2, 3))
        val missing = "content://test/music/missing.mp3"
        val aiff = io.addFile(root, "old.aiff", ByteArray(16))
        val aac = io.addFile(root, "old.aac", ByteArray(16))
        val eng = engine(io)

        val e1 = runCatching { eng.editTags(encrypted, TrackTagEdit(title = "x")) }.exceptionOrNull()
        assertTrue(e1 is CoreError.InvalidInput)
        assertEquals("不支持加密音频格式：$encrypted", e1?.message)
        val e2 = runCatching { eng.editTags(missing, TrackTagEdit(title = "x")) }.exceptionOrNull()
        assertTrue(e2 is CoreError.NotFound)
        assertEquals("音频文件不存在：$missing", e2?.message)
        val e3 = runCatching { eng.editTags(aiff, TrackTagEdit(title = "x")) }.exceptionOrNull()
        assertTrue(e3 is CoreError.InvalidInput)
        assertEquals("该音频格式不支持写入标签", e3?.message)
        val e4 = runCatching { eng.editTags(aac, TrackTagEdit(title = "x")) }.exceptionOrNull()
        assertTrue(e4 is CoreError.InvalidInput)
        assertEquals("该音频格式不支持写入标签", e4?.message)

        assertTrue(io.readCalls.isEmpty())
        assertTrue(io.writeCalls.isEmpty())
        assertTrue(io.createCalls.isEmpty())
        assertEquals(listOf("lock.mflac", "old.aac", "old.aiff"), names(io, root))
    }

    @Test
    fun `updates_flac_preserving_other_blocks_cover_and_duration`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("music")
        val original = AudioFixtures.flac(
            title = "Old",
            artist = "Old Artist",
            album = "Old Album",
            lyrics = "old",
            durationMs = 5000L,
            cover = AudioFixtures.PNG_1X1,
            extraComments = mapOf("DATE" to "2024", "TRACKNUMBER" to "3"),
            sampleRate = 48000,
        )
        val uri = io.addFile(root, "song.flac", original)
        val eng = engine(io)

        val edit = TrackTagEdit(title = "新 FLAC", artist = "新歌手", album = "", lyrics = "新歌词")
        val result = eng.editTags(uri, edit)
        val bytes = io.bytesOf(result.path)!!
        val parsed = TagReader.read(bytes, "flac")!!
        assertEquals("新 FLAC", parsed.title)
        assertEquals("新歌手", parsed.artist)
        assertEquals("", parsed.album ?: "")
        assertEquals("新歌词", parsed.lyrics)
        assertEquals(5000L, parsed.durationMs)
        assertArrayEquals(AudioFixtures.PNG_1X1, parsed.coverBytes)
        val text = String(bytes, Charsets.ISO_8859_1)
        assertTrue(text.contains("DATE=2024"))
        assertTrue(text.contains("TRACKNUMBER=3"))
        assertFalse(text.contains("ALBUM="))
        assertEquals(listOf("song.flac"), names(io, root))
    }

    @Test
    fun `updates_mp4_preserves_cover_and_patches_chunk_offsets`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("music")
        val original = AudioFixtures.mp4(
            title = "Old",
            artist = "Old Artist",
            album = "Old Album",
            lyrics = "old",
            cover = AudioFixtures.PNG_1X1,
            durationMs = 4321L,
            withStco = true,
        )
        assertEquals(
            AudioFixtures.mp4MdatPayloadOffset(original),
            AudioFixtures.mp4FirstStcoOffset(original),
        )
        val uri = io.addFile(root, "song.m4a", original)
        val eng = engine(io)

        val edit = TrackTagEdit(
            title = "新 MP4 标题",
            artist = "新歌手",
            album = "新专辑",
            lyrics = "新歌词",
        )
        val result = eng.editTags(uri, edit)
        val bytes = io.bytesOf(result.path)!!
        val parsed = TagReader.read(bytes, "m4a")!!
        assertEquals("新 MP4 标题", parsed.title)
        assertEquals("新歌手", parsed.artist)
        assertEquals("新专辑", parsed.album)
        assertEquals("新歌词", parsed.lyrics)
        assertEquals(4321L, parsed.durationMs)
        assertArrayEquals(AudioFixtures.PNG_1X1, parsed.coverBytes)
        // moov grown before mdat: stco offsets must still point at mdat payload.
        assertEquals(
            AudioFixtures.mp4MdatPayloadOffset(bytes),
            AudioFixtures.mp4FirstStcoOffset(bytes),
        )
        assertTrue(AudioFixtures.mp4MdatPayloadOffset(bytes) > AudioFixtures.mp4MdatPayloadOffset(original))
        assertEquals(listOf("song.m4a"), names(io, root))
    }

    @Test
    fun `updates_wav_with_embedded_id3_and_keeps_info_suppressed`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("music")
        val original = AudioFixtures.wav(
            seconds = 0.5f,
            sampleRate = 8000,
            info = mapOf("title" to "Info Title", "artist" to "Info Artist", "album" to "Info Album"),
        )
        val uri = io.addFile(root, "song.wav", original)
        val eng = engine(io)

        val edit = TrackTagEdit(title = "ID3 Title", artist = "ID3 Artist", album = "", lyrics = "ID3 歌词")
        val result = eng.editTags(uri, edit)
        val bytes = io.bytesOf(result.path)!!
        val parsed = TagReader.read(bytes, "wav")!!
        assertEquals("ID3 Title", parsed.title)
        assertEquals("ID3 Artist", parsed.artist)
        assertEquals("", parsed.album ?: "")
        assertEquals("ID3 歌词", parsed.lyrics)
        assertEquals(500L, parsed.durationMs)

        // A second edit clearing the artist must not fall back to INFO values.
        val second = eng.editTags(uri, TrackTagEdit(title = "Only"))
        val parsed2 = TagReader.read(io.bytesOf(second.path)!!, "wav")!!
        assertEquals("Only", parsed2.title)
        assertEquals("", parsed2.artist ?: "")
        assertEquals("", parsed2.album ?: "")
        assertEquals("", parsed2.lyrics ?: "")
        assertEquals(500L, parsed2.durationMs)
        assertEquals(listOf("song.wav"), names(io, root))
    }

    @Test
    fun `updates_ogg_vorbis_and_opus_tags`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("music")
        val vorbisUri = io.addFile(
            root,
            "song.ogg",
            AudioFixtures.oggVorbis(
                title = "Old",
                artist = "Old Artist",
                album = "Old Album",
                lyrics = "old",
                cover = AudioFixtures.PNG_1X1,
                granule = 88200L,
            ),
        )
        val opusUri = io.addFile(
            root,
            "voice.ogg",
            AudioFixtures.oggOpus(title = "Old", artist = "Old", granule = 96000L, preSkip = 312),
        )
        val eng = engine(io)

        val vorbis = eng.editTags(
            vorbisUri,
            TrackTagEdit(title = "新 Ogg", artist = "新歌手", album = "新专辑", lyrics = "新歌词"),
        )
        val parsedVorbis = TagReader.read(io.bytesOf(vorbis.path)!!, "ogg")!!
        assertEquals("新 Ogg", parsedVorbis.title)
        assertEquals("新歌手", parsedVorbis.artist)
        assertEquals("新专辑", parsedVorbis.album)
        assertEquals("新歌词", parsedVorbis.lyrics)
        assertEquals(2000L, parsedVorbis.durationMs)
        assertArrayEquals(AudioFixtures.PNG_1X1, parsedVorbis.coverBytes)

        val opus = eng.editTags(
            opusUri,
            TrackTagEdit(title = "新 Opus", artist = "Opus 歌手", album = "", lyrics = ""),
        )
        val parsedOpus = TagReader.read(io.bytesOf(opus.path)!!, "ogg")!!
        assertEquals("新 Opus", parsedOpus.title)
        assertEquals("Opus 歌手", parsedOpus.artist)
        assertEquals("", parsedOpus.album ?: "")
        assertEquals("", parsedOpus.lyrics ?: "")
        assertTrue(parsedOpus.durationMs in 1993L..1994L)
        assertEquals(listOf("song.ogg", "voice.ogg"), names(io, root))
    }

    @Test
    fun `rolls_back_when_temp_write_fails`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("music")
        val original = AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Old"))
        val uri = io.addFile(root, "song.mp3", original)
        io.failWrite = { target, _ -> target.contains(".tagtmp-") }
        val eng = engine(io)

        val err = runCatching { eng.editTags(uri, TrackTagEdit(title = "New")) }.exceptionOrNull()
        assertTrue(err is CoreError.Io)
        assertTrue(err!!.message!!.startsWith("写入音频标签失败"))
        assertArrayEquals(original, io.bytesOf(uri))
        assertEquals(listOf("song.mp3"), names(io, root))
    }

    @Test
    fun `rolls_back_when_replace_rename_fails`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("music")
        val original = AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Old"))
        val uri = io.addFile(root, "song.mp3", original)
        io.failRename = { target, newName -> target.contains(".tagtmp-") && newName == "song.mp3" }
        val eng = engine(io)

        val err = runCatching { eng.editTags(uri, TrackTagEdit(title = "New")) }.exceptionOrNull()
        assertTrue(err is CoreError.Io)
        assertEquals("写入音频标签失败：无法替换原文件", err?.message)
        assertArrayEquals(original, io.bytesOf(uri))
        assertEquals(listOf("song.mp3"), names(io, root))
    }

    @Test
    fun `rolls_back_audio_when_lrc_swap_fails`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("music")
        val original = AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Old"))
        val originalLrc = "[00:00.00]old".toByteArray(Charsets.UTF_8)
        val uri = io.addFile(root, "song.mp3", original)
        val lrc = io.addFile(root, "song.lrc", originalLrc)
        io.failRename = { target, _ -> target.contains(".lrctmp-") }
        val eng = engine(io)

        val err = runCatching {
            eng.editTags(uri, TrackTagEdit(title = "New", lyrics = "new lyrics"))
        }.exceptionOrNull()
        assertTrue(err is CoreError.Io)
        assertEquals("写入音频标签失败：无法更新歌词文件", err?.message)
        assertArrayEquals(original, io.bytesOf(uri))
        assertArrayEquals(originalLrc, io.bytesOf(lrc))
        assertEquals(listOf("song.lrc", "song.mp3"), names(io, root))
    }

    @Test
    fun `rolls_back_when_verification_fails`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("music")
        val original = AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Old"))
        val uri = io.addFile(root, "song.mp3", original)
        io.transformWrite = { target, bytes ->
            if (target.contains(".tagtmp-")) {
                ByteArray(bytes.size) { 0x55 } // corrupt the written temp bytes
            } else {
                bytes
            }
        }
        val eng = engine(io)

        val err = runCatching { eng.editTags(uri, TrackTagEdit(title = "New")) }.exceptionOrNull()
        assertTrue(err is CoreError.Io)
        assertTrue(err!!.message!!.startsWith("校验音频标签失败"))
        assertArrayEquals(original, io.bytesOf(uri))
        assertEquals(listOf("song.mp3"), names(io, root))
        assertFalse(io.writeCalls.isEmpty())
    }

    @Test
    fun `rejects_tag_edit_for_document_without_known_parent`() {
        val io = FakeDocumentIo()
        val standalone = FakeDocumentIo().apply {
            makeRoot("solo")
        }
        // A document known only by read access (no parent in our tree map).
        val uri = standalone.addFile("content://test/solo", "song.mp3", AudioFixtures.mp3())
        // Wrap: parentOf returns null to emulate a document outside any tree.
        val noParentIo = object : DocumentIo by standalone {
            override fun parentOf(uri: String): String? = null
        }
        val cache = Files.createTempDirectory("tuneunseal-tags").toFile()
        val eng = LibraryEngine(noParentIo, CoverCache(File(cache, "covers")))
        val err = runCatching { eng.editTags(uri, TrackTagEdit(title = "New")) }.exceptionOrNull()
        assertTrue(err is CoreError.InvalidInput)
        assertNotNull(err?.message)
        assertTrue(err!!.message!!.contains("无法写入标签"))
        assertEquals(uri, uri)
        assertTrue(io.readCalls.isEmpty())
    }
}
