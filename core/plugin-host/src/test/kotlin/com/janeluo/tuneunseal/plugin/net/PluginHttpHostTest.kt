package com.janeluo.tuneunseal.plugin.net

import com.janeluo.tuneunseal.model.GrantMode
import com.janeluo.tuneunseal.model.PLUGIN_SCHEMA
import com.janeluo.tuneunseal.model.PluginGrants
import com.janeluo.tuneunseal.model.PluginManifest
import com.janeluo.tuneunseal.model.parsePluginManifest
import com.janeluo.tuneunseal.plugin.audit.PluginAuditLog
import com.janeluo.tuneunseal.plugin.host.PermissionPrompter
import com.janeluo.tuneunseal.plugin.host.PermissionRequest
import java.net.InetAddress
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** PH-05: `http_request` validation, host allowlist/grants, SSRF guard, redirects, limits and audit. */
class PluginHttpHostTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun manifest(hosts: String = """["localhost","api.example.test","cdn.example.test"]"""): PluginManifest =
        parsePluginManifest(
            """{"schema":"$PLUGIN_SCHEMA","id":"sample.plugin","name":"Sample","version":"1.0.0","api_version":2,"min_app_version":"0.4.0","capabilities":[],"permissions":{"network_hosts":$hosts}}""",
        )

    private fun errorOf(envelope: String): Pair<String, String> {
        val obj = Json.parseToJsonElement(envelope) as JsonObject
        assertEquals(false, (obj["ok"] as JsonPrimitive).content.toBoolean())
        val err = obj["error"] as JsonObject
        return (err["code"] as JsonPrimitive).content to (err["message"] as JsonPrimitive).content
    }

    private fun dataOf(envelope: String): JsonObject {
        val obj = Json.parseToJsonElement(envelope) as JsonObject
        assertEquals(true, (obj["ok"] as JsonPrimitive).content.toBoolean())
        return obj["data"] as JsonObject
    }

    private fun host(
        m: PluginManifest = manifest(),
        grants: () -> PluginGrants = { PluginGrants(network = mapOf("localhost" to GrantMode.ALLOW, "api.example.test" to GrantMode.ALLOW, "cdn.example.test" to GrantMode.ALLOW)) },
        prompter: PermissionPrompter = PermissionPrompter.NON_INTERACTIVE,
        engine: PluginHttpEngine = OkHttpPluginHttpEngine(),
        policy: HttpPolicy = HttpPolicy(allowPrivateNetwork = true),
        resolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
        audit: PluginAuditLog = PluginAuditLog(tmp.root),
    ) = PluginHttpHostImpl(
        pluginId = m.id,
        manifest = m,
        grantsLoader = grants,
        prompter = prompter,
        audit = audit,
        policy = policy,
        engine = engine,
        resolver = resolver,
    )

    private fun fakeEngine(block: (HttpRequestData, Long, Long) -> HttpResponseData): PluginHttpEngine =
        object : PluginHttpEngine {
            override fun execute(request: HttpRequestData, connectTimeoutMs: Long, totalTimeoutMs: Long): HttpResponseData =
                block(request, connectTimeoutMs, totalTimeoutMs)
        }

    private fun loopbackResolver(): (String) -> List<InetAddress> = { listOf(InetAddress.getByName("127.0.0.1")) }

    @Test
    fun allowsGetPostAndHeadAgainstAllowedHostWithMockWebServer() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(200).setHeader("X-Test", "yes").setBody("hello"))
            server.enqueue(MockResponse().setResponseCode(201).setBody("created"))
            server.enqueue(MockResponse().setResponseCode(200).setBody("ignored"))
            val audit = PluginAuditLog(tmp.root)
            val h = host(audit = audit)
            val base = "http://localhost:${server.port}"

            val get = dataOf(h.request("""{"method":"GET","url":"$base/hello","headers":{"X-Demo":"1"}}"""))
            assertEquals("200", (get["status"] as JsonPrimitive).content)
            assertEquals("hello", (get["body"] as JsonPrimitive).content)
            assertEquals("yes", ((get["headers"] as JsonObject)["x-test"] as JsonPrimitive).content)
            assertEquals("$base/hello", (get["final_url"] as JsonPrimitive).content)
            val rec1 = server.takeRequest()
            assertEquals("GET", rec1.method)
            assertEquals("/hello", rec1.path)
            assertEquals("1", rec1.getHeader("X-Demo"))

            val post = dataOf(h.request("""{"method":"POST","url":"$base/create","headers":{"Content-Type":"text/plain"},"body":"payload"}"""))
            assertEquals("201", (post["status"] as JsonPrimitive).content)
            val rec2 = server.takeRequest()
            assertEquals("POST", rec2.method)
            assertEquals("payload", rec2.body.readUtf8())
            assertEquals("text/plain", rec2.getHeader("Content-Type"))

            val head = dataOf(h.request("""{"method":"HEAD","url":"$base/head"}"""))
            assertEquals("200", (head["status"] as JsonPrimitive).content)
            assertEquals("", (head["body"] as JsonPrimitive).content)

            val auditEntries = audit.recent(10).filter { it.event == "http" }
            assertEquals(3, auditEntries.size)
            assertTrue(auditEntries.all { it.decision == "allow" })
            assertEquals("$base/hello", auditEntries[0].target)
            assertTrue(auditEntries.all { it.detail == "status=200" || it.detail == "status=201" })
            // Request body is never recorded in audit.
            assertFalse(auditEntries.any { it.detail?.contains("payload") == true || it.target.contains("payload") })
        }
    }

    @Test
    fun rejectsUndeclaredHostDeniedGrantAndMissingHost() {
        var called = false
        val engine = fakeEngine { _, _, _ -> called = true; HttpResponseData(200, emptyMap(), ByteArray(0)) }
        val home = host(m = manifest("""["localhost"]"""), grants = { PluginGrants(network = mapOf("localhost" to GrantMode.ALLOW)) }, engine = engine)
        val (code1, msg1) = errorOf(home.request("""{"url":"https://evil.example.test/"}"""))
        assertEquals("host_not_allowed", code1)
        assertTrue(msg1.contains("evil.example.test"))
        val (code2, _) = errorOf(home.request("""{"url":"http://api.example.test/"}"""))
        assertEquals("host_not_allowed", code2)

        val denied = host(grants = { PluginGrants(network = mapOf("localhost" to GrantMode.DENY)) }, engine = engine)
        assertEquals("permission_denied", errorOf(denied.request("""{"url":"http://localhost/"}""")).first)

        // Unsupported scheme / userinfo / relative URL never reach the engine.
        val h = host(engine = engine)
        assertEquals("unsupported_scheme", errorOf(h.request("""{"url":"ftp://localhost/x"}""")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"url":"http://user:pass@localhost/x"}""")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"url":"/relative"}""")).first)
        assertFalse(called)
    }

    @Test
    fun privateNetworkGuardBlocksLoopbackPrivateLinkLocalCgnatAndIpv6() {
        val policy = HttpPolicy(allowPrivateNetwork = false)
        for (hostName in listOf("localhost", "x.localhost", "foo.local", "svc.internal", "host.home.arpa")) {
            assertTrue(hostName, NetGuard.isBlockedHostName(hostName))
        }
        assertFalse(NetGuard.isBlockedHostName("example.invalid"))

        for (ip in listOf(
            "127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.1", "169.254.169.254", "100.64.0.1",
            "0.0.0.0", "224.0.0.1", "255.255.255.255",
            "192.0.2.1", "198.51.100.7", "203.0.113.9", "198.18.0.1",
            "::1", "fc00::1", "fd12::1", "fe80::1", "ff02::1", "::ffff:127.0.0.1",
            "2002:7f00:0001::1", "2002:0a00:0001::1", "64:ff9b::7f00:1", "64:ff9b::a00:1",
        )) {
            assertTrue(ip, NetGuard.isBlockedAddress(InetAddress.getByName(ip)))
        }
        for (ip in listOf(
            "93.184.216.34",
            "2606:2800:220:1:248:1893:25c8:1946",
            "2002:5db8:d822::1",
            "64:ff9b::5db8:d822",
        )) {
            assertFalse(ip, NetGuard.isBlockedAddress(InetAddress.getByName(ip)))
        }

        assertTrue(NetGuard.isLiteralIp("127.0.0.1"))
        assertTrue(NetGuard.isLiteralIp("::1"))
        assertFalse(NetGuard.isLiteralIp("example.invalid"))

        // The host layer must block before any socket is opened, even though the host is declared.
        var engineCalled = false
        val engine = fakeEngine { _, _, _ -> engineCalled = true; HttpResponseData(200, emptyMap(), ByteArray(0)) }
        val m = manifest("""["api.example.test"]""")
        val blocked = host(
            m = m,
            grants = { PluginGrants(network = mapOf("api.example.test" to GrantMode.ALLOW)) },
            engine = engine,
            policy = policy,
            resolver = { listOf(InetAddress.getByName("10.0.0.5")) },
        )
        val (code, msg) = errorOf(blocked.request("""{"url":"http://api.example.test/x"}"""))
        assertEquals("blocked_address", code)
        assertTrue(msg.contains("已阻止"))
        assertFalse(engineCalled)

        // A mixed DNS answer (one public + one private) is rejected entirely.
        val mixed = host(
            m = m,
            grants = { PluginGrants(network = mapOf("api.example.test" to GrantMode.ALLOW)) },
            engine = engine,
            policy = policy,
            resolver = {
                listOf(InetAddress.getByName("93.184.216.34"), InetAddress.getByName("127.0.0.1"))
            },
        )
        assertEquals("blocked_address", errorOf(mixed.request("""{"url":"http://api.example.test/x"}""")).first)
        assertFalse(engineCalled)
    }

    @Test
    fun askModeBackgroundDeniesAndForegroundPrompts() {
        val audit = PluginAuditLog(tmp.root)
        val askGrants = { PluginGrants(network = mapOf("localhost" to GrantMode.ASK)) }
        val engine = fakeEngine { _, _, _ -> HttpResponseData(200, emptyMap(), "ok".toByteArray()) }

        // Background: no prompt -> permission_required + deny audit.
        val background = host(grants = askGrants, prompter = PermissionPrompter.NON_INTERACTIVE, engine = engine, audit = audit)
        val (code, msg) = errorOf(background.request("""{"url":"http://localhost/x"}"""))
        assertEquals("permission_required", code)
        assertTrue(msg.contains("插件管理"))
        assertEquals("deny", audit.recent(1).single().decision)
        assertEquals("permission_required", audit.recent(1).single().detail)

        // Foreground allow -> ask_allowed audit.
        var prompted: PermissionRequest? = null
        val allow = object : PermissionPrompter {
            override fun isAvailable(): Boolean = true
            override fun confirm(request: PermissionRequest): Boolean {
                prompted = request
                return true
            }
        }
        val allowed = host(grants = askGrants, prompter = allow, engine = engine, audit = audit)
        assertEquals("200", (dataOf(allowed.request("""{"url":"http://localhost/x"}"""))["status"] as JsonPrimitive).content)
        assertEquals(PermissionRequest.Network("sample.plugin", "localhost"), prompted)
        assertEquals("ask_allowed", audit.recent(1).single().decision)

        // Foreground deny -> permission_denied + user_denied audit.
        val deny = object : PermissionPrompter {
            override fun isAvailable(): Boolean = true
            override fun confirm(request: PermissionRequest): Boolean = false
        }
        val denied = host(grants = askGrants, prompter = deny, engine = engine, audit = audit)
        assertEquals("permission_denied", errorOf(denied.request("""{"url":"http://localhost/x"}""")).first)
        assertEquals("user_denied", audit.recent(1).single().detail)
    }

    @Test
    fun mostStrictMatchingPatternWins() {
        val m = manifest("""["*.example.test","api.example.test"]""")
        val grants: () -> PluginGrants = { PluginGrants(network = mapOf("*.example.test" to GrantMode.ALLOW, "api.example.test" to GrantMode.DENY)) }
        var called = false
        val engine = fakeEngine { _, _, _ -> called = true; HttpResponseData(200, emptyMap(), ByteArray(0)) }
        val h = host(m = m, grants = grants, engine = engine, resolver = loopbackResolver())
        assertEquals("permission_denied", errorOf(h.request("""{"url":"http://api.example.test/"}""")).first)
        assertFalse(called)
        // Sibling host still allowed by the wildcard.
        assertEquals("200", (dataOf(h.request("""{"url":"http://cdn.example.test/"}"""))["status"] as JsonPrimitive).content)
        assertTrue(called)
    }

    @Test
    fun followsRedirectsManuallyRechecksEachHopAndRewritesPost() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://api.example.test:${server.port}/step2"))
            server.enqueue(MockResponse().setResponseCode(200).setBody("final"))
            val audit = PluginAuditLog(tmp.root)
            val h = host(
                policy = HttpPolicy(allowPrivateNetwork = true),
                resolver = loopbackResolver(),
                audit = audit,
            )
            val data = dataOf(h.request("""{"method":"POST","url":"http://localhost:${server.port}/start","headers":{"Content-Type":"text/plain"},"body":"abc"}"""))
            assertEquals("200", (data["status"] as JsonPrimitive).content)
            assertEquals("final", (data["body"] as JsonPrimitive).content)
            assertEquals("http://api.example.test:${server.port}/step2", (data["final_url"] as JsonPrimitive).content)
            val first = server.takeRequest()
            assertEquals("POST", first.method)
            val second = server.takeRequest()
            assertEquals("GET", second.method)
            assertNull(second.getHeader("Content-Type"))
            // Both the intermediate redirect hop and the final hop are audited.
            val httpAudit = audit.recent(10).filter { it.event == "http" }
            assertEquals(2, httpAudit.size)
            assertEquals("http://localhost:${server.port}/start", httpAudit.first().target)
            assertEquals("redirect=302", httpAudit.first().detail)
            assertEquals("http://api.example.test:${server.port}/step2", httpAudit.last().target)
            assertEquals("status=200", httpAudit.last().detail)
            assertTrue(httpAudit.all { it.decision == "allow" })
        }
    }

    @Test
    fun redirectToUndeclaredOrDeniedHostIsBlockedPerHop() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://evil.example.test:${server.port}/x"))
            val h = host(policy = HttpPolicy(allowPrivateNetwork = true), resolver = loopbackResolver())
            assertEquals("host_not_allowed", errorOf(h.request("""{"url":"http://localhost:${server.port}/start"}""")).first)
            assertEquals(1, server.requestCount)
        }
        // Allowed first hop, then grants are re-read for the redirect hop and deny it.
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "http://api.example.test:${server.port}/x"))
            var reads = 0
            val grants: () -> PluginGrants = {
                reads++
                if (reads == 1) PluginGrants(network = mapOf("localhost" to GrantMode.ALLOW, "api.example.test" to GrantMode.ALLOW))
                else PluginGrants(network = mapOf("localhost" to GrantMode.ALLOW, "api.example.test" to GrantMode.DENY))
            }
            val h = host(grants = grants, policy = HttpPolicy(allowPrivateNetwork = true), resolver = loopbackResolver())
            assertEquals("permission_denied", errorOf(h.request("""{"url":"http://localhost:${server.port}/start"}""")).first)
            assertTrue(reads >= 2)
            assertEquals(1, server.requestCount)
        }
        // Too many redirects is bounded by policy.maxRedirects.
        val fake = fakeEngine { _, _, _ ->
            HttpResponseData(302, mapOf("location" to "http://localhost/again"), ByteArray(0))
        }
        val h = host(engine = fake, policy = HttpPolicy(allowPrivateNetwork = true, maxRedirects = 2))
        val (code, _) = errorOf(h.request("""{"url":"http://localhost/start"}"""))
        assertEquals("too_many_redirects", code)
    }

    @Test
    fun unsupportedRedirectSchemeIsRejected() {
        val audit = PluginAuditLog(tmp.root)
        val fake = fakeEngine { _, _, _ ->
            HttpResponseData(302, mapOf("location" to "file:///etc/passwd"), ByteArray(0))
        }
        val h = host(engine = fake, policy = HttpPolicy(allowPrivateNetwork = true), audit = audit)
        assertEquals("invalid_response", errorOf(h.request("""{"url":"http://localhost/start"}""")).first)
        val entry = audit.recent(1).single()
        assertEquals("http", entry.event)
        assertEquals("allow", entry.decision)
        assertEquals("invalid_response", entry.detail)
    }

    @Test
    fun validatesRequestShapeHeadersBodyAndLimits() {
        var called = false
        val fake = fakeEngine { request, _, _ -> called = true; HttpResponseData(200, emptyMap(), if (request.method == "POST") "ok".toByteArray() else "too-big".toByteArray()) }
        val h = host(engine = fake, policy = HttpPolicy(allowPrivateNetwork = true, maxRequestHeaders = 2, maxRequestBodyBytes = 4, maxResponseBytes = 2))

        assertEquals("invalid_request", errorOf(h.request("not-json")).first)
        assertEquals("invalid_request", errorOf(h.request("[]")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"url":""}""")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"method":"DELETE","url":"http://localhost/"}""")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"method":"GET","url":"http://localhost/","body":"x"}""")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"url":"http://localhost/","headers":{"Host":"evil"}}""")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"url":"http://localhost/","headers":{"A":"1","B":"2","C":"3"}}""")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"url":"http://localhost/","headers":{"Bad Name":"1"}}""")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"url":"http://localhost/","headers":{"X":"${"v".repeat(4097)}"}}""")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"url":"http://localhost/","headers":{"X":"a\nb"}}""")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"method":"POST","url":"http://localhost/","body":"12345"}""")).first)
        assertFalse(called)

        // Response bigger than maxResponseBytes is rejected after transport.
        assertEquals("response_too_large", errorOf(h.request("""{"url":"http://localhost/"}""")).first)
        assertTrue(called)
        // POST body up to the limit succeeds.
        called = false
        val ok = dataOf(h.request("""{"method":"POST","url":"http://localhost/","body":"1234"}"""))
        assertEquals("200", (ok["status"] as JsonPrimitive).content)
    }

    @Test
    fun mapsTransportTimeoutAndHttpErrorsToEnvelopesAndAudits() {
        val audit = PluginAuditLog(tmp.root)
        val timeout = fakeEngine { _, _, _ -> throw HostHttpException("timeout", "请求超时：test") }
        val h1 = host(engine = timeout, policy = HttpPolicy(allowPrivateNetwork = true), audit = audit)
        assertEquals("timeout", errorOf(h1.request("""{"url":"http://localhost/x"}""")).first)
        assertEquals("timeout", audit.recent(1).single().detail)

        val boom = fakeEngine { _, _, _ -> throw java.io.IOException("boom") }
        val h2 = host(engine = boom, policy = HttpPolicy(allowPrivateNetwork = true), audit = audit)
        assertEquals("http_error", errorOf(h2.request("""{"url":"http://localhost/x"}""")).first)
        assertEquals("http_error", audit.recent(1).single().detail)

        val unknown = host(
            policy = HttpPolicy(allowPrivateNetwork = true),
            resolver = { throw java.net.UnknownHostException("no dns") },
            audit = audit,
        )
        assertEquals("http_error", errorOf(unknown.request("""{"url":"http://localhost/x"}""")).first)
    }

    @Test
    fun totalTimeoutDeadlineIsEnforced() {
        var now = 0L
        val engine = fakeEngine { _, _, _ -> HttpResponseData(200, emptyMap(), ByteArray(0)) }
        val h = PluginHttpHostImpl(
            pluginId = "sample.plugin",
            manifest = manifest(),
            grantsLoader = { PluginGrants(network = mapOf("localhost" to GrantMode.ALLOW)) },
            prompter = PermissionPrompter.NON_INTERACTIVE,
            audit = PluginAuditLog(tmp.root),
            policy = HttpPolicy(allowPrivateNetwork = true, totalTimeoutMs = 100),
            engine = engine,
            nowMs = { now.also { now += 1000 } },
            resolver = loopbackResolver(),
        )
        assertEquals("timeout", errorOf(h.request("""{"url":"http://localhost/x"}""")).first)
        assertNotNull(h)
    }
}
