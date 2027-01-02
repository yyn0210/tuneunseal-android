package com.janeluo.tuneunseal.feature.online

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.SettingsSection
import com.janeluo.tuneunseal.online.OnlinePluginAvailability

/**
 * M5 settings sections for online search (source selection + per-source limit)
 * and download directory (effective path, default/custom status, SAF picker).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnlineSettingsSection(
    sources: List<OnlineSourceUi>,
    availability: OnlinePluginAvailability,
    limit: Int,
    downloadDirDisplay: String,
    downloadDirIsCustom: Boolean,
    onToggleSource: (String, Boolean) -> Unit,
    onSelectAllSources: (Boolean) -> Unit,
    onLimitChange: (Int) -> Unit,
    onChooseDir: () -> Unit,
    onRestoreDefault: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        SettingsSection(title = stringResource(R.string.settings_section_online)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.settings_online_sources_title),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() },
                    )
                    if (sources.isNotEmpty()) {
                        val allSelected = sources.all { it.selected }
                        TextButton(
                            onClick = { onSelectAllSources(!allSelected) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                stringResource(
                                    if (allSelected) {
                                        R.string.online_sources_select_none
                                    } else {
                                        R.string.online_sources_select_all
                                    },
                                ),
                            )
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.settings_online_sources_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when {
                    availability == OnlinePluginAvailability.NOT_INSTALLED ||
                        availability == OnlinePluginAvailability.DISABLED_OR_INVALID -> {
                        Text(
                            text = stringResource(R.string.settings_online_no_plugins),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    sources.isEmpty() -> {
                        Text(
                            text = stringResource(R.string.online_sources_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            sources.forEach { source ->
                                FilterChip(
                                    selected = source.selected,
                                    onClick = { onToggleSource(source.id, !source.selected) },
                                    label = { Text(source.name) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                }
                HorizontalDivider()
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.settings_online_limit_title),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = stringResource(R.string.settings_online_limit_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.online_limit_label, limit),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.width(120.dp),
                        )
                        Slider(
                            value = limit.toFloat(),
                            onValueChange = { onLimitChange(it.toInt()) },
                            valueRange = 5f..50f,
                            steps = 44,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        SettingsSection(title = stringResource(R.string.settings_section_downloads)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.settings_download_dir_title),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(
                            if (downloadDirIsCustom) {
                                R.string.online_download_dir_custom
                            } else {
                                R.string.online_download_dir_default
                            },
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    text = downloadDirDisplay,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.settings_download_dir_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onChooseDir,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.settings_download_dir_choose))
                    }
                    Spacer(Modifier.width(8.dp))
                    TextButton(
                        onClick = onRestoreDefault,
                        enabled = downloadDirIsCustom,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.settings_download_dir_restore))
                    }
                }
                Text(
                    text = stringResource(R.string.settings_downloads_keep_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
