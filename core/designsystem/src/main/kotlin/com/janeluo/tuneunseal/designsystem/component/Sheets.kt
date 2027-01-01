package com.janeluo.tuneunseal.designsystem.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.format.Formatters
import com.janeluo.tuneunseal.designsystem.model.ImportReason
import com.janeluo.tuneunseal.designsystem.model.ImportResultUi
import com.janeluo.tuneunseal.designsystem.model.LyricsSourceUi
import com.janeluo.tuneunseal.designsystem.model.ReasonCount
import com.janeluo.tuneunseal.designsystem.model.TrackEditability
import com.janeluo.tuneunseal.designsystem.model.TrackInspectionUi
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel
import com.janeluo.tuneunseal.designsystem.theme.TuneUnsealThemeExt

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    supporting: String? = null,
    tint: Color? = null,
) {
    val content = tint ?: MaterialTheme.colorScheme.onSurface
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (supporting == null) 56.dp else 64.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) content else content.copy(alpha = 0.38f),
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) content else content.copy(alpha = 0.38f),
            )
            if (supporting != null) {
                Text(
                    text = supporting,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackActionSheet(
    track: TrackUiModel,
    onDismiss: () -> Unit,
    onEditTags: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDetails: () -> Unit,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onPlay: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverArt(seed = track.id, size = 56.dp)
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = track.localizedSubtitle(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            androidx.compose.material3.HorizontalDivider()
            if (onPlay != null) {
                SheetActionRow(
                    icon = Icons.Rounded.PlayArrow,
                    label = stringResource(R.string.action_play),
                    onClick = onPlay,
                )
            }
            if (onPlayNext != null) {
                SheetActionRow(
                    icon = Icons.Rounded.QueuePlayNext,
                    label = stringResource(R.string.action_play_next),
                    onClick = onPlayNext,
                )
            }
            val editReason = when (track.editability) {
                TrackEditability.EDITABLE -> null
                TrackEditability.READ_ONLY_GRANT, TrackEditability.NOT_IN_TREE ->
                    stringResource(R.string.track_edit_readonly)
                else -> stringResource(R.string.track_edit_not_supported)
            }
            SheetActionRow(
                icon = Icons.Rounded.Edit,
                label = stringResource(R.string.action_edit_tags),
                onClick = onEditTags,
                enabled = editReason == null,
                supporting = editReason,
            )
            SheetActionRow(
                icon = Icons.Rounded.PlaylistAdd,
                label = stringResource(R.string.action_add_to_playlist),
                onClick = onAddToPlaylist,
            )
            SheetActionRow(
                icon = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                label = stringResource(
                    if (track.isFavorite) R.string.action_unfavorite else R.string.action_favorite,
                ),
                onClick = onToggleFavorite,
                tint = if (track.isFavorite) MaterialTheme.colorScheme.primary else null,
            )
            if (onRemoveFromPlaylist != null) {
                SheetActionRow(
                    icon = Icons.Rounded.Delete,
                    label = stringResource(R.string.action_remove_from_playlist),
                    onClick = onRemoveFromPlaylist,
                    tint = MaterialTheme.colorScheme.error,
                )
            }
            SheetActionRow(
                icon = Icons.Rounded.Info,
                label = stringResource(R.string.action_details),
                onClick = onDetails,
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(
    trackCount: Int,
    playlists: List<AddToPlaylistItem>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (AddToPlaylistItem) -> Unit,
    onNewPlaylist: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            Text(
                text = stringResource(R.string.add_to_playlist_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            SheetActionRow(
                icon = Icons.Rounded.Add,
                label = stringResource(R.string.add_to_playlist_new),
                onClick = onNewPlaylist,
            )
            if (playlists.isEmpty()) {
                EmptyState(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    title = stringResource(R.string.add_to_playlist_empty_title),
                    description = stringResource(R.string.add_to_playlist_empty_desc),
                    primaryLabel = stringResource(R.string.action_new_playlist),
                    onPrimary = onNewPlaylist,
                )
            } else {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    playlists.forEach { item ->
                        val alreadyAll = item.containsCount >= trackCount && trackCount > 0
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .clickable(enabled = !alreadyAll) { onSelectPlaylist(item) }
                                .padding(horizontal = 24.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (alreadyAll) {
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = stringResource(R.string.playlist_count, item.trackCount),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (alreadyAll) {
                                Text(
                                    text = stringResource(R.string.add_to_playlist_already_in),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

data class AddToPlaylistItem(
    val id: String,
    val name: String,
    val trackCount: Int,
    val containsCount: Int,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportSourceSheet(
    onDismiss: () -> Unit,
    onChooseFolder: () -> Unit,
    onChooseFiles: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.import_source_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            )
            Text(
                text = stringResource(R.string.import_source_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .clickable(onClick = onChooseFolder)
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.import_source_folder),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = stringResource(R.string.import_source_folder_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .clickable(onClick = onChooseFiles)
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.import_source_files),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = stringResource(R.string.import_source_files_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun importReasonLabel(reason: ImportReason): String = stringResource(
    when (reason) {
        ImportReason.ENCRYPTED_FORMAT -> R.string.import_reason_encrypted
        ImportReason.DUPLICATE -> R.string.import_reason_duplicate
        ImportReason.UNSUPPORTED_FORMAT -> R.string.import_reason_unsupported
        ImportReason.MISSING_FILE -> R.string.import_reason_missing
        ImportReason.READ_FAILED -> R.string.import_reason_read_failed
        ImportReason.PERMISSION_DENIED -> R.string.import_reason_permission
        ImportReason.REMOTE_LINK -> R.string.import_reason_remote
        ImportReason.WINDOWS_PATH -> R.string.import_reason_windows
        ImportReason.UNC_PATH -> R.string.import_reason_unc
        ImportReason.POSIX_PATH -> R.string.import_reason_posix
        ImportReason.PLAYLIST_WRITE_FAILED -> R.string.import_reason_playlist_write
        ImportReason.OTHER -> R.string.import_reason_other
    },
)

@Composable
private fun ReasonSection(title: String, reasons: List<ReasonCount>) {
    if (reasons.isEmpty()) return
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
    )
    reasons.sortedByDescending { it.count }.forEach { item ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = importReasonLabel(item.reason),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = item.count.toString(),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportResultSheet(
    result: ImportResultUi,
    onDismiss: () -> Unit,
    onViewLibrary: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onRetry: (() -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            if (result.isError) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(48.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.import_result_error_title),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = result.errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (result.kind == ImportResultUi.Kind.M3U) {
                Text(
                    text = stringResource(R.string.import_result_m3u_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                if (result.playlistName != null) {
                    Text(
                        text = stringResource(R.string.import_result_playlist, result.playlistName),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                    )
                }
                Text(
                    text = stringResource(
                        R.string.import_result_m3u_counts,
                        result.imported,
                        result.newTrackCount,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                )
                CountsLine(result)
                ReasonSection(stringResource(R.string.import_reason_skipped_section), result.skippedReasons)
                ReasonSection(stringResource(R.string.import_reason_failed_section), result.failureReasons)
            } else {
                Text(
                    text = stringResource(R.string.import_result_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                Row(
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val extended = TuneUnsealThemeExt.colors
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = extended.success,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (result.imported > 0) {
                            stringResource(R.string.import_result_success, result.imported)
                        } else {
                            stringResource(R.string.import_empty_found_none)
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                CountsLine(result)
                ReasonSection(stringResource(R.string.import_reason_skipped_section), result.skippedReasons)
                ReasonSection(stringResource(R.string.import_reason_failed_section), result.failureReasons)
            }
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (result.isError && onRetry != null) {
                    TextButton(onClick = onRetry) {
                        Text(stringResource(R.string.action_retry))
                    }
                    Spacer(Modifier.width(8.dp))
                }
                if (result.kind == ImportResultUi.Kind.M3U && result.playlistId != null && !result.isError) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_done))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { onOpenPlaylist(result.playlistId) }) {
                        Text(stringResource(R.string.action_open_playlist))
                    }
                } else {
                    if (result.kind == ImportResultUi.Kind.SCAN && !result.isError) {
                        TextButton(onClick = onDismiss) {
                            Text(stringResource(R.string.action_done))
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = onViewLibrary) {
                            Text(stringResource(R.string.action_view_library))
                        }
                    } else {
                        Button(onClick = onDismiss) {
                            Text(stringResource(R.string.action_done))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CountsLine(result: ImportResultUi) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Row {
            Text(text = stringResource(R.string.import_result_skipped, result.skipped), style = MaterialTheme.typography.bodyMedium)
        }
        Row {
            Text(text = stringResource(R.string.import_result_failed, result.failed), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun TrackDetailsDialog(
    track: TrackUiModel,
    inspection: TrackInspectionUi,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.track_details_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CoverArt(seed = track.id, size = 56.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = track.localizedSubtitle(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                DetailLine(stringResource(R.string.track_details_filename), inspection.fileName)
                DetailLine(stringResource(R.string.track_details_format), inspection.format.uppercase())
                DetailLine(
                    stringResource(R.string.track_details_size),
                    Formatters.formatBytes(inspection.sizeBytes)
                        ?: stringResource(R.string.track_details_unknown),
                )
                DetailLine(stringResource(R.string.track_details_duration), Formatters.formatDuration(inspection.durationMs))
                DetailLine(
                    stringResource(R.string.track_details_source),
                    inspection.localSourceLabel ?: stringResource(
                        if (inspection.inTree) R.string.track_details_source_tree else R.string.track_details_source_single,
                    ),
                )
                DetailLine(
                    stringResource(R.string.track_details_lyrics),
                    when (inspection.lyricsSource) {
                        LyricsSourceUi.SIDECAR_LRC -> stringResource(R.string.track_details_lyrics_sidecar)
                        LyricsSourceUi.EMBEDDED -> stringResource(R.string.track_details_lyrics_embedded)
                        LyricsSourceUi.NONE -> stringResource(R.string.track_details_lyrics_none)
                    },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(88.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Multi-select top app bar shared by library / playlist / search lists. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionTopAppBar(
    selectedCount: Int,
    onClose: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onFavorite: () -> Unit,
    favoriteSelected: Boolean,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onSelectAll: () -> Unit,
    onDeselectAll: () -> Unit,
    allSelected: Boolean,
) {
    var menuOpen by remember { mutableStateOf(false) }
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        title = {
            Text(
                text = stringResource(R.string.selection_count, selectedCount),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        },
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.action_exit_selection),
                )
            }
        },
        actions = {
            IconButton(onClick = onAddToPlaylist) {
                Icon(
                    imageVector = Icons.Rounded.PlaylistAdd,
                    contentDescription = stringResource(R.string.selection_add_to_playlist_cd),
                )
            }
            IconButton(onClick = onFavorite) {
                Icon(
                    imageVector = if (favoriteSelected) Icons.Rounded.FavoriteBorder else Icons.Rounded.Favorite,
                    contentDescription = stringResource(
                        if (favoriteSelected) R.string.selection_unfavorite_cd else R.string.selection_favorite_cd,
                    ),
                )
            }
            if (onRemoveFromPlaylist != null) {
                IconButton(onClick = onRemoveFromPlaylist) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = stringResource(R.string.selection_remove_cd),
                    )
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.action_more),
                    )
                }
                androidx.compose.material3.DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (allSelected) R.string.action_deselect_all else R.string.action_select_all,
                                ),
                            )
                        },
                        onClick = {
                            menuOpen = false
                            if (allSelected) onDeselectAll() else onSelectAll()
                        },
                    )
                }
            }
        },
    )
}

/** Simple icon + title row used by disabled-selection lists. */
@Composable
fun ListHintRow(icon: ImageVector, text: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun LibraryMusicIconPlaceholder(size: Int = 24) {
    Icon(
        imageVector = Icons.Rounded.LibraryMusic,
        contentDescription = null,
        modifier = Modifier.size(size.dp),
        tint = MaterialTheme.colorScheme.onSurface,
    )
}
