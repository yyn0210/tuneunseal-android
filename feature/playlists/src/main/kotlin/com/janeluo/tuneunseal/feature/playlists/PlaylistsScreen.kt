package com.janeluo.tuneunseal.feature.playlists

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.CenteredContent
import com.janeluo.tuneunseal.designsystem.component.ConfirmDialog
import com.janeluo.tuneunseal.designsystem.component.EmptyState
import com.janeluo.tuneunseal.designsystem.component.ErrorState
import com.janeluo.tuneunseal.designsystem.component.PlaylistNameDialog
import com.janeluo.tuneunseal.designsystem.component.PlaylistRow
import com.janeluo.tuneunseal.designsystem.component.SkeletonRow
import com.janeluo.tuneunseal.designsystem.component.pageHorizontalPadding
import com.janeluo.tuneunseal.designsystem.component.playlistSubtitle
import com.janeluo.tuneunseal.designsystem.model.PlaylistUiModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistsScreen(
    playlists: List<PlaylistUiModel>,
    loading: Boolean,
    loadError: Boolean,
    onRetry: () -> Unit,
    onSearch: () -> Unit,
    onImportM3u: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onCreatePlaylist: (String, (String?, String?) -> Unit) -> Unit,
    onRenamePlaylist: (String, String, (String?) -> Unit) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    onExportPlaylist: (String) -> Unit,
    importingM3u: Boolean = false,
    onBack: (() -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    var createSaving by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<PlaylistUiModel?>(null) }
    var renameSaving by remember { mutableStateOf(false) }
    var renameError by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<PlaylistUiModel?>(null) }
    val existingNames = playlists.map { it.name }
    val pagePadding = pageHorizontalPadding()

    if (showCreate) {
        PlaylistNameDialog(
            title = stringResource(R.string.playlist_create_title),
            confirmLabel = stringResource(R.string.action_create),
            initialName = "",
            existingNames = existingNames,
            isSaving = createSaving,
            externalError = createError,
            onConfirm = { name ->
                createSaving = true
                createError = null
                onCreatePlaylist(name) { error, _ ->
                    createSaving = false
                    if (error == null) {
                        showCreate = false
                        createError = null
                    } else {
                        createError = error
                    }
                }
            },
            onDismiss = {
                showCreate = false
                createError = null
            },
        )
    }
    renameTarget?.let { target ->
        PlaylistNameDialog(
            title = stringResource(R.string.playlist_rename_title),
            confirmLabel = stringResource(R.string.action_save),
            initialName = target.name,
            existingNames = existingNames,
            excludeName = target.name,
            isSaving = renameSaving,
            externalError = renameError,
            onConfirm = { name ->
                renameSaving = true
                renameError = null
                onRenamePlaylist(target.id, name) { error ->
                    renameSaving = false
                    if (error == null) {
                        renameTarget = null
                        renameError = null
                    } else {
                        renameError = error
                    }
                }
            },
            onDismiss = {
                renameTarget = null
                renameError = null
            },
        )
    }
    deleteTarget?.let { target ->
        ConfirmDialog(
            title = stringResource(R.string.playlist_delete_confirm_title),
            message = stringResource(
                R.string.playlist_delete_confirm_desc,
                target.name,
                target.trackCount,
            ),
            confirmLabel = stringResource(R.string.action_delete_playlist),
            dismissLabel = stringResource(R.string.action_cancel),
            onConfirm = {
                deleteTarget = null
                onDeletePlaylist(target.id)
            },
            onDismiss = { deleteTarget = null },
        )
    }

    val newPlaylistLabel = stringResource(R.string.action_new_playlist)
    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                title = { Text(stringResource(R.string.title_playlists)) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.action_back),
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onSearch) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = stringResource(R.string.action_search),
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { menuOpen = true },
                            enabled = !importingM3u,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = stringResource(R.string.action_more),
                            )
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_import_m3u)) },
                                onClick = {
                                    menuOpen = false
                                    onImportM3u()
                                },
                            )
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (!loading && !loadError && playlists.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = {
                        if (!importingM3u) {
                            createError = null
                            showCreate = true
                        }
                    },
                    icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                    text = { Text(newPlaylistLabel) },
                    modifier = Modifier.semantics { contentDescription = newPlaylistLabel },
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
                repeat(3) { SkeletonRow() }
            }
            loadError -> CenteredContent(modifier = Modifier.padding(padding)) {
                ErrorState(
                    title = stringResource(R.string.error_read_playlists),
                    description = stringResource(R.string.error_read_playlists_desc),
                    retryLabel = stringResource(R.string.action_retry),
                    onRetry = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            playlists.isEmpty() -> CenteredContent(modifier = Modifier.padding(padding)) {
                EmptyState(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    title = stringResource(R.string.playlist_empty_title),
                    description = stringResource(R.string.playlist_empty_desc),
                    primaryLabel = stringResource(R.string.action_new_playlist),
                    onPrimary = {
                        createError = null
                        showCreate = true
                    },
                    secondaryLabel = stringResource(R.string.action_import_m3u),
                    onSecondary = if (importingM3u) null else onImportM3u,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            else -> CenteredContent(modifier = Modifier.padding(padding)) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = pagePadding,
                        end = pagePadding,
                        bottom = 96.dp,
                    ),
                ) {
                    items(playlists, key = { it.id }) { playlist ->
                        var rowMenu by remember(playlist.id) { mutableStateOf(false) }
                        Box {
                            PlaylistRow(
                                name = playlist.name,
                                subtitle = playlistSubtitle(playlist.trackCount, playlist.totalDurationMs),
                                onClick = { onOpenPlaylist(playlist.id) },
                                onMore = { rowMenu = true },
                            )
                            DropdownMenu(expanded = rowMenu, onDismissRequest = { rowMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_rename_playlist)) },
                                    onClick = {
                                        rowMenu = false
                                        renameError = null
                                        renameTarget = playlist
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_export_m3u)) },
                                    onClick = {
                                        rowMenu = false
                                        onExportPlaylist(playlist.id)
                                    },
                                    enabled = !importingM3u,
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = stringResource(R.string.action_delete_playlist),
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    },
                                    onClick = {
                                        rowMenu = false
                                        deleteTarget = playlist
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
