package com.janeluo.tuneunseal.online

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request

/** Options for one guarded GET request (desktop `GuardedGetOptions`). */
data class GuardedGetOptions(
    val connectTimeoutMs: Long,
    val totalTimeoutMs: Long,
    val allowPrivateNetwork: Boolean = false,
)

/** Streaming response returned by [GuardedHttpClient.get]. Close after use. */
class GuardedHttpResponse internal constructor(
    val status: Int,
    val headers: Headers,
    val finalUrl: HttpUrl,
    private val response: okhttp3.Response,
    private val client: OkHttpClient,
    private val onClose: () -> Unit,
) : Closeable {
    val contentType: String? get() = headers["Content-Type"]

    val contentLength: Long?
        get() = headers["Content-Length"]?.trim()?.toLongOrNull()

    val isSuccessful: Boolean get() = status in 200..299

    fun bodyStream(): InputStream? = response.body?.byteStream()

    override fun close() {
        try {
            response.close()
        } catch (_: Exception) {
        }
        onClose()
    }
}

/**
 * Guarded streaming HTTP GET used by host-side audio and cover transfers
 * (desktop `net_guard.rs::get` parity): manual redirects (max 5) so every hop
 * is re-validated, DNS-pinned public addresses, no proxy/cache, bounded total
 * call timeout and the app user agent.
 */
class GuardedHttpClient(
    private val userAgent: String = ONLINE_USER_AGENT,
    private val resolver: (String) -> List<InetAddress> = { host ->
        InetAddress.getAllByName(host).toList()
    },
) {

    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        options: GuardedGetOptions,
    ): GuardedHttpResponse {
        var current = parseHttpUrl(url)
        val deadlineNanos = System.nanoTime() + options.totalTimeoutMs.coerceAtLeast(0L) * 1_000_000L
        var redirects = 0
        while (true) {
            val host = current.host
            val pinned = OnlineNetGuard.resolveSafeHost(
                host,
                current.port,
                options.allowPrivateNetwork,
                resolver,
            )
            val remainingNanos = deadlineNanos - System.nanoTime()
            if (remainingNanos <= 0L) throw OnlineException("请求超时")
            val remainingMs = (remainingNanos / 1_000_000L).coerceAtLeast(1L)
            val connectMs = options.connectTimeoutMs.coerceAtLeast(1L).coerceAtMost(remainingMs)
            val literal = OnlineNetGuard.parseIpLiteral(host)
            val dns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (!hostname.equals(host, ignoreCase = true)) {
                        throw UnknownHostException("unexpected host lookup: $hostname")
                    }
                    if (pinned != null) return listOf(pinned)
                    if (literal != null) return listOf(literal)
                    return Dns.SYSTEM.lookup(hostname)
                }
            }
            val client = try {
                OkHttpClient.Builder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .retryOnConnectionFailure(false)
                    .cache(null)
                    .proxy(java.net.Proxy.NO_PROXY)
                    .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
                    .dns(dns)
                    .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
                    .readTimeout(remainingMs, TimeUnit.MILLISECONDS)
                    .writeTimeout(remainingMs, TimeUnit.MILLISECONDS)
                    .callTimeout(remainingMs, TimeUnit.MILLISECONDS)
                    .protocols(listOf(Protocol.HTTP_1_1))
                    .build()
            } catch (e: Exception) {
                throw OnlineException("创建 HTTP 客户端失败：${e.message ?: e.javaClass.simpleName}")
            }
            val builder = Request.Builder().url(current)
            if (userAgent.isNotEmpty()) builder.header("User-Agent", userAgent)
            for ((name, value) in headers) builder.addHeader(name, value)
            builder.get()
            val call = client.newCall(builder.build())
            val response = try {
                call.execute()
            } catch (e: Exception) {
                cleanup(client)
                val timedOut = e is InterruptedIOException ||
                    e is java.net.SocketTimeoutException ||
                    System.nanoTime() >= deadlineNanos
                if (timedOut) {
                    throw OnlineException("请求超时")
                }
                throw OnlineException("网络请求失败：${e.message ?: e.javaClass.simpleName}")
            }
            val status = response.code
            if (status in REDIRECT_STATUSES && response.header("Location") != null) {
                val location = response.header("Location")!!
                if (redirects >= MAX_REDIRECTS) {
                    response.close()
                    cleanup(client)
                    throw OnlineException("重定向次数超过上限（$MAX_REDIRECTS 次）")
                }
                val next = current.resolve(location)
                if (next == null) {
                    response.close()
                    cleanup(client)
                    val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:").find(location.trim())?.value
                        ?.dropLast(1)?.lowercase()
                    if (scheme != null && scheme != "http" && scheme != "https") {
                        throw OnlineException("重定向地址不是有效的 http/https URL")
                    }
                    throw OnlineException("重定向地址无效：$location")
                }
                if ((next.scheme != "http" && next.scheme != "https") || next.host.isEmpty()) {
                    response.close()
                    cleanup(client)
                    throw OnlineException("重定向地址不是有效的 http/https URL")
                }
                response.close()
                cleanup(client)
                current = next
                redirects += 1
                continue
            }
            return GuardedHttpResponse(
                status = status,
                headers = response.headers,
                finalUrl = current,
                response = response,
                client = client,
                onClose = { cleanup(client) },
            )
        }
    }

    private fun parseHttpUrl(url: String): HttpUrl {
        val parsed = url.trim().toHttpUrlOrNull()
        if (parsed == null || (parsed.scheme != "http" && parsed.scheme != "https") || parsed.host.isEmpty()) {
            throw OnlineException("地址不是有效的 http/https URL")
        }
        if (parsed.isHttps) {
            // OkHttp accepts both http and https URLs; scheme check above is authoritative.
        }
        return parsed
    }

    private fun cleanup(client: OkHttpClient) {
        try {
            client.dispatcher.executorService.shutdown()
        } catch (_: Exception) {
        }
        try {
            client.connectionPool.evictAll()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
    }
}

/** True when [value] is an absolute http/https URL with a host (desktop `is_valid_http_url`). */
fun isValidHttpUrl(value: String): Boolean {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return false
    val parsed = trimmed.toHttpUrlOrNull() ?: return false
    return (parsed.scheme == "http" || parsed.scheme == "https") && parsed.host.isNotEmpty()
}

/** Read at most [maxBytes] from [response]; exceeding the limit is an input error. */
internal fun readLimited(response: GuardedHttpResponse, maxBytes: Long): ByteArray {
    val declared = response.contentLength
    if (declared != null && declared > maxBytes) {
        throw OnlineException("内容超过大小上限（$maxBytes 字节）")
    }
    val stream: InputStream = response.bodyStream()
        ?: return ByteArray(0)
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    try {
        while (true) {
            val read = try {
                stream.read(buffer)
            } catch (e: InterruptedIOException) {
                throw OnlineException("请求超时")
            } catch (e: java.net.SocketTimeoutException) {
                throw OnlineException("请求超时")
            } catch (e: IOException) {
                throw OnlineException("读取响应失败：${e.message ?: e.javaClass.simpleName}")
            }
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw OnlineException("内容超过大小上限（$maxBytes 字节）")
            }
            out.write(buffer, 0, read)
        }
    } finally {
        try {
            stream.close()
        } catch (_: Exception) {
        }
    }
    return out.toByteArray()
}
