package com.janeluo.tuneunseal.plugin.runtime

/**
 * Host-side policy port for `tuneunseal.http_request`.
 *
 * M0 only wires the offline stub used by the Chicory spike; M4 replaces it
 * with the OkHttp + NetGuard implementation (permission re-read, redirects,
 * private-network blocking, audit).
 */
fun interface PluginHttpHost {
    /** Returns a JSON envelope for the request JSON read from guest memory. */
    fun request(requestJson: String): String
}

/** Fixed offline HTTP stub used by the M0 spike: never opens a socket. */
object OfflinePluginHttpHost : PluginHttpHost {
    const val ENVELOPE: String =
        """{"ok":false,"error":{"code":"host_offline","message":"host stub: network disabled"}}"""

    override fun request(requestJson: String): String = ENVELOPE
}

/**
 * Host function implementations injected into the runtime. The remaining
 * host functions (`log`, `config_get`, `secret_get`, `file_request`) are
 * stubbed inside the runtime with spec-compatible limits and error envelopes
 * until their storage/permission backends land in M4.
 */
data class PluginHostPorts(
    val http: PluginHttpHost = OfflinePluginHttpHost,
)
