package com.janeluo.tuneunseal.online

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

class OnlineCoverTest {

    private lateinit var server: MockWebServer
    private val client = GuardedHttpClient()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun expectError(contains: String, block: () -> Unit) {
        try {
            block()
            fail("expected OnlineException containing '$contains'")
        } catch (e: OnlineException) {
            assertTrue("message '${e.message}' should contain '$contains'", e.message!!.contains(contains))
        }
    }

    private fun fetch(
        path: String = "/cover.png",
        connectMs: Long = 1000,
        totalMs: Long = 2000,
    ): CoverImage = fetchCover(
        url = server.url(path).toString(),
        connectTimeoutMs = connectMs,
        totalTimeoutMs = totalMs,
        allowPrivateNetwork = true,
        httpClient = client,
    )

    @Test
    fun `validates image by minimum size and magic bytes`() {
        val png = TEST_PNG_1X1
        assertEquals(CoverFormat.PNG, CoverImage.validate(png).format)
        assertEquals("image/png", CoverImage.validate(png).mime)
        assertEquals(CoverFormat.JPEG, CoverFormat.fromMagic(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0)))
        assertEquals(CoverFormat.GIF, CoverFormat.fromMagic("GIF89a".toByteArray() + ByteArray(6)))
        assertEquals(CoverFormat.GIF, CoverFormat.fromMagic("GIF87a".toByteArray() + ByteArray(6)))
        assertEquals(
            CoverFormat.WEBP,
            CoverFormat.fromMagic("RIFF".toByteArray() + byteArrayOf(0, 0, 0, 0) + "WEBP".toByteArray()),
        )
        expectError("封面图片无效：内容过短") {
            CoverImage.validate(ByteArray(11))
        }
        expectError("封面图片无效：不是受支持的图片格式") {
            CoverImage.validate("<html>not an image</html>".toByteArray())
        }
    }

    @Test
    fun `fetch cover success ignores octet-stream content type and trusts magic bytes`() {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .addHeader("Content-Type", "application/octet-stream")
                .setBody(okio.Buffer().write(TEST_PNG_1X1)),
        )
        val cover = fetch()
        assertArrayEquals(TEST_PNG_1X1, cover.bytes)
        assertEquals(CoverFormat.PNG, cover.format)
        assertEquals("/cover.png", server.takeRequest().path)
        // Empty/absent Content-Type is acceptable too.
        server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(TEST_PNG_1X1)))
        assertEquals(CoverFormat.PNG, fetch().format)
    }

    @Test
    fun `fetch cover rejects invalid url http errors content types and fake images`() {
        expectError("封面地址不是有效的 http/https URL") {
            fetchCover("ftp://example.com/c.png", 500, 500, false, client)
        }
        expectError("封面地址不是有效的 http/https URL") {
            fetchCover("not a url", 500, 500, false, client)
        }

        server.enqueue(MockResponse().setResponseCode(404).setBody("not found"))
        expectError("下载封面失败：HTTP 404") { fetch("/cover-404.jpg") }

        server.enqueue(
            MockResponse().setResponseCode(200)
                .addHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<html>blocked</html>"),
        )
        expectError("下载封面失败：服务器返回的不是图片（Content-Type: text/html）") {
            fetch("/cover-html.jpg")
        }

        server.enqueue(
            MockResponse().setResponseCode(200)
                .addHeader("Content-Type", "image/svg+xml")
                .setBody("<svg></svg>"),
        )
        expectError("服务器返回的不是图片（Content-Type: image/svg+xml）") {
            fetch("/cover-svg.svg")
        }

        server.enqueue(
            MockResponse().setResponseCode(200)
                .addHeader("Content-Type", "application/octet-stream")
                .setBody("<html>not an image</html>"),
        )
        expectError("封面图片无效：不是受支持的图片格式") { fetch("/cover-fake.jpg") }
    }

    @Test
    fun `fetch cover rejects oversized bodies and times out slow responses`() {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .addHeader("Content-Type", "image/jpeg")
                .setBody(okio.Buffer().write(ByteArray((COVER_MAX_BYTES + 1).toInt()))),
        )
        expectError("封面图片超过大小上限（8388608 字节）") { fetch("/cover-huge.jpg") }

        server.enqueue(
            MockResponse().setResponseCode(200)
                .addHeader("Content-Type", "image/png")
                .setHeadersDelay(700, TimeUnit.MILLISECONDS)
                .setBody(okio.Buffer().write(TEST_PNG_1X1)),
        )
        expectError("下载封面超时") { fetch("/cover-slow.jpg", totalMs = 200) }
    }

    @Test
    fun `fetch cover maps network errors`() {
        val listener = java.net.ServerSocket(0)
        val port = listener.localPort
        listener.close()
        expectError("网络请求失败") {
            fetchCover(
                "http://127.0.0.1:$port/c.png",
                300,
                800,
                true,
                client,
            )
        }
        // Strict policy rejects loopback before connecting.
        expectError("禁止访问") {
            fetchCover(server.url("/c.png").toString(), 300, 800, false, client)
        }
    }

    @Test
    fun `cover bytes are kept verbatim`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(64) { 3 }
        server.enqueue(
            MockResponse().setResponseCode(200)
                .addHeader("Content-Type", "image/jpeg")
                .setBody(okio.Buffer().write(jpeg)),
        )
        val cover = fetch("/a.jpg")
        assertEquals(CoverFormat.JPEG, cover.format)
        assertEquals("image/jpeg", cover.mime)
        assertArrayEquals(jpeg, cover.bytes)
    }
}
