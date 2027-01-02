package com.janeluo.tuneunseal.feature.plugins

import android.content.Intent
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.model.ConfigFieldKind
import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.PluginManifest
import com.janeluo.tuneunseal.model.UiConfigField
import com.janeluo.tuneunseal.plugin.host.PluginManager
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** Human-readable state text for a grant mode. */
@Composable
fun grantModeLabel(mode: com.janeluo.tuneunseal.model.GrantMode): String = stringResource(
    when (mode) {
        com.janeluo.tuneunseal.model.GrantMode.ALLOW -> R.string.plugins_grants_mode_allow
        com.janeluo.tuneunseal.model.GrantMode.ASK -> R.string.plugins_grants_mode_ask
        com.janeluo.tuneunseal.model.GrantMode.DENY -> R.string.plugins_grants_mode_deny
    },
)

private fun jsonText(el: JsonElement?): String = when {
    el == null -> ""
    el is JsonPrimitive && el.isString -> el.content
    else -> el.toString()
}

private fun jsonBool(el: JsonElement?): Boolean {
    val p = el as? JsonPrimitive ?: return false
    return p.booleanOrNull ?: false
}

/** Host-rendered `ui.config` form (secret fields are write-only). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PluginConfigForm(
    manager: PluginManager,
    manifest: PluginManifest,
    onMessage: (String) -> Unit,
) {
    val schema = manifest.ui?.config
    if (schema == null || schema.properties.isEmpty()) {
        Text(
            text = stringResource(R.string.plugins_config_no_schema),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    val initial = remember(manifest.id, manifest.version) { manager.effectiveConfig(manifest) }
    val textValues = remember(manifest.id, manifest.version) {
        mutableStateMapOf<String, String>().apply {
            initial.forEach { (k, v) -> if (v is JsonPrimitive && v.isString) put(k, v.content) }
        }
    }
    val numberValues = remember(manifest.id, manifest.version) {
        mutableStateMapOf<String, String>().apply {
            initial.forEach { (k, v) ->
                val field = schema.properties[k]
                if (field?.kind == ConfigFieldKind.NUMBER) put(k, jsonText(v))
            }
        }
    }
    val boolValues = remember(manifest.id, manifest.version) {
        mutableStateMapOf<String, Boolean>().apply {
            schema.properties.forEach { (k, f) -> if (f.kind == ConfigFieldKind.BOOLEAN) put(k, jsonBool(initial[k])) }
        }
    }
    val enumIndex = remember(manifest.id, manifest.version) {
        mutableStateMapOf<String, Int>().apply {
            schema.properties.forEach { (k, f) ->
                if (f.kind == ConfigFieldKind.ENUM) {
                    val idx = f.enumValues.indexOf(initial[k])
                    put(k, if (idx >= 0) idx else 0)
                }
            }
        }
    }
    val secretInputs = remember(manifest.id, manifest.version) { mutableStateMapOf<String, String>() }
    var secretConfigured by remember(manifest.id, manifest.version) {
        mutableStateOf(schema.secretKeys.associateWith { manager.isSecretConfigured(manifest, it) })
    }
    var localError by remember(manifest.id, manifest.version) { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val resources = LocalResources.current

    fun persistSelection(uri: android.net.Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        localError?.let { err ->
            Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        for ((key, field) in schema.properties) {
            Text(
                text = field.title.ifEmpty { key },
                style = MaterialTheme.typography.titleSmall,
            )
            if (field.description.isNotEmpty()) {
                Text(
                    text = field.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            when (field.kind) {
                ConfigFieldKind.STRING -> {
                    OutlinedTextField(
                        value = textValues[key] ?: "",
                        onValueChange = { textValues[key] = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = field.placeholder?.let { { Text(it) } },
                    )
                }
                ConfigFieldKind.NUMBER -> {
                    OutlinedTextField(
                        value = numberValues[key] ?: "",
                        onValueChange = { numberValues[key] = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
                ConfigFieldKind.BOOLEAN -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(stringResource(R.string.plugins_enabled))
                        Switch(
                            checked = boolValues[key] ?: false,
                            onCheckedChange = { boolValues[key] = it },
                        )
                    }
                }
                ConfigFieldKind.ENUM -> {
                    val options = field.enumValues
                    val selected = enumIndex[key] ?: 0
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        options.forEachIndexed { idx, option ->
                            FilterChip(
                                selected = idx == selected,
                                onClick = { enumIndex[key] = idx },
                                label = { Text(jsonText(option)) },
                            )
                        }
                    }
                }
                ConfigFieldKind.PATH -> StatusPathField(
                    field = field,
                    value = textValues[key] ?: "",
                    onChange = { textValues[key] = it },
                    onPick = { uri ->
                        persistSelection(uri)
                        textValues[key] = uri.toString()
                    },
                )
                ConfigFieldKind.SECRET -> {
                    val configured = secretConfigured[key] == true
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(if (configured) R.string.plugins_config_secret_set else R.string.plugins_config_secret_unset),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        OutlinedTextField(
                            value = secretInputs[key] ?: "",
                            onValueChange = { secretInputs[key] = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            placeholder = { Text(stringResource(R.string.plugins_config_secret_hint)) },
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    val raw = secretInputs[key].orEmpty()
                                    if (raw.isEmpty()) return@Button
                                    try {
                                        manager.setSecret(manifest, key, raw)
                                        secretInputs[key] = ""
                                        secretConfigured = secretConfigured + (key to true)
                                        onMessage(resources.getString(R.string.plugins_config_secret_stored))
                                    } catch (e: Exception) {
                                        localError = e.message ?: e.javaClass.simpleName
                                    }
                                },
                            ) { Text(stringResource(R.string.plugins_config_secret_save)) }
                            OutlinedButton(
                                onClick = {
                                    try {
                                        manager.clearSecret(manifest, key)
                                        secretInputs[key] = ""
                                        secretConfigured = secretConfigured + (key to false)
                                        onMessage(resources.getString(R.string.plugins_config_secret_cleared))
                                    } catch (e: Exception) {
                                        localError = e.message ?: e.javaClass.simpleName
                                    }
                                },
                            ) { Text(stringResource(R.string.plugins_config_secret_clear)) }
                        }
                    }
                }
            }
        }
        Button(
            onClick = {
                localError = null
                val values = LinkedHashMap<String, JsonElement>()
                for ((key, field) in schema.properties) {
                    when (field.kind) {
                        ConfigFieldKind.STRING -> {
                            val v = textValues[key] ?: continue
                            if (v.isNotEmpty() || schema.required.contains(key)) values[key] = JsonPrimitive(v)
                        }
                        ConfigFieldKind.NUMBER -> {
                            val raw = (numberValues[key] ?: "").trim()
                            if (raw.isEmpty()) continue
                            val n = raw.toDoubleOrNull()
                            if (n == null || !n.isFinite()) {
                                localError = resources.getString(R.string.plugins_config_field_number_invalid) + ": $key"
                                return@Button
                            }
                            values[key] = JsonPrimitive(n)
                        }
                        ConfigFieldKind.BOOLEAN -> values[key] = JsonPrimitive(boolValues[key] ?: false)
                        ConfigFieldKind.ENUM -> {
                            val idx = (enumIndex[key] ?: 0).coerceIn(0, field.enumValues.lastIndex)
                            values[key] = field.enumValues[idx]
                        }
                        ConfigFieldKind.PATH -> {
                            val v = textValues[key] ?: continue
                            if (v.isNotEmpty() || schema.required.contains(key)) values[key] = JsonPrimitive(v)
                        }
                        ConfigFieldKind.SECRET -> Unit
                    }
                }
                try {
                    manager.saveConfig(manifest, values)
                    onMessage(resources.getString(R.string.plugins_config_saved))
                } catch (e: CoreError) {
                    localError = resources.getString(R.string.plugins_config_failed, e.message ?: "")
                } catch (e: Exception) {
                    localError = e.message ?: e.javaClass.simpleName
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.plugins_config_save)) }
    }
}

@Composable
private fun StatusPathField(
    field: UiConfigField,
    value: String,
    onChange: (String) -> Unit,
    onPick: (android.net.Uri) -> Unit,
) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onPick(uri)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            placeholder = field.placeholder?.let { { Text(it) } },
        )
        OutlinedButton(onClick = { launcher.launch(null) }) {
            Text(stringResource(R.string.plugins_config_browse))
        }
    }
    Spacer(Modifier.height(2.dp))
}
