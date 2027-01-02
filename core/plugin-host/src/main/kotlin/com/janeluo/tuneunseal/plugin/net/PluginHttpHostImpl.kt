package com.janeluo.tuneunseal.plugin.net

import com.janeluo.tuneunseal.model.GrantMode
import com.janeluo.tuneunseal.model.PluginGrants
import com.janeluo.tuneunseal.model.PluginManifest
import com.janeluo.tuneunseal.model.effectiveNetworkGrant
import com.janeluo.tuneunseal.plugin.audit.PluginAuditLog
import com.janeluo.tuneunseal.plugin.host.PermissionPrompter
import com.janeluo.tuneunseal.plugin.host.PermissionRequest
import com.janeluo.tuneunseal.plugin.host.PluginEnvelopes
import com.janeluo.tuneunseal.plugin.runtime.PluginHttpHost
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Limits applied to every plugin HTTP request (spec §4.1). */
data class HttpPolicy(
    val connectTimeoutMs: Long = 5_000L,
    val totalTimeoutMs: Long = 15_000L,
    val maxResponseBytes: Int = 4 * 1024 * 1024,
    val maxRedirects: Int = 5,
    val maxRequestBodyBytes: Int = 1024 * 1024,
    val maxRequestHeaders: Int = 32,
    /**
     * Test-only escape hatch allowing loopback/private mock servers. Production
     * code always keeps this false, which blocks private/loopback/link-local/
     * unspecified/multicast/CGNAT addresses and pins the resolved public IP.
     */
    val allowPrivateNetwork: Boolean = false,
)

class HostHttpException(val code: String, message: String, cause: Throwable? = null) : Exception(message, cause)

data class HttpRequestData(
    val method: String,
    val url: HttpUrl,
    val headers: List<Pair<String, String>>,
    val body: ByteArray?,
    val pinnedAddresses: List<InetAddress>,
)

data class HttpResponseData(
    val status: Int,
    val headers: Map<String, String>,
    val body: ByteArray,
)

/** Single-hop transport abstraction (OkHttp in production, fake in unit tests). */
interface PluginHttpEngine {
    fun execute(request: HttpRequestData, connectTimeoutMs: Long, totalTimeoutMs: Long): HttpResponseData
}

/** OkHttp transport: manual redirects, no proxy, no cache, pinned DNS, bounded body. */
class OkHttpPluginHttpEngine : PluginHttpEngine {
    override fun execute(request: HttpRequestData, connectTimeoutMs: Long, totalTimeoutMs: Long): HttpResponseData {
        val pinnedHost = request.url.host
        val pinned = request.pinnedAddresses
        val dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                if (hostname.equals(pinnedHost, ignoreCase = true)) return pinned
                throw UnknownHostException("unexpected host lookup: $hostname")
            }
        }
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .cache(null)
            .proxy(java.net.Proxy.NO_PROXY)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .dns(dns)
            .connectTimeout(connectTimeoutMs.coerceAtLeast(1), TimeUnit.MILLISECONDS)
            .readTimeout(totalTimeoutMs.coerceAtLeast(1), TimeUnit.MILLISECONDS)
            .writeTimeout(totalTimeoutMs.coerceAtLeast(1), TimeUnit.MILLISECONDS)
            .callTimeout(totalTimeoutMs.coerceAtLeast(1), TimeUnit.MILLISECONDS)
            .protocols(listOf(Protocol.HTTP_1_1))
            .build()
        val builder = Request.Builder().url(request.url)
        for ((name, value) in request.headers) builder.addHeader(name, value)
        val contentType = request.headers.firstOrNull { it.first.equals("content-type", ignoreCase = true) }
            ?.second?.toMediaTypeOrNull()
        when (request.method) {
            "GET" -> builder.get()
            "HEAD" -> builder.head()
            "POST" -> builder.post((request.body ?: ByteArray(0)).toRequestBody(contentType))
            else -> throw HostHttpException("invalid_request", "不支持的 HTTP 方法：${request.method}")
        }
        val call = client.newCall(builder.build())
        try {
            call.execute().use { response ->
                val headers = LinkedHashMap<String, String>()
                for (name in response.headers.names()) {
                    val key = name.lowercase(Locale.ROOT)
                    val joined = response.headers.values(name).joinToString(", ")
                    headers[key] = joined
                }
                val declaredLength = response.header("Content-Length")?.toLongOrNull()
                if (declaredLength != null && declaredLength > MAX_RESPONSE_BYTES_HARD) {
                    throw HostHttpException(
                        "response_too_large",
                        "响应体超过大小上限（${MAX_RESPONSE_BYTES_HARD / (1024 * 1024)} MB）",
                    )
                }
                val bodyBytes: ByteArray = if (request.method == "HEAD") {
                    ByteArray(0)
                } else {
                    val stream = response.body?.byteStream()
                    if (stream == null) ByteArray(0) else {
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var total = 0
                        try {
                            while (true) {
                                val n = stream.read(buf)
                                if (n < 0) break
                                total += n
                                if (total > MAX_RESPONSE_BYTES_HARD) {
                                    throw HostHttpException(
                                        "response_too_large",
                                        "响应体超过大小上限（${MAX_RESPONSE_BYTES_HARD / (1024 * 1024)} MB）",
                                    )
                                }
                                out.write(buf, 0, n)
                            }
                        } finally {
                            try { stream.close() } catch (_: Exception) {}
                        }
                        out.toByteArray()
                    }
                }
                return HttpResponseData(response.code, headers, bodyBytes)
            }
        } catch (e: HostHttpException) {
            throw e
        } catch (e: InterruptedIOException) {
            throw HostHttpException("timeout", "请求超时：${e.message ?: "timeout"}", e)
        } catch (e: java.net.SocketTimeoutException) {
            throw HostHttpException("timeout", "请求超时：${e.message ?: "timeout"}", e)
        } catch (e: UnknownHostException) {
            throw HostHttpException("http_error", "无法解析主机：${e.message}", e)
        } catch (e: IOException) {
            throw HostHttpException("http_error", "网络请求失败：${e.javaClass.simpleName}: ${e.message ?: ""}", e)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    companion object {
        private const val MAX_RESPONSE_BYTES_HARD = 4 * 1024 * 1024
    }
}

/**
 * Host `http_request` implementation: request validation, per-hop allowlist +
 * persisted grant (re-read each hop), NetGuard pinning, manual redirects,
 * timeouts/size limits and audit.
 */
class PluginHttpHostImpl(
    private val pluginId: String,
    private val manifest: PluginManifest,
    private val grantsLoader: () -> PluginGrants,
    private val prompter: PermissionPrompter,
    private val audit: PluginAuditLog,
    private val policy: HttpPolicy = HttpPolicy(),
    private val engine: PluginHttpEngine = OkHttpPluginHttpEngine(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val resolver: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() },
) : PluginHttpHost {

    override fun request(requestJson: String): String {
        val parsed = try {
            parseRequest(requestJson)
        } catch (e: HostHttpException) {
            audit.append(pluginId, EVENT, "invalid", "deny", e.code)
            return PluginEnvelopes.error(e.code, e.message ?: e.code)
        }
        val deadline = nowMs() + policy.totalTimeoutMs
        var method = parsed.method
        var url = parsed.url
        var headers = parsed.headers
        var body = parsed.body
        var redirects = 0
        while (true) {
            val hopTarget = auditTarget(url)
            val grantMode = effectiveNetworkGrant(
                manifest.permissions.networkHosts,
                grantsLoader(),
                url.host,
            )
            if (grantMode == null) {
                audit.append(pluginId, EVENT, hopTarget, "deny", "host_not_allowed")
                return PluginEnvelopes.error("host_not_allowed", "目标主机 ${url.host} 不在插件网络白名单中")
            }
            var decision = "allow"
            when (grantMode) {
                GrantMode.DENY -> {
                    audit.append(pluginId, EVENT, hopTarget, "deny", "permission_denied")
                    return PluginEnvelopes.error("permission_denied", "插件 $pluginId 的网络访问已被拒绝")
                }
                GrantMode.ASK -> {
                    if (!prompter.isAvailable()) {
                        audit.append(pluginId, EVENT, hopTarget, "deny", "permission_required")
                        return PluginEnvelopes.error(
                            "permission_required",
                            "插件 $pluginId 请求访问 ${url.host}，需要在“设置 → 插件管理”中允许或每次确认",
                        )
                    }
                    val allowed = prompter.confirm(PermissionRequest.Network(pluginId, url.host))
                    if (!allowed) {
                        audit.append(pluginId, EVENT, hopTarget, "deny", "user_denied")
                        return PluginEnvelopes.error("permission_denied", "用户拒绝了插件 $pluginId 访问 ${url.host}")
                    }
                    decision = "ask_allowed"
                }
                GrantMode.ALLOW -> Unit
            }
            val addresses = try {
                NetGuardSupport.resolve(url.host, policy, resolver)
            } catch (e: HostHttpException) {
                audit.append(pluginId, EVENT, hopTarget, "deny", e.code)
                return PluginEnvelopes.error(e.code, e.message ?: e.code)
            }
            val remaining = deadline - nowMs()
            if (remaining <= 0L) {
                audit.append(pluginId, EVENT, hopTarget, decision, "timeout")
                return PluginEnvelopes.error("timeout", "请求超时（总时限 ${policy.totalTimeoutMs} 毫秒）")
            }
            val response = try {
                engine.execute(
                    HttpRequestData(method, url, headers, body, addresses),
                    minOf(policy.connectTimeoutMs, remaining).coerceAtLeast(1),
                    remaining.coerceAtLeast(1),
                )
            } catch (e: HostHttpException) {
                audit.append(pluginId, EVENT, hopTarget, decision, e.code)
                return PluginEnvelopes.error(e.code, e.message ?: e.code)
            } catch (e: Exception) {
                audit.append(pluginId, EVENT, hopTarget, decision, "http_error")
                return PluginEnvelopes.error("http_error", "网络请求失败：${e.message ?: e.javaClass.simpleName}")
            }
            if (response.body.size > policy.maxResponseBytes) {
                audit.append(pluginId, EVENT, hopTarget, decision, "response_too_large")
                return PluginEnvelopes.error(
                    "response_too_large",
                    "响应体超过大小上限（${policy.maxResponseBytes / (1024 * 1024)} MB）",
                )
            }
            val location = response.headers["location"]
            if (response.status in REDIRECT_STATUSES && !location.isNullOrBlank()) {
                if (redirects >= policy.maxRedirects) {
                    audit.append(pluginId, EVENT, hopTarget, decision, "too_many_redirects")
                    return PluginEnvelopes.error("too_many_redirects", "重定向次数超过上限（${policy.maxRedirects} 次）")
                }
                // OkHttp's HttpUrl.resolve returns null for non-http(s) or malformed
                // Location values, so there is one error code: invalid_response.
                val next = try {
                    url.resolve(location.trim())
                } catch (_: Exception) {
                    null
                } ?: run {
                    audit.append(pluginId, EVENT, hopTarget, decision, "invalid_response")
                    return PluginEnvelopes.error("invalid_response", "重定向 Location 无效：$location")
                }
                // Audit this intermediate hop before following the redirect; the
                // final hop writes its own status=NNN audit record.
                audit.append(pluginId, EVENT, hopTarget, decision, "redirect=${response.status}")
                redirects++
                when {
                    response.status == 303 -> {
                        if (method != "HEAD") {
                            method = "GET"
                            body = null
                            headers = headers.filterNot { it.first.equals("content-type", ignoreCase = true) }
                        }
                    }
                    response.status == 301 || response.status == 302 -> {
                        if (method == "POST") {
                            method = "GET"
                            body = null
                            headers = headers.filterNot { it.first.equals("content-type", ignoreCase = true) }
                        }
                    }
                    else -> Unit // 307/308 keep method and body
                }
                url = next
                continue
            }
            audit.append(pluginId, EVENT, hopTarget, decision, "status=${response.status}")
            return PluginEnvelopes.success(
                buildJsonObject {
                    put("status", response.status)
                    put(
                        "headers",
                        buildJsonObject {
                            for ((k, v) in response.headers) put(k, v)
                        },
                    )
                    put("body", String(response.body, Charsets.UTF_8))
                    put("final_url", url.toString())
                },
            )
        }
    }

    private fun parseRequest(requestJson: String): ParsedHttpRequest {
        val root = try {
            Json.parseToJsonElement(requestJson)
        } catch (_: Exception) {
            throw HostHttpException("invalid_request", "http_request 请求不是有效的 JSON")
        }
        val obj = root as? JsonObject
            ?: throw HostHttpException("invalid_request", "http_request 请求必须是 JSON 对象")
        val methodRaw = (obj["method"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let {
            if (!it.isString) throw HostHttpException("invalid_request", "http_request.method 必须是字符串")
            it.content
        } ?: "GET"
        val method = methodRaw.trim().uppercase(Locale.ROOT)
        if (method !in setOf("GET", "POST", "HEAD")) {
            throw HostHttpException("invalid_request", "不支持的 HTTP 方法：$methodRaw（仅支持 GET、POST、HEAD）")
        }
        val urlRaw = (obj["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw HostHttpException("invalid_request", "http_request.url 必须是非空字符串")
        if (urlRaw.isBlank() || urlRaw.length > 8192) {
            throw HostHttpException("invalid_request", "http_request.url 无效或过长")
        }
        val uri = try {
            URI(urlRaw)
        } catch (_: Exception) {
            throw HostHttpException("invalid_request", "http_request.url 格式无效")
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme == null) throw HostHttpException("invalid_request", "http_request.url 必须是绝对地址")
        if (scheme != "http" && scheme != "https") {
            throw HostHttpException("unsupported_scheme", "不支持的 URL 协议：$scheme（仅支持 http/https）")
        }
        if (uri.userInfo != null) throw HostHttpException("invalid_request", "http_request.url 不能包含用户信息")
        if (uri.host.isNullOrBlank()) throw HostHttpException("invalid_request", "http_request.url 缺少主机名")
        val httpUrl = urlRaw.toHttpUrlOrNull()
            ?: throw HostHttpException("invalid_request", "http_request.url 格式无效")

        val headers = ArrayList<Pair<String, String>>()
        obj["headers"]?.takeIf { it !is JsonNull }?.let { headersEl ->
            val ho = headersEl as? JsonObject
                ?: throw HostHttpException("invalid_request", "http_request.headers 必须是对象")
            if (ho.size > policy.maxRequestHeaders) {
                throw HostHttpException("invalid_request", "请求头数量超过上限（${policy.maxRequestHeaders} 项）")
            }
            for ((name, valueEl) in ho) {
                if (name.isEmpty() || name.length > 64 || !isHttpToken(name)) {
                    throw HostHttpException("invalid_request", "请求头名称无效：$name")
                }
                val lower = name.lowercase(Locale.ROOT)
                if (lower in FORBIDDEN_HEADERS) {
                    throw HostHttpException("invalid_request", "禁止设置请求头：$name")
                }
                val vp = valueEl as? JsonPrimitive
                if (vp == null || !vp.isString) {
                    throw HostHttpException("invalid_request", "请求头 $name 的值必须是字符串")
                }
                val value = vp.content
                if (value.toByteArray(Charsets.UTF_8).size > 4096) {
                    throw HostHttpException("invalid_request", "请求头 $name 的值过长（最多 4096 字节）")
                }
                if (value.any { it == '\r' || it == '\n' || it == '\u0000' }) {
                    throw HostHttpException("invalid_request", "请求头 $name 的值包含非法字符")
                }
                headers.add(name to value)
            }
        }
        val bodyEl = obj["body"]?.takeIf { it !is JsonNull }
        val body: ByteArray? = if (bodyEl != null) {
            if (method != "POST") {
                throw HostHttpException("invalid_request", "$method 请求不能包含请求体")
            }
            val bp = bodyEl as? JsonPrimitive
            if (bp == null || !bp.isString) {
                throw HostHttpException("invalid_request", "http_request.body 必须是字符串")
            }
            val bytes = bp.content.toByteArray(Charsets.UTF_8)
            if (bytes.size > policy.maxRequestBodyBytes) {
                throw HostHttpException(
                    "invalid_request",
                    "请求体超过大小上限（${policy.maxRequestBodyBytes} 字节）",
                )
            }
            bytes
        } else null
        return ParsedHttpRequest(method, httpUrl, headers, body)
    }

    private fun auditTarget(url: HttpUrl): String {
        val portPart = if ((url.scheme == "http" && url.port == 80) || (url.scheme == "https" && url.port == 443)) ""
        else ":${url.port}"
        return "${url.scheme}://${url.host}$portPart${url.encodedPath}"
    }

    private data class ParsedHttpRequest(
        val method: String,
        val url: HttpUrl,
        val headers: List<Pair<String, String>>,
        val body: ByteArray?,
    )

    companion object {
        const val EVENT = "http"
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        private val FORBIDDEN_HEADERS = setOf(
            "host", "content-length", "connection", "transfer-encoding", "upgrade",
            "proxy-connection", "keep-alive", "te", "trailer",
        )
        private val TOKEN_REGEX = Regex("""^[!#$%&'*+\-.^_`|~0-9A-Za-z]+$""")
        fun isHttpToken(name: String): Boolean = TOKEN_REGEX.matches(name)
    }
}

/** DNS resolution + private-network validation + pinned address list. */
object NetGuardSupport {
    fun resolve(
        host: String,
        policy: HttpPolicy,
        resolver: (String) -> List<InetAddress>,
    ): List<InetAddress> {
        val cleanHost = host.removePrefix("[").removeSuffix("]")
        if (!policy.allowPrivateNetwork && NetGuard.isBlockedHostName(cleanHost)) {
            throw HostHttpException("blocked_address", "禁止访问本地或回环地址：$cleanHost")
        }
        val addresses = try {
            resolver(cleanHost)
        } catch (e: UnknownHostException) {
            throw HostHttpException("http_error", "无法解析主机：$cleanHost", e)
        } catch (e: Exception) {
            throw HostHttpException("http_error", "无法解析主机：$cleanHost：${e.message ?: e.javaClass.simpleName}", e)
        }
        if (addresses.isEmpty()) throw HostHttpException("http_error", "无法解析主机：$cleanHost")
        if (!policy.allowPrivateNetwork) {
            for (addr in addresses) {
                if (NetGuard.isBlockedAddress(addr)) {
                    throw HostHttpException(
                        "blocked_address",
                        "目标主机 $cleanHost 解析到回环/私有/保留网络地址（${addr.hostAddress}），已阻止",
                    )
                }
            }
        }
        return addresses
    }
}
