package com.janeluo.tuneunseal.feature.online

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.CenteredContent
import com.janeluo.tuneunseal.designsystem.component.EmptyState
import com.janeluo.tuneunseal.designsystem.component.ErrorBanner
import com.janeluo.tuneunseal.designsystem.component.InfoBanner
import com.janeluo.tuneunseal.designsystem.component.pageHorizontalPadding
import com.janeluo.tuneunseal.online.HiddenReason
import com.janeluo.tuneunseal.online.OnlinePluginAvailability
import com.janeluo.tuneunseal.online.OnlineTrack
import com.janeluo.tuneunseal.online.onlineHiddenCounts

/**
 * M5 online search page: query + source selection, staged results, filtering,
 * hidden-row policy, playback and single/batch downloads.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OnlineScreen(
    state: OnlineUiState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onToggleSource: (String, Boolean) -> Unit,
    onSelectAllSources: (Boolean) -> Unit,
    onLimitChange: (Int) -> Unit,
    onFilterChange: (String) -> Unit,
    onToggleShowHidden: (Boolean) -> Unit,
    onToggleSelect: (OnlineTrack) -> Unit,
    onToggleSelectAll: (Boolean) -> Unit,
    onPlay: (OnlineTrack) -> Unit,
    onDownload: (OnlineTrack) -> Unit,
    onBatchDownload: () -> Unit,
    onOpenPlugins: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pagePadding = pageHorizontalPadding()
    val wide = LocalConfiguration.current.screenWidthDp >= 840
    val selectedSourceCount = state.sources.count { it.selected }
    val ready = state.availability == OnlinePluginAvailability.READY
    val showHiddenCd = stringResource(R.string.online_show_hidden_cd)
    val selectAllCd = stringResource(R.string.online_select_all_cd)
    val allFailed = !state.searching && state.tracks.isEmpty() && state.sourceErrors.isNotEmpty() &&
        state.failedSourceIds.isNotEmpty() &&
        state.sources.filter { it.selected }.map { it.id }.all { it in state.failedSourceIds }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                title = { Text(stringResource(R.string.online_title)) },
            )
        },
    ) { padding ->
        CenteredContent(maxWidth = 1100.dp, modifier = Modifier.padding(padding)) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = pagePadding,
                    end = pagePadding,
                    top = 8.dp,
                    bottom = 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "search") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = state.query,
                                onValueChange = onQueryChange,
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                label = { Text(stringResource(R.string.online_search_hint)) },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                                enabled = !state.searching,
                            )
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = onSearch,
                                enabled = !state.searching,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.online_search_action))
                            }
                        }
                        if (ready) {
                            state.validationMessage?.let { message ->
                                ErrorBanner(message = message)
                            }
                        }
                        state.statusMessage?.let { message ->
                            InfoBanner(message = message)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.online_download_dir_label,
                                    state.downloadDirDisplay,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = stringResource(
                                    if (state.downloadDirIsCustom) {
                                        R.string.online_download_dir_custom
                                    } else {
                                        R.string.online_download_dir_default
                                    },
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                if (!ready) {
                    item(key = "availability") {
                        EmptyState(
                            icon = Icons.Rounded.SearchOff,
                            title = stringResource(
                                if (state.availability == OnlinePluginAvailability.DISABLED_OR_INVALID) {
                                    R.string.online_no_enabled_plugin_title
                                } else {
                                    R.string.online_no_plugins_title
                                },
                            ),
                            description = stringResource(
                                if (state.availability == OnlinePluginAvailability.DISABLED_OR_INVALID) {
                                    R.string.online_no_enabled_plugin_desc
                                } else {
                                    R.string.online_no_plugins_desc
                                },
                            ),
                            primaryLabel = stringResource(R.string.online_open_plugins),
                            onPrimary = onOpenPlugins,
                        )
                    }
                } else {
                    item(key = "sources") {
                        OnlineSourceSelector(
                            state = state,
                            selectedSourceCount = selectedSourceCount,
                            onToggleSource = onToggleSource,
                            onSelectAllSources = onSelectAllSources,
                            onLimitChange = onLimitChange,
                        )
                    }
                }

                if (ready && (state.hasSearched || state.searching)) {
                    item(key = "filters") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = state.filterText,
                                    onValueChange = onFilterChange,
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    label = { Text(stringResource(R.string.online_filter_hint)) },
                                )
                                if (state.filterText.isNotEmpty()) {
                                    TextButton(
                                        onClick = { onFilterChange("") },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.online_filter_clear))
                                    }
                                }
                            }
                            val (noLink, trial) = onlineHiddenCounts(state.tracks)
                            val hiddenTotal = noLink + trial
                            if (hiddenTotal > 0) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.online_hidden_summary,
                                            hiddenTotal,
                                            noLink,
                                            trial,
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = stringResource(R.string.online_show_hidden),
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.padding(horizontal = 8.dp),
                                    )
                                    Switch(
                                        checked = state.showHidden,
                                        onCheckedChange = onToggleShowHidden,
                                        modifier = Modifier.semantics {
                                            contentDescription = showHiddenCd
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                if (ready && state.sourceErrors.isNotEmpty()) {
                    item(key = "errors") {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (allFailed) {
                                ErrorBanner(
                                    message = stringResource(R.string.online_all_failed),
                                    title = stringResource(R.string.online_all_failed),
                                )
                            }
                            state.sourceErrors.forEach { error ->
                                ErrorBanner(
                                    message = formatSourceError(state.sources, error),
                                    warning = true,
                                )
                            }
                        }
                    }
                }

                if (ready && state.searching) {
                    item(key = "searching") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = stringResource(
                                    if (state.probing) R.string.online_probing else R.string.online_searching,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }

                if (ready && (state.tracks.isNotEmpty() || state.searching)) {
                    item(key = "actions") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = state.allVisibleSelected,
                                    onCheckedChange = onToggleSelectAll,
                                    enabled = state.visibleTracks.any { it.playable },
                                    modifier = Modifier.semantics {
                                        contentDescription = selectAllCd
                                    },
                                )
                                Text(
                                    text = stringResource(
                                        R.string.online_selected_count,
                                        state.selectedKeys.size,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                Button(
                                    onClick = onBatchDownload,
                                    enabled = state.selectedKeys.isNotEmpty() && !state.batch?.active.orFalse(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.online_batch_download))
                                }
                            }
                            state.batch?.let { batch ->
                                if (batch.active) {
                                    if (batch.total > 0) {
                                        LinearProgressIndicator(
                                            progress = { batch.done.toFloat() / batch.total.toFloat() },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    Text(
                                        text = stringResource(
                                            R.string.online_batch_progress,
                                            batch.done,
                                            batch.total,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                batch.summaryMessage?.let { summary ->
                                    Text(
                                        text = summary,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                                batch.firstError?.let { err ->
                                    Text(
                                        text = err,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }

                if (ready && wide && state.visibleTracks.isNotEmpty()) {
                    item(key = "header") { OnlineTableHeader() }
                }

                items(if (ready) state.visibleTracks else emptyList(), key = { it.key() }) { track ->
                    OnlineRow(
                        track = track,
                        sourceName = onlineSourceName(state.sources, track.sourceId),
                        wide = wide,
                        selected = track.key() in state.selectedKeys,
                        playing = state.playingKey == track.key(),
                        download = state.downloadRows[track.key()],
                        onToggleSelect = { onToggleSelect(track) },
                        onPlay = { onPlay(track) },
                        onDownload = { onDownload(track) },
                    )
                }

                if (ready && !state.searching && state.hasSearched && !allFailed) {
                    val visible = state.visibleTracks
                    if (state.tracks.isEmpty()) {
                        item(key = "empty") {
                            EmptyState(
                                icon = Icons.Rounded.SearchOff,
                                title = stringResource(R.string.online_no_results_title),
                                description = stringResource(R.string.online_no_results_desc),
                            )
                        }
                    } else if (visible.isEmpty()) {
                        val filterActive = state.filterText.isNotBlank()
                        item(key = "hidden_or_filtered") {
                            EmptyState(
                                icon = Icons.Rounded.SearchOff,
                                title = stringResource(
                                    if (filterActive) {
                                        R.string.online_filter_no_hit_title
                                    } else {
                                        R.string.online_all_hidden_title
                                    },
                                ),
                                description = stringResource(
                                    if (filterActive) {
                                        R.string.online_filter_no_hit_desc
                                    } else {
                                        R.string.online_all_hidden_desc
                                    },
                                ),
                                primaryLabel = if (!filterActive && state.hiddenCount > 0) {
                                    stringResource(R.string.online_show_hidden)
                                } else {
                                    null
                                },
                                onPrimary = if (!filterActive && state.hiddenCount > 0) {
                                    { onToggleShowHidden(true) }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }

                item(key = "bottom_padding") {
                    Spacer(Modifier.navigationBarsPadding())
                }
            }
        }
    }
}

private fun Boolean?.orFalse(): Boolean = this ?: false

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OnlineSourceSelector(
    state: OnlineUiState,
    selectedSourceCount: Int,
    onToggleSource: (String, Boolean) -> Unit,
    onSelectAllSources: (Boolean) -> Unit,
    onLimitChange: (Int) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.online_sources_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                TextButton(
                    onClick = { onSelectAllSources(selectedSourceCount != state.sources.size) },
                    enabled = state.sources.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (selectedSourceCount == state.sources.size) {
                                R.string.online_sources_select_none
                            } else {
                                R.string.online_sources_select_all
                            },
                        ),
                    )
                }
            }
            if (state.sources.isEmpty()) {
                Text(
                    text = stringResource(R.string.online_sources_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.sources.forEach { source ->
                        FilterChip(
                            selected = source.selected,
                            onClick = { onToggleSource(source.id, !source.selected) },
                            label = { Text(source.name) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.online_limit_label, state.limit),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.widthIn(min = 110.dp),
                )
                Slider(
                    value = state.limit.toFloat(),
                    onValueChange = { onLimitChange(it.toInt()) },
                    valueRange = 5f..50f,
                    steps = 44,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun OnlineTableHeader() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.online_col_select), modifier = Modifier.width(48.dp), style = MaterialTheme.typography.labelMedium)
        Text(stringResource(R.string.online_col_play), modifier = Modifier.width(48.dp), style = MaterialTheme.typography.labelMedium)
        Text(stringResource(R.string.online_col_title), modifier = Modifier.weight(2f), style = MaterialTheme.typography.labelMedium)
        Text(stringResource(R.string.online_col_artist), modifier = Modifier.weight(1.3f), style = MaterialTheme.typography.labelMedium)
        Text(stringResource(R.string.online_col_album), modifier = Modifier.weight(1.3f), style = MaterialTheme.typography.labelMedium)
        Text(stringResource(R.string.online_col_duration), modifier = Modifier.width(56.dp), style = MaterialTheme.typography.labelMedium)
        Text(stringResource(R.string.online_col_format), modifier = Modifier.width(52.dp), style = MaterialTheme.typography.labelMedium)
        Text(stringResource(R.string.online_col_size), modifier = Modifier.width(72.dp), style = MaterialTheme.typography.labelMedium)
        Text(stringResource(R.string.online_col_source), modifier = Modifier.width(76.dp), style = MaterialTheme.typography.labelMedium)
        Text(stringResource(R.string.online_col_download), modifier = Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun OnlineRow(
    track: OnlineTrack,
    sourceName: String,
    wide: Boolean,
    selected: Boolean,
    playing: Boolean,
    download: OnlineDownloadRowUi?,
    onToggleSelect: () -> Unit,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
) {
    val playable = track.playable
    val rowAlpha = if (playable) 1f else 0.6f
    val title = onlineTitleText(track)
    val artist = onlineArtistText(track)
    val album = onlineAlbumText(track)
    val duration = onlineDurationText(track)
    val format = onlineFormatText(track)
    val size = onlineSizeText(track)
    val playDescription = stringResource(R.string.online_play_cd, title)
    val downloadDescription = stringResource(R.string.online_download_cd, title)
    val selectDescription = stringResource(R.string.online_select_cd, title)

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(10.dp)),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            if (wide) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = selected,
                            onCheckedChange = { onToggleSelect() },
                            enabled = playable,
                            modifier = Modifier
                                .size(48.dp)
                                .semantics { contentDescription = selectDescription },
                        )
                        Box(modifier = Modifier.width(48.dp), contentAlignment = Alignment.Center) {
                            PlayButton(playable, playing, playDescription, onPlay)
                        }
                        Column(modifier = Modifier.weight(2f).padding(end = 4.dp)) {
                            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            if (!playable) UnplayableLabel(track)
                        }
                        Text(artist, modifier = Modifier.weight(1.3f).padding(end = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        Text(album, modifier = Modifier.weight(1.3f).padding(end = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        Text(duration, modifier = Modifier.width(56.dp), style = MaterialTheme.typography.bodySmall)
                        Text(format, modifier = Modifier.width(52.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        Text(size, modifier = Modifier.width(72.dp), maxLines = 1, style = MaterialTheme.typography.bodySmall)
                        Text(sourceName, modifier = Modifier.width(76.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        Box(modifier = Modifier.width(64.dp), contentAlignment = Alignment.Center) {
                            DownloadButton(playable, download, downloadDescription, onDownload)
                        }
                    }
                    if (download != null) {
                        Box(modifier = Modifier.padding(start = 104.dp, top = 2.dp)) {
                            DownloadStateText(download)
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = playable, role = Role.Button, onClick = onPlay)
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = selected,
                            onCheckedChange = { onToggleSelect() },
                            enabled = playable,
                            modifier = Modifier
                                .size(48.dp)
                                .semantics { contentDescription = selectDescription },
                        )
                        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            PlayButton(playable, playing, playDescription, onPlay)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "$artist · $album",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            DownloadButton(playable, download, downloadDescription, onDownload)
                        }
                    }
                    Row(
                        modifier = Modifier.padding(start = 56.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MetaText(duration)
                        MetaText(format)
                        MetaText(size)
                        MetaText(sourceName)
                    }
                    if (!playable) {
                        Box(modifier = Modifier.padding(start = 56.dp)) { UnplayableLabel(track) }
                    }
                    if (download != null) {
                        Box(modifier = Modifier.padding(start = 56.dp)) {
                            DownloadStateText(download)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayButton(playable: Boolean, playing: Boolean, description: String, onPlay: () -> Unit) {
    if (playing) {
        CircularProgressIndicator(
            modifier = Modifier.size(24.dp),
            strokeWidth = 2.dp,
        )
    } else {
        IconButton(
            onClick = onPlay,
            enabled = playable,
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = description },
        ) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
        }
    }
}

@Composable
private fun DownloadButton(
    playable: Boolean,
    download: OnlineDownloadRowUi?,
    description: String,
    onDownload: () -> Unit,
) {
    when (download?.status) {
        OnlineDownloadStatus.QUEUED, OnlineDownloadStatus.RUNNING -> {
            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
        }
        else -> {
            IconButton(
                onClick = onDownload,
                enabled = playable,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = description },
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null)
            }
        }
    }
}

@Composable
private fun UnplayableLabel(track: OnlineTrack) {
    Text(
        text = stringResource(
            if (track.hiddenReason == HiddenReason.TRIAL_CLIP) {
                R.string.online_unplayable_trial
            } else {
                R.string.online_unplayable_no_link
            },
        ),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun DownloadStateText(download: OnlineDownloadRowUi) {
    val text = when (download.status) {
        OnlineDownloadStatus.QUEUED -> stringResource(R.string.online_status_queued)
        OnlineDownloadStatus.RUNNING -> stringResource(R.string.online_status_running)
        OnlineDownloadStatus.SUCCESS -> download.fileName?.let {
            stringResource(R.string.online_downloaded, it)
        } ?: stringResource(R.string.online_status_done)
        OnlineDownloadStatus.FAILED -> download.message ?: stringResource(R.string.online_status_failed)
    }
    Column {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (download.status == OnlineDownloadStatus.FAILED) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        download.coverWarning?.let { warning ->
            Text(
                text = stringResource(R.string.online_cover_warning_message, warning),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MetaText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

