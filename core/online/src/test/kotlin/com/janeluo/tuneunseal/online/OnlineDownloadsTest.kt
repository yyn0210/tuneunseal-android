package com.janeluo.tuneunseal.online

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OnlineDownloadsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun expectError(contains: String, block: () -> Unit) {
        try {
            block()
            fail("expected OnlineException containing '$contains'")
        } catch (e: OnlineException) {
            assertTrue("message '${e.message}' should contain '$contains'", e.message!!.contains(contains))
        }
    }

    // ---- filename sanitation

    @Test
    fun `sanitize file stem combines title and artist and removes illegal characters`() {
        assertEquals("告白气球 - 周杰伦", sanitizeFileStem("告白气球", "周杰伦", "com.example.source", "t1"))
        assertEquals("标题", sanitizeFileStem("标题", "   ", "com.example.source", "t1"))
        assertEquals("歌手", sanitizeFileStem(" . ", "歌手", "com.example.source", "t1"))
        assertEquals("com.example.source-t1", sanitizeFileStem("...", "  ", "com.example.source", "t1"))
        assertEquals("a b c - d", sanitizeFileStem(" a/b:c? ", " d ", "com.example.source", "t1"))
        assertEquals("a b", sanitizeFileStem("a\t\nb", "", "com.example.source", "t1"))
        assertEquals("x y", sanitizeFileStem("x\\|y", "", "com.example.source", "t1"))
        assertEquals("x y", sanitizeFileStem("x*\"<>y", "", "com.example.source", "t1"))
        // Leading/trailing dots and spaces are trimmed; inner dots survive.
        assertEquals("A.B - C", sanitizeFileStem("..A.B..", ".C.", "s", "1"))
        // Full-width spaces are treated as whitespace.
        assertEquals("a b", sanitizeFileStem("a\u3000b", "", "s", "1"))
    }

    @Test
    fun `sanitize file stem guards reserved windows names`() {
        assertEquals("_CON", sanitizeFileStem("CON", "", "s", "1"))
        assertEquals("_con", sanitizeFileStem("con", "", "s", "1"))
        assertEquals("_COM1", sanitizeFileStem("COM1", "", "s", "1"))
        assertEquals("_LPT9", sanitizeFileStem("LPT9", "", "s", "1"))
        assertEquals("_NUL.txt", sanitizeFileStem("NUL.txt", "", "s", "1"))
        assertEquals("CONSOLE", sanitizeFileStem("CONSOLE", "", "s", "1"))
        assertEquals("COM0", sanitizeFileStem("COM0", "", "s", "1"))
        // Reserved artist only.
        assertEquals("标题 - _PRN", sanitizeFileStem("标题", "PRN", "s", "1"))
    }

    @Test
    fun `sanitize file stem truncates to 120 characters and 200 utf8 bytes`() {
        val longAscii = "a".repeat(150)
        val stemAscii = sanitizeFileStem(longAscii, "", "s", "1")
        assertEquals(120, stemAscii.length)

        val longHan = "音".repeat(150)
        val stemHan = sanitizeFileStem(longHan, "", "s", "1")
        assertEquals(66, stemHan.length)
        assertTrue(stemHan.toByteArray(Charsets.UTF_8).size <= 200)

        val emoji = "😀".repeat(150)
        val stemEmoji = sanitizeFileStem(emoji, "", "s", "1")
        assertEquals(50, stemEmoji.codePointCount(0, stemEmoji.length))
        assertTrue(stemEmoji.toByteArray(Charsets.UTF_8).size <= 200)

        // Title + artist combined truncation also respects both bounds.
        val combined = sanitizeFileStem("音".repeat(100), "乐".repeat(100), "s", "1")
        assertTrue(combined.toByteArray(Charsets.UTF_8).size <= 200)
        assertTrue(combined.codePointCount(0, combined.length) <= 120)
    }

    @Test
    fun `download filename appends extension and falls back`() {
        val track = testTrack(title = "A/B", artist = "C", sourceId = "com.example.source", id = "id-1")
        assertEquals("A B - C.mp3", downloadFileName(track, "mp3"))
        val fallback = testTrack(title = "///", artist = "", sourceId = "com.example.source", id = "id-1")
        assertEquals("com.example.source-id-1.flac", downloadFileName(fallback, "flac"))
    }

    // ---- extension inference

    @Test
    fun `normalize audio ext maps aliases and rejects unknown formats`() {
        assertEquals("mp3", normalizeAudioExt("MP3"))
        assertEquals("mp3", normalizeAudioExt(".mp3"))
        assertEquals("m4a", normalizeAudioExt("mp4"))
        assertEquals("m4a", normalizeAudioExt("m4a"))
        assertEquals("ogg", normalizeAudioExt("oga"))
        assertEquals("aiff", normalizeAudioExt("aif"))
        assertEquals("aiff", normalizeAudioExt("aiff"))
        assertEquals("ape", normalizeAudioExt("ape"))
        assertEquals("aac", normalizeAudioExt("aac"))
        assertNull(normalizeAudioExt(""))
        assertNull(normalizeAudioExt("txt"))
    }

    @Test
    fun `ext from content type maps known audio mimes only`() {
        assertEquals("mp3", extFromContentType("audio/mpeg"))
        assertEquals("mp3", extFromContentType("audio/mpeg; charset=utf-8"))
        assertEquals("mp3", extFromContentType("audio/x-mp3"))
        assertEquals("flac", extFromContentType("audio/flac"))
        assertEquals("ogg", extFromContentType("application/ogg"))
        assertEquals("wav", extFromContentType("audio/wav"))
        assertEquals("m4a", extFromContentType("audio/mp4"))
        assertEquals("aac", extFromContentType("audio/aac"))
        assertEquals("aiff", extFromContentType("audio/aiff"))
        assertEquals("ape", extFromContentType("audio/ape"))
        assertNull(extFromContentType("application/octet-stream"))
        assertNull(extFromContentType("text/html"))
        assertNull(extFromContentType(""))
    }

    @Test
    fun `non audio content types are detected`() {
        assertTrue(isNonAudioContentType("text/html; charset=utf-8"))
        assertTrue(isNonAudioContentType("text/plain"))
        assertTrue(isNonAudioContentType("image/png"))
        assertTrue(isNonAudioContentType("application/json"))
        assertTrue(isNonAudioContentType("application/xml"))
        assertTrue(isNonAudioContentType("application/javascript"))
        assertFalse(isNonAudioContentType("audio/mpeg"))
        assertFalse(isNonAudioContentType("application/octet-stream"))
        assertFalse(isNonAudioContentType("video/mp4"))
        assertFalse(isNonAudioContentType(""))
    }

    @Test
    fun `extension priority is content type then final url then original url then track format`() {
        assertEquals(
            "mp3",
            resolveDownloadExtension("https://x.com/a.flac", "https://x.com/a.ogg", "audio/mpeg", "wav"),
        )
        assertEquals(
            "flac",
            resolveDownloadExtension("https://x.com/a.FLAC?t=1", "https://x.com/a.ogg", "application/octet-stream", "wav"),
        )
        assertEquals(
            "ogg",
            resolveDownloadExtension("https://x.com/download", "https://x.com/a.ogg", null, "wav"),
        )
        assertEquals(
            "m4a",
            resolveDownloadExtension("https://x.com/download", "https://x.com/dl", null, "mp4"),
        )
        assertEquals(
            "aiff",
            resolveDownloadExtension("https://x.com/download", "https://x.com/dl", null, "aif"),
        )
        assertEquals(
            "ogg",
            resolveDownloadExtension("https://x.com/download", "https://x.com/dl", null, "oga"),
        )
        assertNull(resolveDownloadExtension("https://x.com/download", "https://x.com/dl", null, "xyz"))
    }

    // ---- hash / temp naming

    @Test
    fun `fnv1a64 hex matches desktop vector and is stable`() {
        assertEquals("569d64b24fbe9e44", fnv1a64Hex("com.example.source", "track-1"))
        assertEquals("569d64b24fbe9e44", fnv1a64Hex("com.example.source", "track-1"))
        assertTrue(fnv1a64Hex("a") != fnv1a64Hex("b"))
        assertEquals(16, fnv1a64Hex("").length)
    }

    @Test
    fun `temp token names use hidden part suffix`() {
        val token = nextTempToken()
        assertEquals(16, token.length)
        assertTrue(token.all { it in "0123456789abcdef" })
        assertTrue(nextTempToken() != token)
    }

    // ---- filesystem destination

    @Test
    fun `file download directory validates and creates directories`() {
        expectError("下载目录不能为空") { FileDownloadDirectory(null as File?).ensureReady() }
        expectError("下载目录不能为空") { FileDownloadDirectory("").ensureReady() }
        assertEquals("", FileDownloadDirectory("").displayName)

        val notDir = tmp.newFile("plain-file")
        expectError("无法创建下载目录（${notDir.path}）：目标不是目录") {
            FileDownloadDirectory(notDir).ensureReady()
        }

        val nested = File(tmp.root, "missing/nested/downloads")
        val dir = FileDownloadDirectory(nested)
        dir.ensureReady()
        assertTrue(nested.isDirectory)
        assertEquals(nested.path, dir.displayName)
        // Idempotent.
        dir.ensureReady()
    }

    @Test
    fun `temp files are hidden part files in the target directory`() {
        val target = tmp.newFolder("dl")
        val dir = FileDownloadDirectory(target)
        val temp = dir.createTempFile()
        assertTrue(temp.isFile)
        assertTrue(temp.name.startsWith(".tuneunseal-"))
        assertTrue(temp.name.endsWith(".part"))
        assertEquals(target.canonicalPath, temp.parentFile!!.canonicalPath)
        dir.cleanupTemp(temp)
        assertFalse(temp.exists())
        // Cleanup is best effort and never throws for missing files.
        dir.cleanupTemp(temp)
    }

    @Test
    fun `publish reserves unique names and never overwrites existing files`() {
        val target = tmp.newFolder("dl")
        val dir = FileDownloadDirectory(target)
        val content = syntheticBytes(4096, seed = 1)
        val temp1 = dir.createTempFile().apply { writeBytes(content) }
        val first = dir.publish(temp1, "曲目 - 歌手", "mp3")
        assertEquals("曲目 - 歌手.mp3", first.fileName)
        assertEquals(File(target, "曲目 - 歌手.mp3").path, first.location)
        assertArrayEquals(content, File(first.location).readBytes())
        assertFalse(temp1.exists())

        val temp2 = dir.createTempFile().apply { writeBytes(syntheticBytes(2048, seed = 2)) }
        val second = dir.publish(temp2, "曲目 - 歌手", "mp3")
        assertEquals("曲目 - 歌手 (1).mp3", second.fileName)
        assertArrayEquals(syntheticBytes(2048, seed = 2), File(second.location).readBytes())
        assertArrayEquals(content, File(first.location).readBytes())

        // A pre-existing unrelated file on disk forces numbering to skip it.
        File(target, "曲目 - 歌手 (2).mp3").writeBytes(byteArrayOf(1))
        val temp3 = dir.createTempFile().apply { writeBytes(syntheticBytes(1024, seed = 3)) }
        val third = dir.publish(temp3, "曲目 - 歌手", "mp3")
        assertEquals("曲目 - 歌手 (3).mp3", third.fileName)
        assertArrayEquals(byteArrayOf(1), File(target, "曲目 - 歌手 (2).mp3").readBytes())
    }

    @Test
    fun `publish no overwrite uses hard link or exclusive create and rejects existing targets`() {
        val from = tmp.newFile("from.bin").apply { writeBytes(syntheticBytes(2048)) }
        val to = File(tmp.root, "to.bin")
        assertTrue(publishNoOverwrite(from, to))
        assertArrayEquals(syntheticBytes(2048), to.readBytes())
        assertFalse(from.exists())

        // Existing target raises FileAlreadyExistsException.
        val from2 = tmp.newFile("from2.bin").apply { writeBytes(syntheticBytes(128)) }
        try {
            publishNoOverwrite(from2, to)
            fail("expected FileAlreadyExistsException")
        } catch (_: FileAlreadyExistsException) {
        }
        assertTrue(from2.exists())
        assertArrayEquals(syntheticBytes(2048), to.readBytes())

        // Exclusive-create copy path (fallback used when hard links unsupported).
        val from3 = tmp.newFile("from3.bin").apply { writeBytes(syntheticBytes(4096, seed = 9)) }
        val to3 = File(tmp.root, "to3.bin")
        assertTrue(publishViaExclusiveCreate(from3, to3))
        assertArrayEquals(syntheticBytes(4096, seed = 9), to3.readBytes())
        assertFalse(from3.exists())

        val from4 = tmp.newFile("from4.bin").apply { writeBytes(syntheticBytes(64)) }
        try {
            publishViaExclusiveCreate(from4, to3)
            fail("expected FileAlreadyExistsException")
        } catch (_: FileAlreadyExistsException) {
        }
        assertTrue(from4.exists())
        assertArrayEquals(syntheticBytes(4096, seed = 9), to3.readBytes())
    }

    @Test
    fun `concurrent publishes with the same stem never collide`() {
        val target = tmp.newFolder("dl")
        val dir = FileDownloadDirectory(target)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val tasks = (0 until 12).map { index ->
                Callable {
                    val temp = dir.createTempFile()
                    temp.writeBytes(syntheticBytes(1024 + index, seed = index))
                    index to dir.publish(temp, "同名", "flac")
                }
            }
            val results = pool.invokeAll(tasks).map { it.get() }
            val names = results.map { it.second.fileName }.toSet()
            assertEquals(12, names.size)
            assertTrue(names.contains("同名.flac"))
            for ((index, published) in results) {
                assertArrayEquals(syntheticBytes(1024 + index, seed = index), File(published.location).readBytes())
            }
            // No leftover temp files.
            assertEquals(0, target.listFiles()!!.count { it.name.endsWith(".part") })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `download directory interface cleanup is best effort`() {
        val target = tmp.newFolder("dl")
        val dir = FileDownloadDirectory(target)
        val temp = dir.createTempFile()
        assertNotNull(temp.parentFile)
        dir.cleanupTemp(temp)
        assertFalse(temp.exists())
    }
}
