package com.janeluo.tuneunseal.library

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagReaderTest {

    @Test
    fun `parses_mp3_id3v23_with_unicode_lyrics_and_cover`() {
        val cover = AudioFixtures.PNG_1X1
        val bytes = AudioFixtures.mp3(
            frameCount = 40,
            id3 = AudioFixtures.standardId3Tag(
                title = "中文标题",
                artist = "测试歌手",
                album = "测试专辑",
                lyrics = "[00:00.00]第一行\n第二行",
                cover = cover,
            ),
        )
        val parsed = TagReader.read(bytes, "mp3")
        assertNotNull(parsed)
        assertEquals("中文标题", parsed!!.title)
        assertEquals("测试歌手", parsed.artist)
        assertEquals("测试专辑", parsed.album)
        assertEquals("[00:00.00]第一行\n第二行", parsed.lyrics)
        assertEquals(AudioFixtures.mp3DurationMs(40), parsed.durationMs)
        assertArrayEquals(cover, parsed.coverBytes)
        assertEquals("image/png", parsed.coverMime)
    }

    @Test
    fun `parses_mp3_id3v24_syncsafe_frames`() {
        val bytes = AudioFixtures.mp3(
            id3 = AudioFixtures.standardId3Tag(
                title = "Version Four",
                artist = "Artist 4",
                album = "Album 4",
                version = 4,
            ),
        )
        val parsed = TagReader.read(bytes, "mp3")!!
        assertEquals("Version Four", parsed.title)
        assertEquals("Artist 4", parsed.artist)
        assertEquals("Album 4", parsed.album)
    }

    @Test
    fun `mp3_id3v1_fallback_and_id3v2_authority`() {
        val v1Only = AudioFixtures.mp3(
            id3v1Title = "Old Title",
            id3v1Artist = "Old Artist",
            id3v1Album = "Old Album",
        )
        val parsedV1 = TagReader.read(v1Only, "mp3")!!
        assertEquals("Old Title", parsedV1.title)
        assertEquals("Old Artist", parsedV1.artist)
        assertEquals("Old Album", parsedV1.album)
        assertEquals(AudioFixtures.mp3DurationMs(20), parsedV1.durationMs)

        // ID3v2 present: it is authoritative, so an ID3v1-only field does not
        // leak back when the ID3v2 tag leaves it empty.
        val both = AudioFixtures.mp3(
            id3 = AudioFixtures.standardId3Tag(title = "New Title"),
            id3v1Title = "Old Title",
            id3v1Artist = "Old Artist",
            id3v1Album = "Old Album",
        )
        val parsedBoth = TagReader.read(both, "mp3")!!
        assertEquals("New Title", parsedBoth.title)
        assertEquals("", parsedBoth.artist ?: "")
        assertEquals("", parsedBoth.album ?: "")
    }

    @Test
    fun `parses_mp3_vbr_xing_frame_count`() {
        // MPEG1 Layer III, 44.1 kHz, 128 kbps frame with Xing header.
        val out = java.io.ByteArrayOutputStream()
        val first = ByteArray(417)
        first[0] = 0xFF.toByte()
        first[1] = 0xFB.toByte()
        first[2] = 0x90.toByte()
        first[3] = 0x00
        // Side info 32 bytes -> Xing at offset 4 + 32 = 36.
        System.arraycopy("Xing".toByteArray(), 0, first, 36, 4)
        first[40] = 0x00
        first[41] = 0x00
        first[42] = 0x00
        first[43] = 0x03 // flags: frames field
        // frames = 100 big-endian
        first[44] = 0
        first[45] = 0
        first[46] = 0
        first[47] = 100
        out.write(first)
        repeat(99) { out.write(ByteArray(417) { 0 }) }
        val parsed = TagReader.read(out.toByteArray(), "mp3")!!
        assertEquals(100 * 1152L * 1000L / 44100L, parsed.durationMs)
    }

    @Test
    fun `parses_flac_vorbis_comments_picture_and_duration`() {
        val bytes = AudioFixtures.flac(
            title = "FLAC 标题",
            artist = "歌手",
            album = "专辑",
            lyrics = "歌词",
            durationMs = 3456L,
            cover = AudioFixtures.PNG_1X1,
            extraComments = mapOf("DATE" to "2024"),
            sampleRate = 48000,
        )
        val parsed = TagReader.read(bytes, "flac")!!
        assertEquals("FLAC 标题", parsed.title)
        assertEquals("歌手", parsed.artist)
        assertEquals("专辑", parsed.album)
        assertEquals("歌词", parsed.lyrics)
        assertEquals(3456L, parsed.durationMs)
        assertArrayEquals(AudioFixtures.PNG_1X1, parsed.coverBytes)
        assertEquals("image/png", parsed.coverMime)
    }

    @Test
    fun `parses_mp4_ilst_items_cover_and_mvhd_duration`() {
        val bytes = AudioFixtures.mp4(
            title = "MP4 Title",
            artist = "MP4 Artist",
            album = "MP4 Album",
            lyrics = "MP4 Lyrics",
            cover = AudioFixtures.PNG_1X1,
            coverType = 14,
            durationMs = 4321L,
        )
        val parsed = TagReader.read(bytes, "m4a")!!
        assertEquals("MP4 Title", parsed.title)
        assertEquals("MP4 Artist", parsed.artist)
        assertEquals("MP4 Album", parsed.album)
        assertEquals("MP4 Lyrics", parsed.lyrics)
        assertEquals(4321L, parsed.durationMs)
        assertArrayEquals(AudioFixtures.PNG_1X1, parsed.coverBytes)
        assertEquals("image/png", parsed.coverMime)
    }

    @Test
    fun `parses_ogg_vorbis_comments_cover_and_duration`() {
        val bytes = AudioFixtures.oggVorbis(
            title = "Ogg 标题",
            artist = "Ogg 歌手",
            album = "Ogg 专辑",
            lyrics = "Ogg 歌词",
            cover = AudioFixtures.PNG_1X1,
            sampleRate = 44100,
            granule = 88200L,
        )
        val parsed = TagReader.read(bytes, "ogg")!!
        assertEquals("Ogg 标题", parsed.title)
        assertEquals("Ogg 歌手", parsed.artist)
        assertEquals("Ogg 专辑", parsed.album)
        assertEquals("Ogg 歌词", parsed.lyrics)
        assertEquals(2000L, parsed.durationMs)
        assertArrayEquals(AudioFixtures.PNG_1X1, parsed.coverBytes)
    }

    @Test
    fun `parses_ogg_opus_tags_and_granule_duration`() {
        val bytes = AudioFixtures.oggOpus(
            title = "Opus 标题",
            artist = "Opus 歌手",
            album = "Opus 专辑",
            granule = 96000L,
            preSkip = 312,
        )
        val parsed = TagReader.read(bytes, "opus") ?: TagReader.read(bytes, "ogg")!!
        assertEquals("Opus 标题", parsed.title)
        assertEquals("Opus 歌手", parsed.artist)
        assertEquals("Opus 专辑", parsed.album)
        // (96000 - 312) / 48000 s = 1993.5 ms -> 1993 or 1994 depending on rounding.
        assertTrue("duration=${parsed.durationMs}", parsed.durationMs in 1993L..1994L)
    }

    @Test
    fun `parses_wav_info_fallback_and_embedded_id3_authority`() {
        val info = AudioFixtures.wav(
            seconds = 0.5f,
            sampleRate = 8000,
            info = mapOf("title" to "WAV Title", "artist" to "WAV Artist", "album" to "WAV Album"),
        )
        val parsedInfo = TagReader.read(info, "wav")!!
        assertEquals("WAV Title", parsedInfo.title)
        assertEquals("WAV Artist", parsedInfo.artist)
        assertEquals("WAV Album", parsedInfo.album)
        assertEquals(500L, parsedInfo.durationMs)
        assertNull(parsedInfo.coverBytes)

        val id3 = AudioFixtures.standardId3Tag(title = "ID3 Title", artist = "ID3 Artist")
        val withId3 = AudioFixtures.wav(
            seconds = 0.25f,
            sampleRate = 8000,
            id3 = id3,
            info = mapOf("title" to "WAV Title", "artist" to "WAV Artist", "album" to "WAV Album"),
        )
        val parsedId3 = TagReader.read(withId3, "wav")!!
        assertEquals("ID3 Title", parsedId3.title)
        assertEquals("ID3 Artist", parsedId3.artist)
        // INFO fallback is not merged once an ID3 chunk is authoritative, so
        // fields cleared in the editor stay cleared.
        assertEquals("", parsedId3.album ?: "")
        assertEquals(250L, parsedId3.durationMs)
    }

    @Test
    fun `unknown_container_returns_null`() {
        assertNull(TagReader.read(ByteArray(16), "aiff"))
        assertNull(TagReader.read(ByteArray(4), "mp3"))
        assertNull(TagReader.read("not audio".toByteArray(), "flac"))
    }

    @Test
    fun `truncated_or_overflowing_mp4_boxes_do_not_throw`() {
        // ftyp box (8 bytes, empty payload) followed by a box whose 32-bit
        // size (0x7FFFFFFF) would overflow `pos + size.toInt()`.
        val bytes = byteArrayOf(
            0, 0, 0, 8, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
            'm'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(), 'v'.code.toByte(),
        )
        val parsed = runCatching { TagReader.read(bytes, "m4a") }.exceptionOrNull()
        assertNull(parsed)
        assertNull(TagReader.read(bytes, "mp4"))
        assertTrue(TagReader.mp4Boxes(bytes, 0, bytes.size).size == 1)

        val writeErr = runCatching {
            TagWriter.apply(bytes, "m4a", TrackTagEdit(title = "x"))
        }.exceptionOrNull()
        assertTrue(writeErr is TagWriteException)
    }

    @Test
    fun `wav_id3_chunk_with_zero_size_at_eof_is_bounds_safe`() {
        val bytes = java.io.ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(Charsets.ISO_8859_1))
            write(byteArrayOf(12, 0, 0, 0)) // riff size (not trusted)
            write("WAVE".toByteArray(Charsets.ISO_8859_1))
            write("id3 ".toByteArray(Charsets.ISO_8859_1))
            write(byteArrayOf(0, 0, 0, 0)) // chunk size 0 ends at EOF
        }.toByteArray()
        val err = runCatching { TagReader.read(bytes, "wav") }.exceptionOrNull()
        assertNull(err)
        val parsed = TagReader.read(bytes, "wav")
        assertNotNull(parsed)
        assertNull(parsed!!.title)

        // The writer must also survive the empty id3 chunk at EOF.
        val writeErr = runCatching {
            TagWriter.apply(bytes, "wav", TrackTagEdit(title = "New"))
        }.exceptionOrNull()
        assertNull(writeErr)
        val written = TagWriter.apply(bytes, "wav", TrackTagEdit(title = "New"))
        assertEquals("New", TagReader.read(written, "wav")!!.title)
    }

    @Test
    fun `ogg_truncated_header_page_returns_without_throwing`() {
        val full = AudioFixtures.oggVorbis(title = "Old")
        val cut = full.copyOfRange(0, minOf(full.size, 40))
        val err = runCatching { TagReader.read(cut, "ogg") }.exceptionOrNull()
        assertNull(err)
    }
}
