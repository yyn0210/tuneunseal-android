package com.janeluo.tuneunseal.feature.plugins

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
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
 *   [onAlwaysAllow] (only offered when persistable);
 * - no foreground Activity (background/CLI) -> `isAvailable()` is false and the
 *   host resolves `ask` to `permission_required` with a deny audit record.
 */
class PluginPermissionPromptController(
    private val canPersistAlways: (PermissionRequest) -> Boolean = { false },
    private val onAlwaysAllow: (PermissionRequest) -> Boolean = { false },
) : PermissionPrompter {
    @Volatile
    var foregroundAvailable: Boolean = false

    private val seq = AtomicLong(0)
    private val _pending = MutableStateFlow<PendingPermissionPrompt?>(null)
    val pending: StateFlow<PendingPermissionPrompt?> = _pending

    override fun isAvailable(): Boolean = foregroundAvailable

    override fun confirm(request: PermissionRequest): Boolean {
        if (!foregroundAvailable) return false
        val latch = CountDownLatch(1)
        val result = AtomicReference(false)
        val prompt = PendingPermissionPrompt(request, canPersistAlways(request), latch, result)
        _pending.value = prompt
        return try {
            val completed = latch.await(PROMPT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            completed && result.get()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } finally {
            if (_pending.value === prompt) _pending.value = null
        }
    }

    /** Resolve the current prompt from the UI. */
    fun respond(allow: Boolean, always: Boolean = false) {
        val prompt = _pending.value ?: return
        var effectiveAllow = allow
        if (allow && always && prompt.canAlwaysAllow) {
            // Persisting the grant is best-effort; a failed persist does not block this one-shot allow.
            runCatching { onAlwaysAllow(prompt.request) }
        }
        prompt.result.set(effectiveAllow)
        prompt.latch.countDown()
        _pending.value = null
    }

    /** Resolve any pending prompt as denied (e.g. app moved to background). */
    fun cancelPending() {
        val prompt = _pending.value ?: return
        prompt.result.set(false)
        prompt.latch.countDown()
        _pending.value = null
    }

    companion object {
        private const val PROMPT_TIMEOUT_SECONDS = 60L
    }
}

/** Renders the foreground permission dialog when a plugin triggers an `ask` grant. */
@Composable
fun PluginPermissionPromptHost(controller: PluginPermissionPromptController) {
    val pending by controller.pending.collectAsState()
    val prompt = pending ?: return
    val summary = when (val request = prompt.request) {
        is PermissionRequest.Network -> stringResource(R.string.plugins_perm_summary_network, request.host)
        is PermissionRequest.FileRead -> stringResource(R.string.plugins_perm_summary_file_read, request.path)
        is PermissionRequest.FileWrite -> stringResource(R.string.plugins_perm_summary_file_write, request.path)
    }
    AlertDialog(
        onDismissRequest = { controller.respond(false) },
        title = { Text(stringResource(R.string.plugins_perm_dialog_title)) },
        text = {
            Text(
                stringResource(
                    R.string.plugins_perm_dialog_message,
                    prompt.request.pluginId,
                    summary,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = { controller.respond(true, always = false) }) {
                Text(stringResource(R.string.plugins_perm_allow))
            }
        },
        dismissButton = {
            androidx.compose.foundation.layout.Row {
                if (prompt.canAlwaysAllow) {
                    TextButton(onClick = { controller.respond(true, always = true) }) {
                        Text(stringResource(R.string.plugins_perm_always))
                    }
                }
                TextButton(onClick = { controller.respond(false) }) {
                    Text(stringResource(R.string.plugins_perm_deny))
                }
            }
        },
    )
}
