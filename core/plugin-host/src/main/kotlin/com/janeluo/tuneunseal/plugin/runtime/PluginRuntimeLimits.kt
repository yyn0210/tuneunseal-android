package com.janeluo.tuneunseal.plugin.runtime

/**
 * Resource limits for a single plugin invocation.
 *
 * Defaults mirror the desktop Wasmtime runtime (`RuntimeLimits::default`):
 * 30 s wall-clock timeout, 64 MiB linear memory, 4 MiB request, 8 MiB result,
 * 200 log entries / 32 KiB logs. The host-function payload caps mirror
 * `docs/plugin-spec.md` §3.1.
 */
data class PluginRuntimeLimits(
    val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    val memoryLimitBytes: Long = DEFAULT_MEMORY_LIMIT_BYTES,
    val maxRequestBytes: Int = DEFAULT_MAX_REQUEST_BYTES,
    val maxResultBytes: Int = DEFAULT_MAX_RESULT_BYTES,
    val maxLogEntries: Int = DEFAULT_MAX_LOG_ENTRIES,
    val maxLogBytes: Int = DEFAULT_MAX_LOG_BYTES,
    val maxLogMessageBytes: Int = DEFAULT_MAX_LOG_MESSAGE_BYTES,
    val maxHttpRequestJsonBytes: Int = DEFAULT_MAX_HTTP_REQUEST_JSON_BYTES,
    val maxConfigJsonBytes: Int = DEFAULT_MAX_CONFIG_JSON_BYTES,
    val maxSecretRequestJsonBytes: Int = DEFAULT_MAX_SECRET_REQUEST_JSON_BYTES,
    val maxFileRequestJsonBytes: Int = DEFAULT_MAX_FILE_REQUEST_JSON_BYTES,
    val maxHostResultBytes: Int = DEFAULT_MAX_HOST_RESULT_BYTES,
) {
    init {
        require(timeoutMillis > 0) { "timeoutMillis must be positive" }
        require(memoryLimitBytes >= PAGE_SIZE) { "memoryLimitBytes must be at least one WASM page" }
        require(memoryLimitBytes % PAGE_SIZE == 0L) { "memoryLimitBytes must be a multiple of 64 KiB" }
        require(memoryLimitBytes / PAGE_SIZE <= Int.MAX_VALUE) { "memoryLimitBytes too large" }
        require(maxRequestBytes > 0 && maxResultBytes > 0 && maxLogEntries > 0 && maxLogBytes > 0)
        require(maxLogMessageBytes > 0) { "maxLogMessageBytes must be positive" }
    }

    val memoryLimitPages: Int get() = (memoryLimitBytes / PAGE_SIZE).toInt()
    val memoryLimitMiB: Long get() = memoryLimitBytes / (1024L * 1024L)

    companion object {
        const val PAGE_SIZE: Long = 65_536L

        const val DEFAULT_TIMEOUT_MILLIS: Long = 30_000L
        const val DEFAULT_MEMORY_LIMIT_BYTES: Long = 64L * 1024L * 1024L
        const val DEFAULT_MAX_REQUEST_BYTES: Int = 4 * 1024 * 1024
        const val DEFAULT_MAX_RESULT_BYTES: Int = 8 * 1024 * 1024
        const val DEFAULT_MAX_LOG_ENTRIES: Int = 200
        const val DEFAULT_MAX_LOG_BYTES: Int = 32 * 1024
        const val DEFAULT_MAX_LOG_MESSAGE_BYTES: Int = 4096
        const val DEFAULT_MAX_HTTP_REQUEST_JSON_BYTES: Int = 256 * 1024
        const val DEFAULT_MAX_CONFIG_JSON_BYTES: Int = 16 * 1024
        const val DEFAULT_MAX_SECRET_REQUEST_JSON_BYTES: Int = 8 * 1024
        const val DEFAULT_MAX_FILE_REQUEST_JSON_BYTES: Int = 24 * 1024 * 1024
        const val DEFAULT_MAX_HOST_RESULT_BYTES: Int = 32 * 1024 * 1024
    }
}
