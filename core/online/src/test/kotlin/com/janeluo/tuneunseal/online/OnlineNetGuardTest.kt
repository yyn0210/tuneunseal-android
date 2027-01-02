package com.janeluo.tuneunseal.online

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class OnlineNetGuardTest {

    private lateinit var server: MockWebServer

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

    @Test
    fun `blocks loopback private link-local and documentation addresses`() {
        val blocked = listOf(
            "127.0.0.1", "10.0.0.1", "172.16.0.1", "172.31.255.255", "192.168.1.1",
            "169.254.169.254", "0.0.0.0", "0.1.2.3", "100.64.0.1", "100.127.255.255",
            "224.0.0.1", "255.255.255.255", "192.0.2.1", "198.51.100.1", "203.0.113.1",
            "::1", "::", "fc00::1", "fd00::1", "fe80::1", "fec0::1", "ff02::1",
            "2001:db8::1", "::ffff:127.0.0.1",
            // 6to4 and NAT64 embedded IPv4 private/loopback targets.
            "2002:7f00:1::", "2002:a00:1::", "2002:c0a8:101::",
            "64:ff9b::7f00:1", "64:ff9b::a00:1", "64:ff9b::c0a8:101",
        )
        for (ip in blocked) {
            val address = InetAddress.getByName(ip)
            assertTrue("ip $ip", OnlineNetGuard.isBlockedIp(address))
        }
        val allowed = listOf(
            "93.184.216.34", "8.8.8.8", "172.15.255.255", "172.32.0.1", "100.63.255.255",
            "100.128.0.1", "2606:2800:220:1:248:1893:25c8:1946",
            // 6to4 and NAT64 wrappers around the public 93.184.216.34.
            "2002:5db8:d822::", "64:ff9b::5db8:d822",
        )
        for (ip in allowed) {
            val address = InetAddress.getByName(ip)
            assertTrue("ip $ip", !OnlineNetGuard.isBlockedIp(address))
        }
    }

    @Test
    fun `blocked host names include localhost and literal blocked ips`() {
        for (host in listOf(
            "127.0.0.1", "localhost", "LOCALHOST", "localhost.", "sub.localhost",
            "[::1]", "::1", "10.0.0.1", "192.168.1.1", "169.254.169.254",
            "0.0.0.0", "100.64.0.1", "fe80::1", "fd00::1",
        )) {
            assertTrue("host $host", OnlineNetGuard.isBlockedHostName(host))
        }
        for (host in listOf("example.com", "93.184.216.34", "2606:2800:220:1:248:1893:25c8:1946", "notlocalhost.com")) {
            assertTrue("host $host", !OnlineNetGuard.isBlockedHostName(host))
        }
        // parseIpLiteral never treats hostnames or malformed values as IPs.
        assertNull(OnlineNetGuard.parseIpLiteral("example.com"))
        assertNull(OnlineNetGuard.parseIpLiteral("999.1.1.1"))
        assertNull(OnlineNetGuard.parseIpLiteral("1.2.3"))
        assertNull(OnlineNetGuard.parseIpLiteral(""))
    }

    @Test
    fun `resolve safe host blocks private targets pins public addresses and reports dns failures`() {
        expectError("禁止访问本机、内网或链路本地地址：127.0.0.1") {
            OnlineNetGuard.resolveSafeHost("127.0.0.1", 80, false) { listOf(InetAddress.getByName("127.0.0.1")) }
        }
        expectError("禁止访问本机、内网或链路本地地址：localhost") {
            OnlineNetGuard.resolveSafeHost("localhost", 80, false) { listOf(InetAddress.getByName("93.184.216.34")) }
        }
        // Public literal IPs need no pinning.
        assertNull(
            OnlineNetGuard.resolveSafeHost("93.184.216.34", 80, false) { error("must not resolve literal") },
        )
        // Public resolved address is returned for pinning.
        val public = InetAddress.getByName("93.184.216.34")
        assertEquals(public, OnlineNetGuard.resolveSafeHost("example.test", 443, false) { listOf(public) })
        // A hostname resolving to any blocked address is rejected.
        expectError("禁止访问本机、内网或链路本地地址：evil.test") {
            OnlineNetGuard.resolveSafeHost("evil.test", 80, false) {
                listOf(InetAddress.getByName("93.184.216.34"), InetAddress.getByName("10.0.0.1"))
            }
        }
        expectError("解析主机地址失败（bad.test）") {
            OnlineNetGuard.resolveSafeHost("bad.test", 80, false) { throw UnknownHostException("no dns") }
        }
        expectError("无法解析主机地址：empty.test") {
            OnlineNetGuard.resolveSafeHost("empty.test", 80, false) { emptyList() }
        }
        // Escape hatch skips validation and pinning.
        assertNull(OnlineNetGuard.resolveSafeHost("127.0.0.1", 80, true) { error("must not resolve") })
    }

    @Test
    fun `guarded get streams body user agent and rejects unsafe urls`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("hello"))
        val client = GuardedHttpClient()
        val response = client.get(
            server.url("/hello").toString(),
            mapOf("X-Test" to "1"),
            GuardedGetOptions(connectTimeoutMs = 1000, totalTimeoutMs = 3000, allowPrivateNetwork = true),
        )
        response.use { resp ->
            assertTrue(resp.isSuccessful)
            assertEquals(200, resp.status)
            assertEquals("hello", resp.bodyStream()!!.readBytes().decodeToString())
        }
        val request = server.takeRequest()
        assertEquals("TuneUnseal/0.6.1", request.getHeader("User-Agent"))
        assertEquals("1", request.getHeader("X-Test"))

        for (url in listOf(
            "file:///etc/passwd",
            "ftp://example.com/a.mp3",
            "not a url",
        )) {
            expectError("http") {
                client.get(
                    url,
                    emptyMap(),
                    GuardedGetOptions(connectTimeoutMs = 200, totalTimeoutMs = 500),
                )
            }
        }
        for (url in listOf(
            "http://127.0.0.1:9/x",
            "http://localhost:9/x",
            "http://[::1]:9/x",
            "http://10.0.0.1/x",
            "http://192.168.1.1/x",
            "http://169.254.169.254/latest/meta-data",
            "http://0.0.0.0/x",
            "http://sub.localhost/x",
        )) {
            expectError("禁止访问") {
                client.get(
                    url,
                    emptyMap(),
                    GuardedGetOptions(connectTimeoutMs = 200, totalTimeoutMs = 500),
                )
            }
        }
    }

    @Test
    fun `guarded get follows relative and absolute redirects and re-validates each hop`() {
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/hello"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("hello"))
        val client = GuardedHttpClient()
        val options = GuardedGetOptions(connectTimeoutMs = 1000, totalTimeoutMs = 3000, allowPrivateNetwork = true)
        val response = client.get(server.url("/redirect").toString(), emptyMap(), options)
        response.use { resp ->
            assertEquals(200, resp.status)
            assertEquals("/hello", resp.finalUrl.encodedPath)
            assertEquals("hello", resp.bodyStream()!!.readBytes().decodeToString())
        }
        assertEquals(2, server.requestCount)

        // Redirect to a non-http scheme is rejected.
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "ftp://example.com/a"))
        expectError("重定向地址不是有效的 http/https URL") {
            client.get(server.url("/start").toString(), emptyMap(), options)
        }
        // Invalid Location header.
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "http://exa mple.com/"))
        expectError("重定向地址") {
            client.get(server.url("/start").toString(), emptyMap(), options)
        }
    }

    @Test
    fun `guarded get enforces redirect limit of five`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(302).addHeader("Location", "/loop")
        }
        val client = GuardedHttpClient()
        expectError("重定向次数超过上限（5 次）") {
            client.get(
                server.url("/start").toString(),
                emptyMap(),
                GuardedGetOptions(connectTimeoutMs = 1000, totalTimeoutMs = 3000, allowPrivateNetwork = true),
            )
        }
        // Initial request + 5 allowed hops before the 6th redirect response fails.
        assertEquals(6, server.requestCount)
    }

    @Test
    fun `guarded get maps timeouts and network failures`() {
        server.enqueue(
            MockResponse().setResponseCode(200).setHeadersDelay(700, TimeUnit.MILLISECONDS).setBody("late"),
        )
        val client = GuardedHttpClient()
        expectError("请求超时") {
            client.get(
                server.url("/slow").toString(),
                emptyMap(),
                GuardedGetOptions(connectTimeoutMs = 200, totalTimeoutMs = 250, allowPrivateNetwork = true),
            )
        }
        // Connection refused on a closed local port.
        val listener = java.net.ServerSocket(0)
        val port = listener.localPort
        listener.close()
        expectError("网络请求失败") {
            client.get(
                "http://127.0.0.1:$port/x.mp3",
                emptyMap(),
                GuardedGetOptions(connectTimeoutMs = 400, totalTimeoutMs = 1000, allowPrivateNetwork = true),
            )
        }
    }

    @Test
    fun `read limited enforces max bytes`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("0123456789"))
        val client = GuardedHttpClient()
        val response = client.get(
            server.url("/data").toString(),
            emptyMap(),
            GuardedGetOptions(connectTimeoutMs = 1000, totalTimeoutMs = 3000, allowPrivateNetwork = true),
        )
        response.use { resp ->
            expectError("大小上限（4 字节）") { readLimited(resp, 4) }
        }
        server.enqueue(MockResponse().setResponseCode(200).setBody("0123"))
        val ok = client.get(
            server.url("/data").toString(),
            emptyMap(),
            GuardedGetOptions(connectTimeoutMs = 1000, totalTimeoutMs = 3000, allowPrivateNetwork = true),
        )
        ok.use { resp -> assertEquals("0123", readLimited(resp, 4).decodeToString()) }
    }
}
