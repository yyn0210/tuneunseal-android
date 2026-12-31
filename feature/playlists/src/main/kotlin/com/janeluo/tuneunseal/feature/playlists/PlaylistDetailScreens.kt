package com.janeluo.tuneunseal.feature.playlists

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.CenteredContent
import com.janeluo.tuneunseal.designsystem.component.ConfirmDialog
import com.janeluo.tuneunseal.designsystem.component.CoverArt
import com.janeluo.tuneunseal.designsystem.component.EmptyState
import com.janeluo.tuneunseal.designsystem.component.ErrorState
import com.janeluo.tuneunseal.designsystem.component.ListHintRow
import com.janeluo.tuneunseal.designsystem.component.PlaylistNameDialog
import com.janeluo.tuneunseal.designsystem.component.SelectionTopAppBar
import com.janeluo.tuneunseal.designsystem.component.SkeletonRow
import com.janeluo.tuneunseal.designsystem.component.TrackRow
import com.janeluo.tuneunseal.designsystem.component.localizedSubtitle
import com.janeluo.tuneunseal.designsystem.component.pageHorizontalPadding
import com.janeluo.tuneunseal.designsystem.component.rememberTrackSelectionState
import com.janeluo.tuneunseal.designsystem.component.totalDurationLabel
import com.janeluo.tuneunseal.designsystem.format.Formatters
import com.janeluo.tuneunseal.designsystem.model.PlaylistUiModel
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    playlist: PlaylistUiModel?,
    tracks: List<TrackUiModel>,
    existingNames: List<String>,
    loading: Boolean,
    loadError: Boolean,
    exporting: Boolean,
    onBack: () -> Unit,
    onRenamePlaylist: (String, String, (String?) -> Unit) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    onExportM3u: () -> Unit,
    onAddTracks: () -> Unit,
    onPlayTrack: (List<TrackUiModel>, TrackUiModel) -> Unit,
    onOpenTrack: (TrackUiModel, List<TrackUiModel>) -> Unit,
    onRemoveTracks: (List<String>) -> Unit,
    onBatchAddToPlaylist: (List<String>) -> Unit,
    onBatchToggleFavorite: (List<String>) -> Unit,
    onRetry: () -> Unit,
    onSelectionActiveChange: (Boolean) -> Unit,
) {
    val selection = rememberTrackSelectionState()
    var menuOpen by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var renameSaving by remember { mutableStateOf(false) }
    var renameError by remember { mutableStateOf<String?>(null) }
    var showDelete by remember { mutableStateOf(false) }
    val selectedTracks = tracks.filter { selection.isSelected(it.id) }
    val allFavorite = selectedTracks.isNotEmpty() && selectedTracks.all { it.isFavorite }
    val pagePadding = pageHorizontalPadding()
    val largeFont = LocalDensity.current.fontScale > 1.3f

    // Prune removed tracks from a selection and report activity to the shell
    // so bottom navigation hides while selecting.
    LaunchedEffect(tracks) {
        selection.retain(tracks.mapTo(HashSet()) { it.id })
    }
    LaunchedEffect(selection.isActive) { onSelectionActiveChange(selection.isActive) }
    DisposableEffect(Unit) { onDispose { onSelectionActiveChange(false) } }

    BackHandler(enabled = selection.isActive) { selection.clear() }

    if (showRename && playlist != null) {
        PlaylistNameDialog(
            title = stringResource(R.string.playlist_rename_title),
            confirmLabel = stringResource(R.string.action_save),
            initialName = playlist.name,
            existingNames = existingNames,
            excludeName = playlist.name,
            isSaving = renameSaving,
            externalError = renameError,
            onConfirm = { name ->
                renameSaving = true
                renameError = null
                onRenamePlaylist(playlist.id, name) { error ->
                    renameSaving = false
                    if (error == null) {
                        showRename = false
                        renameError = null
                    } else {
                        renameError = error
                    }
                }
            },
            onDismiss = {
                showRename = false
                renameError = null
            },
        )
    }
    if (showDelete && playlist != null) {
        ConfirmDialog(
            title = stringResource(R.string.playlist_delete_confirm_title),
            message = stringResource(
                R.string.playlist_delete_confirm_desc,
                playlist.name,
                playlist.trackCount,
            ),
            confirmLabel = stringResource(R.string.action_delete_playlist),
            dismissLabel = stringResource(R.string.action_cancel),
            onConfirm = {
                showDelete = false
                onDeletePlaylist(playlist.id)
            },
            onDismiss = { showDelete = false },
        )
    }

    Scaffold(
        topBar = {
            if (selection.isActive) {
                SelectionTopAppBar(
                    selectedCount = selection.selectedIds.size,
                    onClose = { selection.clear() },
                    onAddToPlaylist = {
                        val ids = selection.selectedIds.toList()
                        selection.clear()
                        onBatchAddToPlaylist(ids)
                    },
                    onFavorite = {
                        val ids = selection.selectedIds.toList()
                        selection.clear()
                        onBatchToggleFavorite(ids)
                    },
                    favoriteSelected = allFavorite,
                    onRemoveFromPlaylist = {
                        val ids = selection.selectedIds.toList()
                        selection.clear()
                        onRemoveTracks(ids)
                    },
                    onSelectAll = { selection.select(tracks.map { it.id }) },
                    onDeselectAll = { selection.clear() },
                    allSelected = selection.selectedIds.size == tracks.size && tracks.isNotEmpty(),
                )
            } else {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    title = {
                        Text(
                            text = playlist?.name.orEmpty(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.action_back),
                            )
                        }
                    },
                    actions = {
                        if (playlist != null) {
                            Box {
                                IconButton(onClick = { menuOpen = true }) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreVert,
                                        contentDescription = stringResource(R.string.action_more),
                                    )
                                }
                                DropdownMenu(
                                    expanded = menuOpen,
                                    onDismissRequest = { menuOpen = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_rename_playlist)) },
                                        onClick = {
                                            menuOpen = false
                                            renameError = null
                                            showRename = true
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = stringResource(R.string.action_delete_playlist),
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        },
                                        onClick = {
                                            menuOpen = false
                                            showDelete = true
                                        },
                                    )
                                }
                            }
                        }
                    },
                )
            }
        },
    ) { padding ->
        when {
            loading -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                repeat(4) { SkeletonRow() }
            }
            loadError -> CenteredContent(modifier = Modifier.padding(padding)) {
                ErrorState(
                    title = stringResource(R.string.error_read_playlist),
                    description = stringResource(R.string.error_read_library_music_desc),
                    retryLabel = stringResource(R.string.action_retry),
                    onRetry = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            playlist == null -> CenteredContent(modifier = Modifier.padding(padding)) {
                EmptyState(
                    icon = Icons.Rounded.MusicNote,
                    title = stringResource(R.string.error_playlist_not_found),
                    secondaryLabel = stringResource(R.string.action_back_to_playlists),
                    onSecondary = onBack,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            else -> CenteredContent(modifier = Modifier.padding(padding)) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = pagePadding,
                        end = pagePadding,
                        bottom = 16.dp,
                    ),
                ) {
                item(key = "header") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp, bottom = 8.dp),
                    ) {
                        Text(
                            text = playlist.name,
                            style = MaterialTheme.typography.headlineMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(
                                R.string.playlist_detail_meta,
                                playlist.trackCount,
                                totalDurationLabel(playlist.totalDurationMs),
                                Formatters.formatDate(playlist.createdAtMs),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        val addButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                            FilledTonalButton(
                                onClick = onAddTracks,
                                modifier = buttonModifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.action_add_tracks))
                            }
                        }
                        val exportButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                            OutlinedButton(
                                onClick = onExportM3u,
                                enabled = !exporting,
                                modifier = buttonModifier.heightIn(min = 48.dp),
                            ) {
                                if (exporting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.FileDownload,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    stringResource(
                                        if (exporting) R.string.m3u_exporting else R.string.action_export_m3u,
                                    ),
                                )
                            }
                        }
                        // At 200% font the two labels no longer fit side by side;
                        // stack them full-width instead of clipping the export label.
                        if (largeFont) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                addButton(Modifier.fillMaxWidth())
                                exportButton(Modifier.fillMaxWidth())
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                addButton(Modifier)
                                exportButton(Modifier)
                            }
                        }
                    }
                }
                if (tracks.isEmpty()) {
                    item(key = "empty") {
                        EmptyState(
                            icon = Icons.Rounded.MusicNote,
                            title = stringResource(R.string.playlist_detail_empty_title),
                            description = stringResource(R.string.playlist_detail_empty_desc),
                            primaryLabel = stringResource(R.string.action_add_tracks),
                            onPrimary = onAddTracks,
                        )
                    }
                } else {
                    item(key = "hint") {
                        ListHintRow(
                            icon = Icons.Rounded.Info,
                            text = stringResource(R.string.playlist_select_hint),
                        )
                    }
                    itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                        TrackRow(
                            track = track,
                            index = index + 1,
                            selected = if (selection.isActive) selection.isSelected(track.id) else null,
                            onClick = {
                                if (selection.isActive) selection.toggle(track.id) else onPlayTrack(tracks, track)
                            },
                            onLongClick = {
                                if (selection.isActive) {
                                    selection.toggle(track.id)
                                } else {
                                    selection.toggle(track.id)
                                }
                            },
                            onMore = if (selection.isActive) null else ({ onOpenTrack(track, tracks) }),
                        )
                    }
                }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddTracksScreen(
    playlist: PlaylistUiModel?,
    existingIds: Set<String>,
    allTracks: List<TrackUiModel>,
    onBack: () -> Unit,
    onImportMusic: () -> Unit,
    onAdd: (List<String>) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val selectedSaver = listSaver<List<String>, String>(
        save = { it },
        restore = { it },
    )
    var selected by rememberSaveable(stateSaver = selectedSaver) {
        mutableStateOf(emptyList<String>())
    }
    val pagePadding = pageHorizontalPadding()
    val q = query.trim()
    val filtered = if (q.isEmpty()) {
        allTracks
    } else {
        allTracks.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.artist.contains(q, ignoreCase = true) ||
                it.album.contains(q, ignoreCase = true)
        }
    }
    // Back peels one layer at a time: selection -> query -> leave.
    BackHandler {
        when {
            selected.isNotEmpty() -> selected = emptyList()
            query.isNotEmpty() -> query = ""
            else -> onBack()
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                title = { Text(stringResource(R.string.title_add_tracks)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                actions = {
                    TextButton(
                        onClick = { onAdd(selected) },
                        enabled = selected.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.add_tracks_action, selected.size))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.add_tracks_search_placeholder)) },
                leadingIcon = {
                    Icon(imageVector = Icons.Rounded.Search, contentDescription = null)
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = pagePadding, vertical = 8.dp),
            )
            when {
                allTracks.isEmpty() -> CenteredContent {
                    EmptyState(
                        icon = Icons.Rounded.MusicNote,
                        title = stringResource(R.string.add_tracks_empty_library),
                        description = stringResource(R.string.add_tracks_empty_library_desc),
                        primaryLabel = stringResource(R.string.action_import_music),
                        onPrimary = onImportMusic,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                filtered.isEmpty() -> CenteredContent {
                    EmptyState(
                        icon = Icons.Rounded.Search,
                        title = stringResource(R.string.add_tracks_no_match),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                else -> CenteredContent {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = pagePadding,
                            end = pagePadding,
                            bottom = 16.dp,
                        ),
                    ) {
                        items(filtered, key = { it.id }) { track ->
                            val already = track.id in existingIds
                            val checked = !already && track.id in selected
                            AddTrackRow(
                                track = track,
                                checked = checked,
                                alreadyAdded = already,
                                onToggle = {
                                    if (!already) {
                                        selected = if (track.id in selected) {
                                            selected - track.id
                                        } else {
                                            selected + track.id
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddTrackRow(
    track: TrackUiModel,
    checked: Boolean,
    alreadyAdded: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .toggleable(
                value = checked,
                enabled = !alreadyAdded,
                role = Role.Checkbox,
                onValueChange = { onToggle() },
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            Checkbox(checked = checked, onCheckedChange = null, enabled = !alreadyAdded)
        }
        CoverArt(seed = track.id, size = 44.dp)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (alreadyAdded) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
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
        Spacer(Modifier.width(8.dp))
        if (alreadyAdded) {
            Text(
                text = stringResource(R.string.add_tracks_already_added),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp),
            )
        } else {
            Text(
                text = Formatters.formatDuration(track.durationMs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp),
            )
        }
    }
}
