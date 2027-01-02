package com.janeluo.tuneunseal.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.CenteredContent
import com.janeluo.tuneunseal.designsystem.component.SettingsRow
import com.janeluo.tuneunseal.designsystem.component.SettingsSection
import com.janeluo.tuneunseal.designsystem.component.SpeedPickerSheet
import com.janeluo.tuneunseal.designsystem.component.pageHorizontalPadding
import com.janeluo.tuneunseal.designsystem.model.NotificationPermissionUiState
import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.playbackSpeedLabel
import com.janeluo.tuneunseal.playback.PlaybackSnapshot

/** M2 settings page: playback defaults, notification/FGS guidance, data & about. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    snapshot: PlaybackSnapshot,
    permissionState: NotificationPermissionUiState,
    clearingCache: Boolean,
    appVersion: String,
    onBack: (() -> Unit)? = null,
    onSetMode: (PlayMode) -> Unit,
    onSetSpeed: (Double) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onClearCache: () -> Unit,
    onOpenEqualizer: () -> Unit = {},
    onOpenPlugins: (() -> Unit)? = null,
    pluginSettingsSlot: @Composable () -> Unit = {},
    onlineSettingsSlot: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var showModeSheet by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    val pagePadding = pageHorizontalPadding()
    val modeLabel = playModeLabel(snapshot.mode)
    val speedLabel = playbackSpeedLabel(snapshot.speed)
    val equalizerTitle = stringResource(R.string.settings_equalizer_title)
    val pluginsTitle = stringResource(R.string.settings_plugins_title)

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.action_back),
                            )
                        }
                    }
                },
                title = { Text(stringResource(R.string.nav_settings)) },
            )
        },
    ) { padding ->
        CenteredContent(
            maxWidth = 640.dp,
            modifier = Modifier.padding(padding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = pagePadding, vertical = 12.dp),
            ) {
                SettingsSection(title = stringResource(R.string.settings_section_playback)) {
                    SettingsRow(
                        title = stringResource(R.string.settings_play_mode_title),
                        supporting = stringResource(R.string.settings_play_mode_desc),
                        onClick = { showModeSheet = true },
                        modifier = Modifier.semantics {
                            stateDescription = modeLabel
                        },
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = modeLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 4.dp),
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                    )
                    HorizontalDivider()
                    SettingsRow(
                        title = stringResource(R.string.settings_speed_title),
                        supporting = stringResource(R.string.settings_speed_desc),
                        onClick = { showSpeedSheet = true },
                        modifier = Modifier.semantics {
                            stateDescription = speedLabel
                        },
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = speedLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 4.dp),
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                    )
                    HorizontalDivider()
                    SettingsRow(
                        title = stringResource(R.string.settings_queue_restore_title),
                        supporting = stringResource(R.string.settings_queue_restore_desc),
                        trailing = {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        },
                    )
                }

                Spacer(Modifier.height(8.dp))

                SettingsSection(title = stringResource(R.string.settings_section_sound)) {
                    SettingsRow(
                        title = equalizerTitle,
                        supporting = stringResource(R.string.settings_equalizer_desc),
                        onClick = onOpenEqualizer,
                        modifier = Modifier.semantics { contentDescription = equalizerTitle },
                        trailing = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }

                if (onOpenPlugins != null) {
                    Spacer(Modifier.height(8.dp))

                    SettingsSection(title = stringResource(R.string.settings_section_plugins)) {
                        SettingsRow(
                            title = pluginsTitle,
                            supporting = stringResource(R.string.settings_plugins_desc),
                            onClick = onOpenPlugins,
                            modifier = Modifier.semantics {
                                contentDescription = pluginsTitle
                            },
                            trailing = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        )
                    }
                    pluginSettingsSlot()
                }

                onlineSettingsSlot()

                Spacer(Modifier.height(8.dp))

                SettingsSection(title = stringResource(R.string.settings_section_notifications)) {
                    SettingsRow(
                        title = stringResource(R.string.settings_notification_title),
                        supporting = stringResource(
                            if (permissionState == NotificationPermissionUiState.GRANTED) {
                                R.string.settings_notification_granted
                            } else if (permissionState == NotificationPermissionUiState.NOT_REQUIRED) {
                                R.string.settings_notification_not_required
                            } else {
                                R.string.settings_notification_denied
                            },
                        ),
                    )
                    Text(
                        text = stringResource(R.string.settings_notification_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    if (permissionState == NotificationPermissionUiState.NOT_GRANTED) {
                        OutlinedButton(
                            onClick = onOpenNotificationSettings,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.settings_open_notification_settings))
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    HorizontalDivider()
                    SettingsRow(
                        title = stringResource(R.string.settings_fgs_title),
                        supporting = stringResource(R.string.settings_fgs_desc),
                    )
                }

                Spacer(Modifier.height(8.dp))

                SettingsSection(title = stringResource(R.string.settings_section_data)) {
                    SettingsRow(
                        title = stringResource(R.string.settings_data_storage_title),
                        trailing = {
                            Text(
                                text = stringResource(R.string.settings_data_storage_value),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                    HorizontalDivider()
                    SettingsRow(
                        title = stringResource(R.string.settings_clear_cache_title),
                        supporting = stringResource(R.string.settings_clear_cache_desc),
                        trailing = {
                            OutlinedButton(
                                onClick = onClearCache,
                                enabled = !clearingCache,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (clearingCache) {
                                            R.string.settings_clear_cache_clearing
                                        } else {
                                            R.string.settings_clear_cache_action
                                        },
                                    ),
                                )
                            }
                        },
                    )
                }

                Spacer(Modifier.height(8.dp))

                SettingsSection(title = stringResource(R.string.settings_section_about)) {
                    SettingsRow(
                        title = stringResource(R.string.settings_about_app_name),
                        trailing = {
                            Text(
                                text = stringResource(R.string.settings_about_version, appVersion),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                    HorizontalDivider()
                    SettingsRow(
                        title = stringResource(R.string.settings_about_offline),
                        supporting = stringResource(R.string.settings_about_compliance),
                    )
                }

                Spacer(Modifier.height(24.dp))
                Spacer(Modifier.navigationBarsPadding())
            }
        }
    }

    if (showModeSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { showModeSheet = false }, sheetState = sheetState) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_play_mode_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                PlayMode.entries.forEach { mode ->
                    val selected = mode == snapshot.mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = {
                                    showModeSheet = false
                                    onSetMode(mode)
                                },
                            )
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = playModeLabel(mode),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }

    if (showSpeedSheet) {
        SpeedPickerSheet(
            currentSpeed = snapshot.speed,
            onSelect = { speed ->
                showSpeedSheet = false
                onSetSpeed(speed)
            },
            onDismiss = { showSpeedSheet = false },
        )
    }
}

@Composable
private fun playModeLabel(mode: PlayMode): String = when (mode) {
    PlayMode.SEQUENTIAL -> stringResource(R.string.play_mode_sequential)
    PlayMode.REPEAT_ALL -> stringResource(R.string.play_mode_repeat_all)
    PlayMode.REPEAT_ONE -> stringResource(R.string.play_mode_repeat_one)
    PlayMode.SHUFFLE -> stringResource(R.string.play_mode_shuffle)
}
