package com.janeluo.tuneunseal.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.AlbumCard
import com.janeluo.tuneunseal.designsystem.component.ArtistRow
import com.janeluo.tuneunseal.designsystem.component.CenteredContent
import com.janeluo.tuneunseal.designsystem.component.EmptyState
import com.janeluo.tuneunseal.designsystem.component.ErrorState
import com.janeluo.tuneunseal.designsystem.component.SelectionTopAppBar
import com.janeluo.tuneunseal.designsystem.component.SkeletonRow
import com.janeluo.tuneunseal.designsystem.component.TrackRow
import com.janeluo.tuneunseal.designsystem.component.adaptiveGridCellSize
import com.janeluo.tuneunseal.designsystem.component.pageHorizontalPadding
import com.janeluo.tuneunseal.designsystem.component.rememberTrackSelectionState
import com.janeluo.tuneunseal.designsystem.model.AlbumUiModel
import com.janeluo.tuneunseal.designsystem.model.ArtistUiModel
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    tracks: List<TrackUiModel>,
    albums: List<AlbumUiModel>,
    artists: List<ArtistUiModel>,
    loading: Boolean,
    loadError: Boolean,
    scanning: Boolean,
    onRetry: () -> Unit,
    onSearch: () -> Unit,
    onOpenPlaylists: () -> Unit,
    onImportMusic: () -> Unit,
    onImportM3u: () -> Unit,
    onRescan: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onPlayTrack: (List<TrackUiModel>, TrackUiModel) -> Unit,
    onOpenTrack: (TrackUiModel, List<TrackUiModel>) -> Unit,
    onBatchAddToPlaylist: (List<String>) -> Unit,
    onBatchToggleFavorite: (List<String>) -> Unit,
    onSelectionActiveChange: (Boolean) -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    val selection = rememberTrackSelectionState()
    val songsListState: LazyListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val albumsGridState: LazyGridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }
    val artistsListState: LazyListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val selectedTracks = tracks.filter { selection.isSelected(it.id) }
    val allFavorite = selectedTracks.isNotEmpty() && selectedTracks.all { it.isFavorite }
    val pagePadding = pageHorizontalPadding()
    val gridCell = adaptiveGridCellSize()

    // Prune stale ids after list changes (e.g. batch unfavorite) and exit when empty.
    LaunchedEffect(tracks) {
        selection.retain(tracks.mapTo(HashSet()) { it.id })
    }
    LaunchedEffect(selection.isActive) { onSelectionActiveChange(selection.isActive) }
    DisposableEffect(Unit) { onDispose { onSelectionActiveChange(false) } }

    BackHandler(enabled = selection.isActive) { selection.clear() }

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
                    onSelectAll = { selection.select(tracks.map { it.id }) },
                    onDeselectAll = { selection.clear() },
                    allSelected = selection.selectedIds.size == tracks.size && tracks.isNotEmpty(),
                )
            } else {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    title = { Text(stringResource(R.string.title_library)) },
                    actions = {
                        IconButton(onClick = onOpenPlaylists) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                contentDescription = stringResource(R.string.action_open_playlists),
                            )
                        }
                        IconButton(onClick = onSearch) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = stringResource(R.string.action_search),
                            )
                        }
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
                                    text = { Text(stringResource(R.string.action_import_music)) },
                                    enabled = !scanning,
                                    onClick = {
                                        menuOpen = false
                                        onImportMusic()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_import_m3u)) },
                                    enabled = !scanning,
                                    onClick = {
                                        menuOpen = false
                                        onImportM3u()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_rescan)) },
                                    enabled = !scanning,
                                    onClick = {
                                        menuOpen = false
                                        onRescan()
                                    },
                                )
                            }
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (!selection.isActive) {
                PrimaryTabRow(selectedTabIndex = tab) {
                    Tab(
                        selected = tab == 0,
                        onClick = { tab = 0 },
                        text = { Text(stringResource(R.string.tab_songs)) },
                    )
                    Tab(
                        selected = tab == 1,
                        onClick = { tab = 1 },
                        text = { Text(stringResource(R.string.tab_albums)) },
                    )
                    Tab(
                        selected = tab == 2,
                        onClick = { tab = 2 },
                        text = { Text(stringResource(R.string.tab_artists)) },
                    )
                }
            }
            if (scanning) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .padding(horizontal = pagePadding),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = stringResource(R.string.library_scanning),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            when {
                loading -> Column { repeat(4) { SkeletonRow() } }
                loadError -> ErrorState(
                    title = stringResource(R.string.error_read_library_music),
                    description = stringResource(R.string.error_read_library_music_desc),
                    retryLabel = stringResource(R.string.action_retry),
                    onRetry = onRetry,
                )
                selection.isActive -> CenteredContent {
                    LazyColumn(
                        state = songsListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = pagePadding,
                            end = pagePadding,
                            bottom = 16.dp,
                        ),
                    ) {
                        items(tracks, key = { it.id }) { track ->
                            val selected = selection.isSelected(track.id)
                            TrackRow(
                                track = track,
                                selected = selected,
                                onClick = { selection.toggle(track.id) },
                                onLongClick = { selection.toggle(track.id) },
                            )
                        }
                    }
                }
                tab == 0 -> {
                    if (tracks.isEmpty()) {
                        EmptyState(
                            icon = Icons.Rounded.LibraryMusic,
                            title = stringResource(R.string.library_empty_songs),
                            description = stringResource(R.string.library_empty_songs_desc),
                            primaryLabel = stringResource(R.string.action_import_music),
                            onPrimary = onImportMusic,
                            secondaryLabel = stringResource(R.string.action_import_m3u),
                            onSecondary = onImportM3u,
                        )
                    } else {
                        CenteredContent {
                            LazyColumn(
                                state = songsListState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = pagePadding,
                                    end = pagePadding,
                                    bottom = 16.dp,
                                ),
                            ) {
                                items(tracks, key = { it.id }) { track ->
                                    TrackRow(
                                        track = track,
                                        selected = null,
                                        onClick = { onPlayTrack(tracks, track) },
                                        onLongClick = { selection.toggle(track.id) },
                                        onMore = { onOpenTrack(track, tracks) },
                                    )
                                }
                            }
                        }
                    }
                }
                tab == 1 -> {
                    if (albums.isEmpty()) {
                        EmptyState(
                            icon = Icons.Rounded.Album,
                            title = stringResource(R.string.library_empty_albums),
                            description = stringResource(R.string.library_empty_albums_desc),
                            primaryLabel = stringResource(R.string.action_import_music),
                            onPrimary = onImportMusic,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        CenteredContent {
                            LazyVerticalGrid(
                                state = albumsGridState,
                                columns = GridCells.Adaptive(minSize = gridCell),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = pagePadding,
                                    end = pagePadding,
                                    top = 12.dp,
                                    bottom = 24.dp,
                                ),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(albums, key = { it.name }) { album ->
                                    AlbumCard(album = album, onClick = { onOpenAlbum(album.name) })
                                }
                            }
                        }
                    }
                }
                else -> {
                    if (artists.isEmpty()) {
                        EmptyState(
                            icon = Icons.Rounded.Person,
                            title = stringResource(R.string.library_empty_artists),
                            description = stringResource(R.string.library_empty_artists_desc),
                            primaryLabel = stringResource(R.string.action_import_music),
                            onPrimary = onImportMusic,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        CenteredContent {
                            LazyColumn(
                                state = artistsListState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = pagePadding,
                                    end = pagePadding,
                                    top = 4.dp,
                                    bottom = 16.dp,
                                ),
                            ) {
                                items(artists, key = { it.name }) { artist ->
                                    ArtistRow(artist = artist, onClick = { onOpenArtist(artist.name) })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
