package com.janeluo.tuneunseal.feature.plugins

import com.janeluo.tuneunseal.plugin.host.PermissionPrompter
import com.janeluo.tuneunseal.plugin.host.PermissionRequest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** State of one foreground permission prompt. */
data class PendingPermissionPrompt(
    val request: PermissionRequest,
    val canAlwaysAllow: Boolean,
    internal val latch: CountDownLatch,
    internal val result: AtomicReference<Boolean>,
)

/**
 * D-ASK implementation:
 * - foreground Activity available -> show a Compose dialog; "allow once" returns
 *   true for this request only, "always allow" persists an `allow` grant via
 *   [onAlwaysAllow] (only offered when [canPersistAlways] is true);
 * - no foreground Activity (background/CLI) -> `isAvailable()` is false and the
 *   host resolves `ask` to `permission_required` with a deny audit record.
 *
 * The prompt times out after [promptTimeoutMillis] (default 25 s, shorter than
 * the default 30 s plugin-call timeout) and resolves as denied; the pending
 * dialog state is cleared on timeout, backgrounding, or plugin-side completion.
 */
class PluginPermissionPromptController(
    private val canPersistAlways: (PermissionRequest) -> Boolean = { false },
    private val onAlwaysAllow: (PermissionRequest) -> Boolean = { false },
    private val promptTimeoutMillis: Long = DEFAULT_PROMPT_TIMEOUT_MILLIS,
) : PermissionPrompter {
    init {
        require(promptTimeoutMillis > 0) { "promptTimeoutMillis must be positive" }
    }

    @Volatile
    var foregroundAvailable: Boolean = false

    private val seq = AtomicLong(0)
    private val _pending = MutableStateFlow<PendingPermissionPrompt?>(null)
    val pending: StateFlow<PendingPermissionPrompt?> = _pending

    private val _alwaysAllowFailed = MutableStateFlow(false)
    /** True when the last "always allow" attempt could not persist the grant (dialog stays open). */
    val alwaysAllowFailed: StateFlow<Boolean> = _alwaysAllowFailed

    override fun isAvailable(): Boolean = foregroundAvailable

    override fun confirm(request: PermissionRequest): Boolean {
        if (!foregroundAvailable) return false
        val latch = CountDownLatch(1)
        val result = AtomicReference(false)
        val persistable = runCatching { canPersistAlways(request) }.getOrDefault(false)
        val prompt = PendingPermissionPrompt(request, persistable, latch, result)
        _alwaysAllowFailed.value = false
        _pending.value = prompt
        return try {
            val completed = latch.await(promptTimeoutMillis, TimeUnit.MILLISECONDS)
            completed && result.get()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } finally {
            if (_pending.value === prompt) _pending.value = null
            _alwaysAllowFailed.value = false
        }
    }

    /**
     * Resolve the current prompt from the UI.
     *
     * For "always allow", the grant must actually persist: if persistence fails,
     * the dialog stays open, [alwaysAllowFailed] becomes true, and the current
     * request is neither allowed nor closed. Permission persistence may perform
     * disk I/O, so callers should invoke this off the main thread for `always`.
     */
    fun respond(allow: Boolean, always: Boolean = false) {
        val prompt = _pending.value ?: return
        if (allow && always) {
            if (!prompt.canAlwaysAllow) {
                _alwaysAllowFailed.value = true
                return
            }
            val persisted = runCatching { onAlwaysAllow(prompt.request) }.getOrDefault(false)
            if (!persisted) {
                _alwaysAllowFailed.value = true
                return
            }
        }
        prompt.result.set(allow)
        prompt.latch.countDown()
        _pending.value = null
        _alwaysAllowFailed.value = false
    }

    /** Resolve any pending prompt as denied (e.g. app moved to background). */
    fun cancelPending() {
        val prompt = _pending.value ?: return
        prompt.result.set(false)
        prompt.latch.countDown()
        _pending.value = null
        _alwaysAllowFailed.value = false
    }

    companion object {
        /** Prompt timeout; kept below the default 30 s plugin-call timeout. */
        const val DEFAULT_PROMPT_TIMEOUT_MILLIS: Long = 25_000L
    }
}
