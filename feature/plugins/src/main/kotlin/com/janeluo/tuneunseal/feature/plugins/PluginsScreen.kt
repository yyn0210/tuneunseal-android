package com.janeluo.tuneunseal.feature.plugins

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.designsystem.component.CenteredContent
import com.janeluo.tuneunseal.designsystem.component.ConfirmDialog
import com.janeluo.tuneunseal.designsystem.component.EmptyState
import com.janeluo.tuneunseal.designsystem.component.ErrorBanner
import com.janeluo.tuneunseal.designsystem.component.InfoBanner
import com.janeluo.tuneunseal.designsystem.component.SettingsSection
import com.janeluo.tuneunseal.designsystem.component.pageHorizontalPadding
import com.janeluo.tuneunseal.model.CAPABILITY_CLI
import com.janeluo.tuneunseal.model.CAPABILITY_ONLINE_SEARCH
import com.janeluo.tuneunseal.model.CAPABILITY_UI
import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.FileGrant
import com.janeluo.tuneunseal.model.GrantMode
import com.janeluo.tuneunseal.model.PluginGrants
import com.janeluo.tuneunseal.model.PluginManifest
import com.janeluo.tuneunseal.model.UiConfigField
import com.janeluo.tuneunseal.model.UiPlacement
import com.janeluo.tuneunseal.plugin.host.InstalledPlugin
import com.janeluo.tuneunseal.plugin.host.PluginManager
import com.janeluo.tuneunseal.plugin.net.HttpPolicy
import com.janeluo.tuneunseal.plugin.pkg.ParsedPackage
import com.janeluo.tuneunseal.plugin.runtime.PluginCallResponse
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private data class PendingInstall(
    val bytes: ByteArray,
    val fileName: String,
    val parsed: ParsedPackage,
    val existingVersion: String?,
)

private data class ActionResultState(
    val actionLabel: String,
    val ok: Boolean,
    val body: String,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val logs: List<String> = emptyList(),
    val fatal: String? = null,
)

/** M4 plugin management page: install wizard, list, permissions, config, actions, audit. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsScreen(
    manager: PluginManager,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onPluginsChanged: () -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val pagePadding = pageHorizontalPadding()
    var refresh by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var plugins by remember { mutableStateOf<List<InstalledPlugin>?>(null) }
    var audit by remember {
        mutableStateOf<List<com.janeluo.tuneunseal.plugin.audit.PluginAuditEntryView>>(emptyList())
    }
    var pendingInstall by remember { mutableStateOf<PendingInstall?>(null) }
    var uninstallTarget by remember { mutableStateOf<InstalledPlugin?>(null) }
    var uninstallSecondConfirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    BackHandler(onBack = onBack)

    LaunchedEffect(refresh) {
        val result = withContext(Dispatchers.IO) {
            runCatching { manager.scan() to manager.recentAudit(60) }
        }
        result.onSuccess { (scanned, recent) ->
            plugins = scanned
            audit = recent
            scanError = null
        }.onFailure { e ->
            plugins = emptyList()
            scanError = e.message ?: e.javaClass.simpleName
        }
    }

    val pickPackage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val appContext = context.applicationContext
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = readBounded(appContext, uri, 64L * 1024L * 1024L)
                    val fileName = displayName(appContext, uri) ?: "package.tupkg"
                    val parsed = manager.previewPackage(bytes, fileName)
                    val existing = manager.scan().firstOrNull { it.id == parsed.manifest.id }
                    PendingInstall(bytes, fileName, parsed, existing?.version)
                }
            }
            result.onSuccess { pendingInstall = it }.onFailure { e ->
                message = resources.getString(R.string.plugins_install_failed, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    pendingInstall?.let { pending ->
        InstallPreviewDialog(
            manager = manager,
            pending = pending,
            onDismiss = { pendingInstall = null },
            onInstalled = { manifest ->
                pendingInstall = null
                message = resources.getString(R.string.plugins_install_success, "${manifest.name} ${manifest.version}")
                refresh++
                onPluginsChanged()
            },
            onError = { err -> message = resources.getString(R.string.plugins_install_failed, err) },
        )
    }

    uninstallTarget?.let { target ->
        val name = target.manifest?.name ?: target.name
        if (!uninstallSecondConfirm) {
            ConfirmDialog(
                title = stringResource(R.string.plugins_uninstall_confirm_title),
                message = stringResource(R.string.plugins_uninstall_confirm_message, name),
                confirmLabel = stringResource(R.string.plugins_uninstall),
                dismissLabel = stringResource(R.string.plugins_install_cancel),
                onConfirm = { uninstallSecondConfirm = true },
                onDismiss = { uninstallTarget = null },
            )
        } else {
            ConfirmDialog(
                title = stringResource(R.string.plugins_uninstall_confirm_again_title),
                message = stringResource(R.string.plugins_uninstall_confirm_again_message, name),
                confirmLabel = stringResource(R.string.plugins_uninstall),
                dismissLabel = stringResource(R.string.plugins_install_cancel),
                onConfirm = {
                    val dirName = target.directoryName
                    val displayName = name
                    uninstallSecondConfirm = false
                    uninstallTarget = null
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { manager.uninstall(dirName) }
                        }
                        result.onSuccess {
                            message = resources.getString(R.string.plugins_uninstall_done, displayName)
                            refresh++
                            onPluginsChanged()
                        }.onFailure { e ->
                            message = e.message ?: e.javaClass.simpleName
                        }
                    }
                },
                onDismiss = {
                    uninstallSecondConfirm = false
                    uninstallTarget = null
                },
            )
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.plugins_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.plugins_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { innerPadding ->
        CenteredContent(modifier = Modifier.padding(innerPadding)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = pagePadding)
                    .navigationBarsPadding()
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Spacer(Modifier.height(4.dp))
                InfoBanner(message = stringResource(R.string.plugins_info_storage))
                message?.let { msg ->
                    ErrorBanner(
                        message = msg,
                        warning = true,
                        title = stringResource(R.string.plugins_title),
                        actionLabel = stringResource(R.string.plugins_action_close),
                        onAction = { message = null },
                    )
                }
                scanError?.let { err ->
                    ErrorBanner(message = stringResource(R.string.plugins_scan_failed, err))
                }
                Button(
                    onClick = { pickPackage.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.plugins_install)) }

                val pluginList = plugins
                if (pluginList == null) {
                    Text(
                        text = stringResource(R.string.plugins_loading),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (pluginList.isEmpty()) {
                    EmptyState(
                        icon = Icons.Rounded.Info,
                        title = stringResource(R.string.plugins_empty_title),
                        description = stringResource(R.string.plugins_empty_description),
                    )
                } else {
                    SettingsSection(title = stringResource(R.string.plugins_title)) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            pluginList.forEach { entry ->
                                PluginCard(
                                    manager = manager,
                                    entry = entry,
                                    revision = refresh,
                                    onChanged = {
                                        refresh++
                                        onPluginsChanged()
                                    },
                                    onMessage = { message = it },
                                    onUninstall = { uninstallTarget = it },
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                }

                PluginEntriesSection(manager = manager, refresh = refresh, onMessage = { message = it })

                SettingsSection(title = stringResource(R.string.plugins_audit_title)) {
                    if (audit.isEmpty()) {
                        Text(
                            text = stringResource(R.string.plugins_audit_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val fmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }
                            audit.forEach { e ->
                                val detail = e.detail?.let { stringResource(R.string.plugins_audit_detail, it) } ?: ""
                                Text(
                                    text = stringResource(
                                        R.string.plugins_audit_entry,
                                        fmt.format(Date(e.tsMs)),
                                        e.pluginId,
                                        e.event,
                                        e.decision,
                                        detail,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginCard(
    manager: PluginManager,
    entry: InstalledPlugin,
    revision: Int,
    onChanged: () -> Unit,
    onMessage: (String) -> Unit,
    onUninstall: (InstalledPlugin) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var expanded by remember(entry.directoryName, entry.version) { mutableStateOf(false) }
    val manifest = entry.manifest
    val none = stringResource(R.string.plugins_meta_none)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (entry.valid) entry.name else stringResource(R.string.plugins_invalid_title),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                val status = when {
                    !entry.valid -> stringResource(R.string.plugins_status_invalid)
                    entry.enabled -> stringResource(R.string.plugins_enabled)
                    else -> stringResource(R.string.plugins_disabled)
                }
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (entry.valid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
            if (entry.valid && manifest != null) {
                Switch(
                    checked = entry.enabled,
                    onCheckedChange = { checked ->
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching { manager.setEnabled(manifest.id, checked) }
                            }
                            result.onSuccess { onChanged() }
                                .onFailure { onMessage(it.message ?: it.javaClass.simpleName) }
                        }
                    },
                )
            }
        }
        Text(stringResource(R.string.plugins_meta_id, entry.id), style = MaterialTheme.typography.bodySmall)
        if (entry.version.isNotEmpty()) {
            Text(stringResource(R.string.plugins_meta_version, entry.version), style = MaterialTheme.typography.bodySmall)
        }
        if (manifest != null) {
            if (manifest.author.isNotEmpty()) {
                Text(stringResource(R.string.plugins_meta_author, manifest.author), style = MaterialTheme.typography.bodySmall)
            }
            if (manifest.description.isNotEmpty()) {
                Text(
                    stringResource(R.string.plugins_meta_description, manifest.description),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                stringResource(
                    R.string.plugins_meta_capabilities,
                    manifest.capabilities.ifEmpty { listOf(none) }.joinToString(", ") { capabilityLabel(it) },
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(
                    R.string.plugins_meta_network,
                    manifest.permissions.networkHosts.ifEmpty { listOf(none) }.joinToString(", "),
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(
                    R.string.plugins_meta_file_read,
                    manifest.permissions.fileRead.let { if (it) grantModeLabelText(manager, manifest, true, revision) else none },
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(
                    R.string.plugins_meta_file_write,
                    manifest.permissions.fileWrite.let { if (it) grantModeLabelText(manager, manifest, false, revision) else none },
                ),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        entry.invalidReason?.let { reason ->
            ErrorBanner(
                message = stringResource(R.string.plugins_invalid_reason, reason),
                warning = true,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (entry.valid && manifest != null) {
                OutlinedButton(onClick = { expanded = !expanded }) {
                    Text(stringResource(if (expanded) R.string.plugins_action_close else R.string.plugins_grants_title))
                }
            }
            OutlinedButton(onClick = { onUninstall(entry) }) {
                Text(stringResource(R.string.plugins_uninstall))
            }
        }
        if (expanded && entry.valid && manifest != null) {
            HorizontalDivider()
            if (manifest.ui?.config != null) {
                Text(
                    stringResource(R.string.plugins_config_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.semantics { heading() },
                )
                PluginConfigForm(
                    manager = manager,
                    manifest = manifest,
                    onMessage = onMessage,
                )
                HorizontalDivider()
            }
            GrantEditor(
                manager = manager,
                manifest = manifest,
                revision = revision,
                onMessage = onMessage,
                onChanged = onChanged,
            )
            val actions = manifest.ui?.page?.actions.orEmpty()
            if (actions.isNotEmpty()) {
                HorizontalDivider()
                PluginActionButtons(manager = manager, manifest = manifest, onMessage = onMessage)
            }
        }
    }
}

private fun capabilityLabel(cap: String): String = when (cap) {
    CAPABILITY_ONLINE_SEARCH -> "online-search"
    CAPABILITY_UI -> "ui"
    CAPABILITY_CLI -> "cli"
    else -> cap
}

@Composable
private fun grantModeLabelText(manager: PluginManager, manifest: PluginManifest, read: Boolean, revision: Int): String {
    val grants by produceState<PluginGrants?>(initialValue = null, manifest.id, manifest.version, revision) {
        value = withContext(Dispatchers.IO) { runCatching { manager.loadGrants(manifest) }.getOrNull() }
    }
    val mode = if (read) grants?.fileRead?.mode else grants?.fileWrite?.mode
    return grantModeLabel(mode ?: GrantMode.DENY)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GrantEditor(
    manager: PluginManager,
    manifest: PluginManifest,
    revision: Int,
    onMessage: (String) -> Unit,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var grants by remember(manifest.id, manifest.version, revision) { mutableStateOf<PluginGrants?>(null) }
    var loadError by remember(manifest.id, manifest.version, revision) { mutableStateOf<String?>(null) }
    var confirmRevoke by remember { mutableStateOf(false) }
    var pickingForWrite by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(manifest.id, manifest.version, revision) {
        val result = withContext(Dispatchers.IO) { runCatching { manager.loadGrants(manifest) } }
        result.onSuccess {
            grants = it
            loadError = null
        }.onFailure {
            loadError = it.message ?: it.javaClass.simpleName
        }
    }

    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val dir = uri.toString()
            val g = grants ?: return@rememberLauncherForActivityResult
            grants = if (pickingForWrite) {
                g.copy(fileWrite = g.fileWrite.copy(directories = (g.fileWrite.directories + dir).distinct()))
            } else {
                g.copy(fileRead = g.fileRead.copy(directories = (g.fileRead.directories + dir).distinct()))
            }
        }
    }

    val current = grants
    if (current == null) {
        Text(
            text = loadError ?: stringResource(R.string.plugins_loading),
            style = MaterialTheme.typography.bodySmall,
            color = if (loadError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    if (confirmRevoke) {
        ConfirmDialog(
            title = stringResource(R.string.plugins_grants_revoke_confirm_title),
            message = stringResource(R.string.plugins_grants_revoke_confirm_message, manifest.name),
            confirmLabel = stringResource(R.string.plugins_grants_revoke_all),
            dismissLabel = stringResource(R.string.plugins_install_cancel),
            onConfirm = {
                confirmRevoke = false
                if (!saving) {
                    saving = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { runCatching { manager.revokeAllGrants(manifest) } }
                        saving = false
                        result.onSuccess {
                            grants = it
                            onMessage(resources.getString(R.string.plugins_grants_saved))
                            onChanged()
                        }.onFailure { e ->
                            onMessage(resources.getString(R.string.plugins_grants_save_failed, e.message ?: ""))
                        }
                    }
                }
            },
            onDismiss = { confirmRevoke = false },
        )
    }

    Text(
        stringResource(R.string.plugins_grants_title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.semantics { heading() },
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (host in manifest.permissions.networkHosts) {
            val mode = current.network[host] ?: GrantMode.ALLOW
            Text(
                stringResource(R.string.plugins_grants_network_item, host, grantModeLabel(mode)),
                style = MaterialTheme.typography.bodySmall,
            )
            ModeChips(current = mode, onSelect = { newMode ->
                grants = current.copy(network = current.network + (host to newMode))
            })
        }
        if (manifest.permissions.fileRead) {
            Text(stringResource(R.string.plugins_grants_file_read), style = MaterialTheme.typography.bodySmall)
            ModeChips(current = current.fileRead.mode, onSelect = { m ->
                grants = current.copy(fileRead = current.fileRead.copy(mode = m))
            })
            DirectoryList(
                directories = current.fileRead.directories,
                onAdd = {
                    pickingForWrite = false
                    treePicker.launch(null)
                },
                onRemove = { dir ->
                    grants = current.copy(
                        fileRead = current.fileRead.copy(directories = current.fileRead.directories - dir),
                    )
                },
            )
        }
        if (manifest.permissions.fileWrite) {
            Text(stringResource(R.string.plugins_grants_file_write), style = MaterialTheme.typography.bodySmall)
            ModeChips(current = current.fileWrite.mode, onSelect = { m ->
                grants = current.copy(fileWrite = current.fileWrite.copy(mode = m))
            })
            DirectoryList(
                directories = current.fileWrite.directories,
                onAdd = {
                    pickingForWrite = true
                    treePicker.launch(null)
                },
                onRemove = { dir ->
                    grants = current.copy(
                        fileWrite = current.fileWrite.copy(directories = current.fileWrite.directories - dir),
                    )
                },
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Button(
                enabled = !saving,
                onClick = {
                    if (saving) return@Button
                    saving = true
                    val snapshot = current
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { manager.updateGrants(manifest, snapshot) }
                        }
                        saving = false
                        result.onSuccess {
                            grants = it
                            onMessage(resources.getString(R.string.plugins_grants_saved))
                            onChanged()
                        }.onFailure { e ->
                            onMessage(resources.getString(R.string.plugins_grants_save_failed, e.message ?: ""))
                        }
                    }
                },
            ) { Text(stringResource(R.string.plugins_grants_apply)) }
            OutlinedButton(enabled = !saving, onClick = { confirmRevoke = true }) {
                Text(stringResource(R.string.plugins_grants_revoke_all))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModeChips(current: GrantMode, onSelect: (GrantMode) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (mode in listOf(GrantMode.ALLOW, GrantMode.ASK, GrantMode.DENY)) {
            FilterChip(
                selected = mode == current,
                onClick = { onSelect(mode) },
                label = { Text(grantModeLabel(mode)) },
            )
        }
    }
}

@Composable
private fun DirectoryList(
    directories: List<String>,
    onAdd: () -> Unit,
    onRemove: (String) -> Unit,
) {
    if (directories.isEmpty()) {
        Text(
            stringResource(R.string.plugins_grants_no_directory),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            directories.forEach { dir ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = dir,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { onRemove(dir) }) {
                        Text(stringResource(R.string.plugins_grants_remove_directory))
                    }
                }
            }
        }
    }
    OutlinedButton(onClick = onAdd) {
        Text(stringResource(R.string.plugins_grants_add_directory))
    }
}

@Composable
private fun PluginActionButtons(
    manager: PluginManager,
    manifest: PluginManifest,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val actions = manifest.ui?.page?.actions.orEmpty()
    if (actions.isEmpty()) return
    var confirmAction by remember { mutableStateOf<com.janeluo.tuneunseal.model.UiPageAction?>(null) }
    var result by remember { mutableStateOf<ActionResultState?>(null) }
    var running by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun run(action: com.janeluo.tuneunseal.model.UiPageAction) {
        if (running) return
        running = true
        // Plugin calls may block on a foreground permission prompt (up to 25 s)
        // or wasm execution, and reading effective config touches disk, so both
        // run off the main thread.
        scope.launch {
            try {
                val response: PluginCallResponse = withContext(Dispatchers.IO) {
                    val params = buildJsonObject {
                        put("action", action.id)
                        put("config", JsonObject(runCatching { manager.effectiveConfig(manifest) }.getOrDefault(emptyMap())))
                    }
                    manager.callPlugin(manifest.id, action.methodName, params.toString())
                }
                if (response.ok) {
                    val pretty = prettyJson(response.dataJson ?: "null")
                    result = ActionResultState(action.label, true, pretty, logs = response.logs)
                } else {
                    result = ActionResultState(
                        actionLabel = action.label,
                        ok = false,
                        body = "",
                        errorCode = response.error?.code ?: "unknown",
                        errorMessage = response.error?.message ?: "",
                        logs = response.logs,
                    )
                }
            } catch (e: CoreError) {
                result = ActionResultState(action.label, false, "", fatal = e.message)
            } catch (e: Exception) {
                onMessage(resources.getString(R.string.plugins_call_failed, e.message ?: e.javaClass.simpleName))
            } finally {
                running = false
            }
        }
    }

    confirmAction?.let { action ->
        ConfirmDialog(
            title = stringResource(R.string.plugins_action_confirm_title),
            message = action.confirm ?: action.label,
            confirmLabel = stringResource(R.string.plugins_action_confirm_run),
            dismissLabel = stringResource(R.string.plugins_install_cancel),
            destructive = false,
            onConfirm = {
                confirmAction = null
                run(action)
            },
            onDismiss = { confirmAction = null },
        )
    }

    result?.let { r ->
        AlertDialog(
            onDismissRequest = { result = null },
            title = { Text(stringResource(R.string.plugins_action_result_title) + " · " + r.actionLabel) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    when {
                        r.fatal != null -> Text(
                            stringResource(R.string.plugins_call_failed, r.fatal),
                            color = MaterialTheme.colorScheme.error,
                        )
                        r.ok -> {
                            Text(stringResource(R.string.plugins_action_result_ok), color = MaterialTheme.colorScheme.primary)
                            Text(r.body, style = MaterialTheme.typography.bodySmall)
                        }
                        else -> Text(
                            stringResource(
                                R.string.plugins_action_result_error,
                                r.errorCode ?: "unknown",
                                r.errorMessage ?: "",
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (r.logs.isNotEmpty()) {
                        Text(stringResource(R.string.plugins_action_logs), style = MaterialTheme.typography.labelMedium)
                        r.logs.forEach { line ->
                            Text(line, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { result = null }) {
                    Text(stringResource(R.string.plugins_action_close))
                }
            },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            stringResource(R.string.plugins_actions_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() },
        )
        actions.forEach { action ->
            OutlinedButton(
                onClick = {
                    if (action.confirm != null) confirmAction = action else run(action)
                },
                enabled = !running,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    Text(action.label)
                    action.description?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** Declarative entries for toolbar/sidebar/tools.page placements (no empty entries). */
@Composable
private fun PluginEntriesSection(manager: PluginManager, refresh: Int, onMessage: (String) -> Unit) {
    val entries by produceState<List<InstalledPlugin>>(initialValue = emptyList(), refresh) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                manager.scan().filter { it.valid && it.enabled && it.manifest != null }
            }.getOrDefault(emptyList())
        }
    }
    val withUi = entries.filter { entry ->
        val m = entry.manifest!!
        val placement = m.ui?.placement
        placement != null && placement != UiPlacement.SETTINGS_SECTION
    }
    if (withUi.isEmpty()) return
    SettingsSection(title = stringResource(R.string.plugins_entries_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            withUi.forEach { entry ->
                val manifest = entry.manifest!!
                Text(
                    manifest.uiTitle,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )
                PluginActionButtons(manager = manager, manifest = manifest, onMessage = onMessage)
            }
        }
    }
}

/** `settings.section` slot rendered inside the Settings page; empty when no plugin declares it. */
@Composable
fun PluginSettingsSlots(manager: PluginManager, onMessage: (String) -> Unit = {}) {
    val entries by produceState<List<InstalledPlugin>>(initialValue = emptyList()) {
        value = withContext(Dispatchers.IO) {
            runCatching { manager.scan() }.getOrDefault(emptyList())
        }
    }
    val sections = entries.filter {
        it.valid && it.enabled && it.manifest?.ui?.placement == UiPlacement.SETTINGS_SECTION
    }
    if (sections.isEmpty()) return
    for (entry in sections) {
        val manifest = entry.manifest ?: continue
        SettingsSection(title = manifest.uiTitle) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (manifest.ui?.config != null) {
                    PluginConfigForm(manager = manager, manifest = manifest, onMessage = onMessage)
                }
                PluginActionButtons(manager = manager, manifest = manifest, onMessage = onMessage)
            }
        }
    }
}

@Composable
private fun InstallPreviewDialog(
    manager: PluginManager,
    pending: PendingInstall,
    onDismiss: () -> Unit,
    onInstalled: (PluginManifest) -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val manifest = pending.parsed.manifest
    var networkModes by remember(manifest.id) {
        mutableStateOf(manifest.permissions.networkHosts.associateWith { GrantMode.ALLOW })
    }
    var readMode by remember(manifest.id) { mutableStateOf(GrantMode.ASK) }
    var writeMode by remember(manifest.id) { mutableStateOf(GrantMode.ASK) }
    var readDirs by remember(manifest.id) { mutableStateOf(emptyList<String>()) }
    var writeDirs by remember(manifest.id) { mutableStateOf(emptyList<String>()) }
    var pickingForWrite by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var installing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val dir = uri.toString()
            if (pickingForWrite) writeDirs = (writeDirs + dir).distinct() else readDirs = (readDirs + dir).distinct()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.plugins_install_preview_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    stringResource(
                        R.string.plugins_install_preview_summary,
                        manifest.name,
                        manifest.version,
                        manifest.id,
                    ),
                    style = MaterialTheme.typography.titleSmall,
                )
                if (manifest.author.isNotEmpty()) {
                    Text(stringResource(R.string.plugins_meta_author, manifest.author), style = MaterialTheme.typography.bodySmall)
                }
                if (manifest.description.isNotEmpty()) {
                    Text(manifest.description, style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    stringResource(
                        R.string.plugins_meta_capabilities,
                        manifest.capabilities.ifEmpty { listOf(stringResource(R.string.plugins_meta_none)) }
                            .joinToString(", ") { capabilityLabel(it) },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                pending.existingVersion?.let { existingVersion ->
                    ErrorBanner(
                        message = stringResource(R.string.plugins_install_overwrite_warning, existingVersion),
                        warning = true,
                    )
                }
                error?.let { ErrorBanner(message = it) }
                Text(
                    stringResource(R.string.plugins_grants_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                manifest.permissions.networkHosts.forEach { host ->
                    val mode = networkModes[host] ?: GrantMode.ALLOW
                    Text(stringResource(R.string.plugins_grants_network_item, host, grantModeLabel(mode)), style = MaterialTheme.typography.bodySmall)
                    ModeChips(current = mode, onSelect = { networkModes = networkModes + (host to it) })
                }
                if (manifest.permissions.fileRead) {
                    Text(stringResource(R.string.plugins_grants_file_read), style = MaterialTheme.typography.bodySmall)
                    ModeChips(current = readMode, onSelect = { readMode = it })
                    DirectoryList(
                        directories = readDirs,
                        onAdd = {
                            pickingForWrite = false
                            treePicker.launch(null)
                        },
                        onRemove = { dir -> readDirs = readDirs - dir },
                    )
                }
                if (manifest.permissions.fileWrite) {
                    Text(stringResource(R.string.plugins_grants_file_write), style = MaterialTheme.typography.bodySmall)
                    ModeChips(current = writeMode, onSelect = { writeMode = it })
                    DirectoryList(
                        directories = writeDirs,
                        onAdd = {
                            pickingForWrite = true
                            treePicker.launch(null)
                        },
                        onRemove = { dir -> writeDirs = writeDirs - dir },
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !installing,
                onClick = {
                    if (installing) return@Button
                    val grants = PluginGrants(
                        network = networkModes,
                        fileRead = FileGrant(readMode, readDirs),
                        fileWrite = FileGrant(writeMode, writeDirs),
                    )
                    installing = true
                    error = null
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                manager.installPackage(
                                    bytes = pending.bytes,
                                    fileName = pending.fileName,
                                    overwrite = pending.existingVersion != null,
                                    initialGrants = grants,
                                )
                            }
                        }
                        installing = false
                        result.onSuccess { installed ->
                            onInstalled(installed)
                        }.onFailure { e ->
                            val msg = e.message ?: e.javaClass.simpleName
                            error = msg
                            onError(msg)
                        }
                    }
                },
            ) {
                Text(
                    stringResource(
                        if (pending.existingVersion != null) R.string.plugins_install_overwrite_confirm
                        else R.string.plugins_install_confirm,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.plugins_install_cancel))
            }
        },
    )
}

private fun readBounded(context: android.content.Context, uri: Uri, limit: Long): ByteArray {
    val input = context.contentResolver.openInputStream(uri)
        ?: throw CoreError.InvalidInput("无法读取所选文件")
    input.use { stream ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) throw CoreError.InvalidInput("插件包文件过大（上限 ${limit / (1024 * 1024)} MB）")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}

private fun displayName(context: android.content.Context, uri: Uri): String? {
    return try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else null
        } ?: uri.lastPathSegment?.substringAfterLast('/')
    } catch (_: Exception) {
        uri.lastPathSegment?.substringAfterLast('/')
    }
}

private fun prettyJson(raw: String): String = try {
    val el = Json.parseToJsonElement(raw)
    Json { prettyPrint = true }.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), el)
} catch (_: Exception) {
    raw
}
