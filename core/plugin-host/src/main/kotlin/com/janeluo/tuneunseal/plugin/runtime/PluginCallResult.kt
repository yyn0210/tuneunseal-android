package com.janeluo.tuneunseal.plugin.runtime

/** Error envelope returned by a plugin: `{"ok":false,"error":{"code":..,"message":..}}`. */
data class PluginError(
    val code: String,
    val message: String,
)

/** Diagnostic counters for one `tuneunseal_call` invocation. */
data class PluginCallStats(
    val totalNanos: Long = 0,
    val instanceBuildNanos: Long = 0,
    val guestCallNanos: Long = 0,
    val peakMemoryPages: Int = 0,
    val httpRequestCount: Int = 0,
    val hostCallCount: Int = 0,
)

/** Parsed `tuneunseal_call` response plus host-side diagnostics. */
data class PluginCallResponse(
    val ok: Boolean,
    val dataJson: String?,
    val error: PluginError?,
    val logs: List<String>,
    val stats: PluginCallStats,
)

/** Classification of runtime failures (never used for plugin-returned error envelopes). */
enum class PluginFailureKind {
    INVALID_INPUT,
    INVALID_MODULE,
    INSTANTIATE_FAILED,
    ABI_VIOLATION,
    ENVELOPE_INVALID,
    TIMEOUT,
    INTERRUPTED,
    TRAP,
    INTERNAL,
}

/**
 * A host-side plugin runtime failure. [message] is a readable message intended
 * for logs and UI (Chinese, with the English mechanism name for searchability).
 */
class PluginCallException(
    val kind: PluginFailureKind,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
