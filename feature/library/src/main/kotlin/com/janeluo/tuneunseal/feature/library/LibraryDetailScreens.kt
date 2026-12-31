package com.janeluo.tuneunseal.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.AlbumCard
import com.janeluo.tuneunseal.designsystem.component.CenteredContent
import com.janeluo.tuneunseal.designsystem.component.ConfirmDialog
import com.janeluo.tuneunseal.designsystem.component.CoverArt
import com.janeluo.tuneunseal.designsystem.component.EmptyState
import com.janeluo.tuneunseal.designsystem.component.ErrorState
import com.janeluo.tuneunseal.designsystem.component.SelectionTopAppBar
import com.janeluo.tuneunseal.designsystem.component.SectionHeader
import com.janeluo.tuneunseal.designsystem.component.SkeletonRow
import com.janeluo.tuneunseal.designsystem.component.TrackRow
import com.janeluo.tuneunseal.designsystem.component.TrackSelectionState
import com.janeluo.tuneunseal.designsystem.component.pageHorizontalPadding
import com.janeluo.tuneunseal.designsystem.component.rememberTrackSelectionState
import com.janeluo.tuneunseal.designsystem.component.totalDurationLabel
import com.janeluo.tuneunseal.designsystem.model.AlbumUiModel
import com.janeluo.tuneunseal.designsystem.model.ArtistUiModel
import com.janeluo.tuneunseal.designsystem.model.HistoryGroup
import com.janeluo.tuneunseal.designsystem.model.HistorySection
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel

/** Prune stale selected ids, report selection activity to the shell, reset on dispose. */
@Composable
private fun SelectionLifecycle(
    selection: TrackSelectionState,
    validIds: Collection<String>,
    onSelectionActiveChange: (Boolean) -> Unit,
) {
    val validSet = remember(validIds) { validIds.toHashSet() }
    LaunchedEffect(validSet) { selection.retain(validSet) }
    LaunchedEffect(selection.isActive) { onSelectionActiveChange(selection.isActive) }
    DisposableEffect(Unit) { onDispose { onSelectionActiveChange(false) } }
}

@Composable
private fun historyGroupLabel(group: HistoryGroup): String = stringResource(
    when (group) {
        HistoryGroup.TODAY -> R.string.history_group_today
        HistoryGroup.YESTERDAY -> R.string.history_group_yesterday
        HistoryGroup.THIS_WEEK -> R.string.history_group_this_week
        HistoryGroup.EARLIER -> R.string.history_group_earlier
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailTopBar(
    title: String,
    selection: TrackSelectionState,
    allTracks: List<TrackUiModel>,
    onBack: () -> Unit,
    onBatchAddToPlaylist: (List<String>) -> Unit,
    onBatchToggleFavorite: (List<String>) -> Unit,
    actions: @Composable () -> Unit,
) {
    val selectedTracks = allTracks.filter { selection.isSelected(it.id) }
    val allFavorite = selectedTracks.isNotEmpty() && selectedTracks.all { it.isFavorite }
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
            onSelectAll = { selection.select(allTracks.map { it.id }) },
            onDeselectAll = { selection.clear() },
            allSelected = selection.selectedIds.size == allTracks.size && allTracks.isNotEmpty(),
        )
    } else {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
            ),
            title = {
                Text(text = title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                    )
                }
            },
            actions = { actions() },
        )
    }
}

@Composable
fun AlbumDetailScreen(
    album: AlbumUiModel?,
    loading: Boolean,
    loadError: Boolean,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onRetry: () -> Unit,
    onPlayTrack: (List<TrackUiModel>, TrackUiModel) -> Unit,
    onOpenTrack: (TrackUiModel, List<TrackUiModel>) -> Unit,
    onBatchAddToPlaylist: (List<String>) -> Unit,
    onBatchToggleFavorite: (List<String>) -> Unit,
    onSelectionActiveChange: (Boolean) -> Unit,
) {
    val selection = rememberTrackSelectionState()
    val tracks = album?.tracks.orEmpty()
    val pagePadding = pageHorizontalPadding()
    SelectionLifecycle(selection, tracks.map { it.id }, onSelectionActiveChange)
    BackHandler(enabled = selection.isActive) { selection.clear() }
    Scaffold(
        topBar = {
            DetailTopBar(
                title = album?.name.orEmpty(),
                selection = selection,
                allTracks = tracks,
                onBack = onBack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
            ) {
                IconButton(onClick = onSearch) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.action_search),
                    )
                }
            }
        },
    ) { padding ->
        when {
            loading -> Column(Modifier.padding(padding)) { repeat(3) { SkeletonRow() } }
            loadError -> ErrorState(
                title = stringResource(R.string.error_read_album),
                description = stringResource(R.string.error_read_library_music_desc),
                retryLabel = stringResource(R.string.action_retry),
                onRetry = onRetry,
                modifier = Modifier.padding(padding),
            )
            album == null -> EmptyState(
                icon = Icons.Rounded.Album,
                title = stringResource(R.string.album_detail_empty),
                primaryLabel = stringResource(R.string.action_back),
                onPrimary = onBack,
                modifier = Modifier.padding(padding),
            )
            else -> CenteredContent(modifier = Modifier.padding(padding)) {
              LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                item(key = "header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = pagePadding, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CoverArt(seed = album.name, size = 160.dp, icon = Icons.Rounded.Album)
                        Spacer(Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = album.name,
                                style = MaterialTheme.typography.headlineSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = album.artist.ifBlank { stringResource(R.string.unknown_artist) },
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = stringResource(
                                    R.string.album_meta,
                                    album.trackCount,
                                    totalDurationLabel(album.totalDurationMs),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            FilledTonalButton(
                                onClick = { onBatchAddToPlaylist(tracks.map { it.id }) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlaylistAdd,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.action_add_to_playlist))
                            }
                        }
                    }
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
                            if (selection.isActive) selection.toggle(track.id) else {
                                selection.clear()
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

@Composable
fun ArtistDetailScreen(
    artist: ArtistUiModel?,
    loading: Boolean,
    loadError: Boolean,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onRetry: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onPlayTrack: (List<TrackUiModel>, TrackUiModel) -> Unit,
    onOpenTrack: (TrackUiModel, List<TrackUiModel>) -> Unit,
    onBatchAddToPlaylist: (List<String>) -> Unit,
    onBatchToggleFavorite: (List<String>) -> Unit,
    onSelectionActiveChange: (Boolean) -> Unit,
) {
    val selection = rememberTrackSelectionState()
    val tracks = artist?.tracks.orEmpty()
    val pagePadding = pageHorizontalPadding()
    SelectionLifecycle(selection, tracks.map { it.id }, onSelectionActiveChange)
    BackHandler(enabled = selection.isActive) { selection.clear() }
    Scaffold(
        topBar = {
            DetailTopBar(
                title = artist?.name.orEmpty(),
                selection = selection,
                allTracks = tracks,
                onBack = onBack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
            ) {
                IconButton(onClick = onSearch) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.action_search),
                    )
                }
            }
        },
    ) { padding ->
        when {
            loading -> Column(Modifier.padding(padding)) { repeat(3) { SkeletonRow() } }
            loadError -> ErrorState(
                title = stringResource(R.string.error_read_artist),
                description = stringResource(R.string.error_read_library_music_desc),
                retryLabel = stringResource(R.string.action_retry),
                onRetry = onRetry,
                modifier = Modifier.padding(padding),
            )
            artist == null -> EmptyState(
                icon = Icons.Rounded.Person,
                title = stringResource(R.string.artist_detail_empty),
                primaryLabel = stringResource(R.string.action_back),
                onPrimary = onBack,
                modifier = Modifier.padding(padding),
            )
            else -> CenteredContent(modifier = Modifier.padding(padding)) {
              LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                item(key = "header") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CoverArt(
                            seed = artist.name,
                            size = 96.dp,
                            icon = Icons.Rounded.Person,
                            circular = true,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = artist.name,
                            style = MaterialTheme.typography.headlineSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(
                                R.string.artist_meta,
                                artist.albumCount,
                                artist.trackCount,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                val albums = artist.albums
                if (albums.isNotEmpty()) {
                    item(key = "albums_header") {
                        SectionHeader(title = stringResource(R.string.artist_section_albums))
                    }
                    item(key = "albums_row") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            albums.forEach { album ->
                                AlbumCard(
                                    album = album,
                                    modifier = Modifier.width(140.dp),
                                    onClick = { onOpenAlbum(album.name) },
                                )
                            }
                        }
                    }
                }
                item(key = "songs_header") {
                    SectionHeader(title = stringResource(R.string.artist_section_songs))
                }
                if (tracks.isEmpty()) {
                    item(key = "empty") {
                        EmptyState(
                            icon = Icons.Rounded.Person,
                            title = stringResource(R.string.artist_detail_empty),
                        )
                    }
                } else {
                    items(tracks, key = { it.id }) { track ->
                        TrackRow(
                            track = track,
                            selected = if (selection.isActive) selection.isSelected(track.id) else null,
                            onClick = {
                                if (selection.isActive) selection.toggle(track.id) else onPlayTrack(tracks, track)
                            },
                            onLongClick = {
                                if (selection.isActive) selection.toggle(track.id) else {
                                    selection.clear()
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

@Composable
fun RecentScreen(
    sections: List<HistorySection>,
    loading: Boolean,
    loadError: Boolean,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onOpenLibrary: () -> Unit,
    onPlayTrack: (List<TrackUiModel>, TrackUiModel) -> Unit,
    onOpenTrack: (TrackUiModel, List<TrackUiModel>) -> Unit,
    onBatchAddToPlaylist: (List<String>) -> Unit,
    onBatchToggleFavorite: (List<String>) -> Unit,
    onClearHistory: () -> Unit,
    onSelectionActiveChange: (Boolean) -> Unit,
) {
    val selection = rememberTrackSelectionState()
    var menuOpen by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val tracks = remember(sections) { sections.flatMap { it.tracks } }
    val pagePadding = pageHorizontalPadding()
    SelectionLifecycle(selection, tracks.map { it.id }, onSelectionActiveChange)
    BackHandler(enabled = selection.isActive) { selection.clear() }
    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.recent_clear_confirm_title),
            message = stringResource(R.string.recent_clear_confirm_desc),
            confirmLabel = stringResource(R.string.action_clear),
            dismissLabel = stringResource(R.string.action_cancel),
            onConfirm = {
                confirmClear = false
                onClearHistory()
            },
            onDismiss = { confirmClear = false },
        )
    }
    Scaffold(
        topBar = {
            DetailTopBar(
                title = stringResource(R.string.title_recent),
                selection = selection,
                allTracks = tracks,
                onBack = onBack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
            ) {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = stringResource(R.string.action_more),
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_clear_recent)) },
                            enabled = tracks.isNotEmpty(),
                            onClick = {
                                menuOpen = false
                                confirmClear = true
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteSweep,
                                    contentDescription = null,
                                )
                            },
                        )
                    }
                }
            }
        },
    ) { padding ->
        when {
            loading -> Column(Modifier.padding(padding)) { repeat(3) { SkeletonRow() } }
            loadError -> ErrorState(
                title = stringResource(R.string.error_read_recent),
                description = stringResource(R.string.error_read_library_music_desc),
                retryLabel = stringResource(R.string.action_retry),
                onRetry = onRetry,
                modifier = Modifier.padding(padding),
            )
            tracks.isEmpty() -> EmptyState(
                icon = Icons.Rounded.History,
                title = stringResource(R.string.recent_empty_title),
                description = stringResource(R.string.recent_empty_desc),
                secondaryLabel = stringResource(R.string.action_go_library),
                onSecondary = onOpenLibrary,
                modifier = Modifier
                    .padding(padding)
                    .fillMaxWidth(),
            )
            else -> CenteredContent(modifier = Modifier.padding(padding)) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    sections.forEach { section ->
                        item(key = "group_${section.group}") {
                            SectionHeader(title = historyGroupLabel(section.group))
                        }
                        items(section.tracks, key = { it.id }) { track ->
                            TrackRow(
                                track = track,
                                selected = if (selection.isActive) selection.isSelected(track.id) else null,
                                onClick = {
                                    if (selection.isActive) selection.toggle(track.id) else onPlayTrack(tracks, track)
                                },
                                onLongClick = {
                                    if (selection.isActive) selection.toggle(track.id) else {
                                        selection.clear()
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

@Composable
fun FavoritesScreen(
    tracks: List<TrackUiModel>,
    loading: Boolean,
    loadError: Boolean,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onRetry: () -> Unit,
    onOpenLibrary: () -> Unit,
    onPlayTrack: (List<TrackUiModel>, TrackUiModel) -> Unit,
    onOpenTrack: (TrackUiModel, List<TrackUiModel>) -> Unit,
    onBatchAddToPlaylist: (List<String>) -> Unit,
    onBatchToggleFavorite: (List<String>) -> Unit,
    onSelectionActiveChange: (Boolean) -> Unit,
) {
    val selection = rememberTrackSelectionState()
    val pagePadding = pageHorizontalPadding()
    SelectionLifecycle(selection, tracks.map { it.id }, onSelectionActiveChange)
    BackHandler(enabled = selection.isActive) { selection.clear() }
    Scaffold(
        topBar = {
            DetailTopBar(
                title = stringResource(R.string.title_favorites),
                selection = selection,
                allTracks = tracks,
                onBack = onBack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
            ) {
                IconButton(onClick = onSearch) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.action_search),
                    )
                }
            }
        },
    ) { padding ->
        when {
            loading -> Column(Modifier.padding(padding)) { repeat(3) { SkeletonRow() } }
            loadError -> ErrorState(
                title = stringResource(R.string.error_read_favorites),
                description = stringResource(R.string.error_read_library_music_desc),
                retryLabel = stringResource(R.string.action_retry),
                onRetry = onRetry,
                modifier = Modifier.padding(padding),
            )
            tracks.isEmpty() -> EmptyState(
                icon = Icons.Rounded.FavoriteBorder,
                title = stringResource(R.string.favorites_empty_title),
                description = stringResource(R.string.favorites_empty_desc),
                secondaryLabel = stringResource(R.string.action_go_library),
                onSecondary = onOpenLibrary,
                modifier = Modifier
                    .padding(padding)
                    .fillMaxWidth(),
            )
            else -> CenteredContent(modifier = Modifier.padding(padding)) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = pagePadding,
                        end = pagePadding,
                        bottom = 16.dp,
                    ),
                ) {
                    item(key = "overview") {
                        Text(
                            text = stringResource(
                                R.string.favorites_overview,
                                tracks.size,
                                totalDurationLabel(tracks.sumOf { it.durationMs }),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                    items(tracks, key = { it.id }) { track ->
                        TrackRow(
                            track = track,
                            selected = if (selection.isActive) selection.isSelected(track.id) else null,
                            onClick = {
                                if (selection.isActive) selection.toggle(track.id) else onPlayTrack(tracks, track)
                            },
                            onLongClick = {
                                if (selection.isActive) selection.toggle(track.id) else {
                                    selection.clear()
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
