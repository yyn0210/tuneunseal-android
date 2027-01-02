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

/** Host-side policy port for `tuneunseal.config_get`. */
fun interface PluginConfigHost {
    /** Returns the JSON envelope for the effective non-secret config + secret key names. */
    fun get(): String
}

/** Host-side policy port for `tuneunseal.secret_get`. */
fun interface PluginSecretHost {
    /** Returns the JSON envelope for a `{"key": "..."}` request. */
    fun get(requestJson: String): String
}

/** Host-side policy port for `tuneunseal.file_request`. */
fun interface PluginFileHost {
    /** Returns the JSON envelope for a read/write/list request. */
    fun request(requestJson: String): String
}

/** Identity of one plugin invocation, used to resolve per-plugin host bindings. */
data class PluginInvocation(
    val pluginId: String,
    val method: String,
    val paramsJson: String,
    /** False for non-interactive paths such as the debug CLI: `ask` never prompts. */
    val interactive: Boolean = true,
)

/** Resolves host ports bound to the plugin being invoked (M4 manager hook). */
fun interface PluginHostResolver {
    fun resolve(invocation: PluginInvocation): PluginHostPorts
}

/** Offline `config_get` stub: empty config, no secret keys. */
object EmptyPluginConfigHost : PluginConfigHost {
    const val ENVELOPE: String = """{"ok":true,"data":{"config":{},"secret_keys":[]}}"""
    override fun get(): String = ENVELOPE
}

/** Fail-closed `secret_get` stub (M0 spike default). */
object DeniedPluginSecretHost : PluginSecretHost {
    const val ENVELOPE: String =
        """{"ok":false,"error":{"code":"permission_denied","message":"宿主未接入密钥存储"}}"""
    override fun get(requestJson: String): String = ENVELOPE
}

/** Fail-closed `file_request` stub (M0 spike default). */
object DeniedPluginFileHost : PluginFileHost {
    const val ENVELOPE: String =
        """{"ok":false,"error":{"code":"permission_denied","message":"宿主未接入文件授权"}}"""
    override fun request(requestJson: String): String = ENVELOPE
}

/**
 * Host function implementations injected into the runtime. The default
 * ports keep the M0 spike offline; M4's `PluginManager` installs a
 * [resolver] that binds per-plugin HTTP/config/secret/file implementations.
 */
data class PluginHostPorts(
    val http: PluginHttpHost = OfflinePluginHttpHost,
    val config: PluginConfigHost = EmptyPluginConfigHost,
    val secret: PluginSecretHost = DeniedPluginSecretHost,
    val file: PluginFileHost = DeniedPluginFileHost,
    val resolver: PluginHostResolver? = null,
)
