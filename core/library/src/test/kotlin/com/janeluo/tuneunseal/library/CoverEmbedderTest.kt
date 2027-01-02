package com.janeluo.tuneunseal.library

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CoverEmbedderTest {

    private val png1x1 = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
        0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
        0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
        0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00,
        0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
        0x42, 0x60, 0x82.toByte(),
    )

    private fun tempDir(): File = Files.createTempDirectory("tuneunseal-cover").toFile()

    private fun embedAndCheck(
        ext: String,
        original: ByteArray,
        mime: String = "image/png",
    ) {
        val dir = tempDir()
        val file = File(dir, "track.$ext")
        assertTrue(file.createNewFile())
        file.writeBytes(original)
        CoverEmbedder.embedCoverInFile(file, ext, png1x1, mime)
        val bytes = file.readBytes()
        val parsed = TagReader.read(bytes, ext)
        assertTrue("$ext: unreadable after embed", parsed != null)
        assertArrayEquals("$ext cover bytes", png1x1, parsed!!.coverBytes)
        assertEquals("$ext cover mime", mime, parsed.coverMime)
        // No temp files left behind.
        assertEquals("$ext temp cleanup", listOf("track.$ext"), dir.list()!!.sorted())
    }

    @Test
    fun `embeds png cover into mp3 flac wav mp4 and ogg`() {
        embedAndCheck("mp3", AudioFixtures.mp3(frameCount = 10, id3 = AudioFixtures.standardId3Tag("标题", "歌手")))
        embedAndCheck("flac", AudioFixtures.flac(title = "标题", artist = "歌手"))
        embedAndCheck("wav", AudioFixtures.wav())
        embedAndCheck("m4a", AudioFixtures.mp4(title = "标题", artist = "歌手"))
        embedAndCheck("ogg", AudioFixtures.oggVorbis(title = "标题", artist = "歌手"))
    }

    @Test
    fun `replaces existing cover with the new one`() {
        val oldPng = png1x1 + ByteArray(4)
        val dir = tempDir()
        val file = File(dir, "replace.mp3")
        file.writeBytes(
            AudioFixtures.mp3(frameCount = 10, id3 = AudioFixtures.standardId3Tag("标题", cover = oldPng)),
        )
        CoverEmbedder.embedCoverInFile(file, "mp3", png1x1, "image/png")
        val parsed = TagReader.read(file.readBytes(), "mp3")
        assertArrayEquals(png1x1, parsed!!.coverBytes)
    }

    @Test
    fun `unsupported container and missing file fail without touching bytes`() {
        val dir = tempDir()
        val file = File(dir, "track.ape")
        val original = ByteArray(64) { it.toByte() }
        file.writeBytes(original)
        try {
            CoverEmbedder.embedCoverInFile(file, "ape", png1x1, "image/png")
            fail("expected failure")
        } catch (e: CoverEmbedException) {
            assertTrue(e.message!!.isNotEmpty())
        }
        assertArrayEquals(original, file.readBytes())
        assertEquals(listOf("track.ape"), dir.list()!!.sorted())

        try {
            CoverEmbedder.embedCoverInFile(File(dir, "missing.mp3"), "mp3", png1x1, "image/png")
            fail("expected failure")
        } catch (e: CoverEmbedException) {
            assertTrue(e.message!!.contains("音频文件不存在"))
        }
        assertFalse(File(dir, "missing.mp3").exists())
    }

    @Test
    fun `corrupt mp3 never leaves temp files or mutates original`() {
        val dir = tempDir()
        val file = File(dir, "bad.mp3")
        val original = ByteArray(32) { 0x42 }
        file.writeBytes(original)
        try {
            CoverEmbedder.embedCoverInFile(file, "mp3", png1x1, "image/png")
            fail("expected failure")
        } catch (_: CoverEmbedException) {
        }
        assertArrayEquals(original, file.readBytes())
        assertEquals(listOf("bad.mp3"), dir.list()!!.sorted())
    }
}
