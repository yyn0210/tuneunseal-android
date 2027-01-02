package com.janeluo.tuneunseal.feature.plugins

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import com.janeluo.tuneunseal.plugin.host.PermissionRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Renders the foreground permission dialog when a plugin triggers an `ask` grant. */
@Composable
fun PluginPermissionPromptHost(controller: PluginPermissionPromptController) {
    val pending by controller.pending.collectAsState()
    val alwaysFailed by controller.alwaysAllowFailed.collectAsState()
    val scope = rememberCoroutineScope()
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
            androidx.compose.foundation.layout.Column {
                Text(
                    stringResource(
                        R.string.plugins_perm_dialog_message,
                        prompt.request.pluginId,
                        summary,
                    ),
                )
                if (alwaysFailed) {
                    Text(
                        stringResource(R.string.plugins_perm_always_failed),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { controller.respond(true, always = false) }) {
                Text(stringResource(R.string.plugins_perm_allow))
            }
        },
        dismissButton = {
            androidx.compose.foundation.layout.Row {
                if (prompt.canAlwaysAllow) {
                    TextButton(
                        onClick = {
                            // Persisting a grant writes to disk; run off the main thread,
                            // then let the controller close the dialog or surface failure.
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    controller.respond(true, always = true)
                                }
                            }
                        },
                    ) {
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
