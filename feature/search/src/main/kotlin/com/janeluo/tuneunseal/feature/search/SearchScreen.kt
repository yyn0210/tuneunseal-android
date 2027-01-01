package com.janeluo.tuneunseal.feature.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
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
import com.janeluo.tuneunseal.designsystem.model.SearchFilter
import com.janeluo.tuneunseal.designsystem.model.SearchResults
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel
import com.janeluo.tuneunseal.designsystem.model.searchLibrary
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    allTracks: List<TrackUiModel>,
    allAlbums: List<AlbumUiModel>,
    allArtists: List<ArtistUiModel>,
    loading: Boolean,
    loadError: Boolean,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onPlayTrack: (List<TrackUiModel>, TrackUiModel) -> Unit,
    onOpenTrack: (TrackUiModel, List<TrackUiModel>) -> Unit,
    onBatchAddToPlaylist: (List<String>) -> Unit,
    onBatchToggleFavorite: (List<String>) -> Unit,
    onSelectionActiveChange: (Boolean) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var debounced by remember { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(SearchFilter.ALL) }
    val selection = rememberTrackSelectionState()
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val imeVisible = WindowInsets.isImeVisible
    val pagePadding = pageHorizontalPadding()
    val gridCell = adaptiveGridCellSize()

    LaunchedEffect(query) {
        if (query.isEmpty()) {
            debounced = ""
        } else {
            delay(250)
            debounced = query
        }
    }
    LaunchedEffect(Unit) {
        if (query.isEmpty()) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    val active = debounced.trim()
    val results: SearchResults = remember(active, allTracks, allAlbums, allArtists) {
        searchLibrary(allTracks, allAlbums, allArtists, active)
    }
    val hasResults = !results.isEmpty
    val allSelectedTracks = results.tracks
    val selectedTracks = allSelectedTracks.filter { selection.isSelected(it.id) }
    val allFavorite = selectedTracks.isNotEmpty() && selectedTracks.all { it.isFavorite }

    // Rotation-safe and list-pruned selection; report activity to the shell.
    LaunchedEffect(results.tracks) {
        selection.retain(results.tracks.mapTo(HashSet()) { it.id })
    }
    LaunchedEffect(selection.isActive) { onSelectionActiveChange(selection.isActive) }
    DisposableEffect(Unit) { onDispose { onSelectionActiveChange(false) } }

    val clearQuery: () -> Unit = {
        query = ""
        debounced = ""
    }
    val exitSearch: () -> Unit = {
        focusManager.clearFocus()
        keyboardController?.hide()
        onBack()
    }

    // Baseline §1.5/§2.6: multi-select -> collapse keyboard -> leave search.
    // Returning never clears the query; only the clear button does.
    BackHandler {
        when {
            selection.isActive -> selection.clear()
            imeVisible -> {
                focusManager.clearFocus()
                keyboardController?.hide()
            }
            else -> exitSearch()
        }
    }

    Scaffold(
        topBar = {
            if (selection.isActive && filter != SearchFilter.ALBUMS && filter != SearchFilter.ARTISTS) {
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
                    onSelectAll = { selection.select(allSelectedTracks.map { it.id }) },
                    onDeselectAll = { selection.clear() },
                    allSelected = selection.selectedIds.size == allSelectedTracks.size &&
                        allSelectedTracks.isNotEmpty(),
                )
            } else {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    navigationIcon = {
                        IconButton(onClick = exitSearch) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.action_back),
                            )
                        }
                    },
                    title = {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text(stringResource(R.string.search_placeholder)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                },
                            ),
                            trailingIcon = if (query.isNotEmpty()) {
                                {
                                    IconButton(onClick = clearQuery) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.action_clear_search),
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester),
                        )
                    },
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            when {
                loadError -> ErrorState(
                    title = stringResource(R.string.error_search),
                    description = stringResource(R.string.error_search_desc),
                    retryLabel = stringResource(R.string.action_retry),
                    onRetry = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                )
                active.isEmpty() && !loading -> EmptyState(
                    icon = Icons.Rounded.Search,
                    title = stringResource(R.string.search_idle_title),
                    description = stringResource(R.string.search_idle_desc),
                    modifier = Modifier.fillMaxWidth(),
                )
                loading -> Column {
                    repeat(3) { SkeletonRow() }
                }
                !hasResults -> EmptyState(
                    icon = Icons.Rounded.Search,
                    title = stringResource(R.string.search_no_results, active),
                    description = stringResource(R.string.search_no_results_desc),
                    secondaryLabel = stringResource(R.string.action_clear_search),
                    onSecondary = clearQuery,
                    modifier = Modifier.fillMaxWidth(),
                )
                else -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = pagePadding),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = filter == SearchFilter.ALL,
                            onClick = { filter = SearchFilter.ALL },
                            label = { Text(stringResource(R.string.search_filter_all)) },
                        )
                        FilterChip(
                            selected = filter == SearchFilter.TRACKS,
                            onClick = { filter = SearchFilter.TRACKS },
                            label = { Text(stringResource(R.string.search_filter_tracks)) },
                        )
                        FilterChip(
                            selected = filter == SearchFilter.ALBUMS,
                            onClick = { filter = SearchFilter.ALBUMS },
                            label = { Text(stringResource(R.string.search_filter_albums)) },
                        )
                        FilterChip(
                            selected = filter == SearchFilter.ARTISTS,
                            onClick = { filter = SearchFilter.ARTISTS },
                            label = { Text(stringResource(R.string.search_filter_artists)) },
                        )
                    }
                    when (filter) {
                        SearchFilter.ALL -> CenteredContent {
                            SearchAllResults(
                                results = results,
                                highlight = active,
                                selectionActive = selection.isActive,
                                isSelected = { selection.isSelected(it) },
                                pagePadding = pagePadding,
                                gridCell = gridCell,
                                onPlayTrack = onPlayTrack,
                                onOpenTrack = onOpenTrack,
                                onToggleTrack = { selection.toggle(it) },
                                onOpenAlbum = onOpenAlbum,
                                onOpenArtist = onOpenArtist,
                                onShowTracks = { filter = SearchFilter.TRACKS },
                                onShowAlbums = { filter = SearchFilter.ALBUMS },
                                onShowArtists = { filter = SearchFilter.ARTISTS },
                            )
                        }
                        SearchFilter.TRACKS -> if (results.tracks.isEmpty()) {
                            SearchCategoryEmpty(
                                title = stringResource(R.string.search_no_results, active),
                                onClear = clearQuery,
                                onShowAll = { filter = SearchFilter.ALL },
                            )
                        } else {
                            CenteredContent {
                                TrackResultsList(
                                    tracks = results.tracks,
                                    highlight = active,
                                    selectionActive = selection.isActive,
                                    isSelected = { selection.isSelected(it) },
                                    pagePadding = pagePadding,
                                    onPlayTrack = onPlayTrack,
                                    onOpenTrack = onOpenTrack,
                                    onToggleTrack = { selection.toggle(it) },
                                )
                            }
                        }
                        SearchFilter.ALBUMS -> if (results.albums.isEmpty()) {
                            SearchCategoryEmpty(
                                title = stringResource(R.string.search_no_results, active),
                                onClear = clearQuery,
                                onShowAll = { filter = SearchFilter.ALL },
                            )
                        } else {
                            CenteredContent {
                                AlbumResultsGrid(
                                    albums = results.albums,
                                    pagePadding = pagePadding,
                                    gridCell = gridCell,
                                    onOpenAlbum = onOpenAlbum,
                                )
                            }
                        }
                        SearchFilter.ARTISTS -> if (results.artists.isEmpty()) {
                            SearchCategoryEmpty(
                                title = stringResource(R.string.search_no_results, active),
                                onClear = clearQuery,
                                onShowAll = { filter = SearchFilter.ALL },
                            )
                        } else {
                            CenteredContent {
                                ArtistResultsList(
                                    artists = results.artists,
                                    pagePadding = pagePadding,
                                    onOpenArtist = onOpenArtist,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Category-filtered empty state (never a blank page) with clear/show-all escapes. */
@Composable
private fun SearchCategoryEmpty(
    title: String,
    onClear: () -> Unit,
    onShowAll: () -> Unit,
) {
    EmptyState(
        icon = Icons.Rounded.Search,
        title = title,
        description = stringResource(R.string.search_category_empty_desc),
        primaryLabel = stringResource(R.string.search_show_all),
        onPrimary = onShowAll,
        secondaryLabel = stringResource(R.string.action_clear_search),
        onSecondary = onClear,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun TrackResultsList(
    tracks: List<TrackUiModel>,
    highlight: String,
    selectionActive: Boolean,
    isSelected: (String) -> Boolean,
    pagePadding: androidx.compose.ui.unit.Dp,
    onPlayTrack: (List<TrackUiModel>, TrackUiModel) -> Unit,
    onOpenTrack: (TrackUiModel, List<TrackUiModel>) -> Unit,
    onToggleTrack: (String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = pagePadding,
            end = pagePadding,
            top = 4.dp,
            bottom = 16.dp,
        ),
    ) {
        items(tracks.size, key = { tracks[it].id }) { index ->
            val track = tracks[index]
            TrackRow(
                track = track,
                highlight = highlight,
                selected = if (selectionActive) isSelected(track.id) else null,
                onClick = {
                    if (selectionActive) onToggleTrack(track.id) else onPlayTrack(tracks, track)
                },
                onLongClick = { onToggleTrack(track.id) },
                onMore = if (selectionActive) null else ({ onOpenTrack(track, tracks) }),
            )
        }
    }
}

@Composable
private fun AlbumResultsGrid(
    albums: List<AlbumUiModel>,
    pagePadding: androidx.compose.ui.unit.Dp,
    gridCell: androidx.compose.ui.unit.Dp,
    onOpenAlbum: (String) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = gridCell),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = pagePadding,
            end = pagePadding,
            top = 12.dp,
            bottom = 16.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(albums.size, key = { albums[it].name }) { index ->
            val album = albums[index]
            AlbumCard(album = album, onClick = { onOpenAlbum(album.name) })
        }
    }
}

@Composable
private fun ArtistResultsList(
    artists: List<ArtistUiModel>,
    pagePadding: androidx.compose.ui.unit.Dp,
    onOpenArtist: (String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = pagePadding,
            end = pagePadding,
            top = 4.dp,
            bottom = 16.dp,
        ),
    ) {
        items(artists.size, key = { artists[it].name }) { index ->
            val artist = artists[index]
            ArtistRow(artist = artist, onClick = { onOpenArtist(artist.name) })
        }
    }
}

@Composable
private fun SearchAllResults(
    results: SearchResults,
    highlight: String,
    selectionActive: Boolean,
    isSelected: (String) -> Boolean,
    pagePadding: androidx.compose.ui.unit.Dp,
    gridCell: androidx.compose.ui.unit.Dp,
    onPlayTrack: (List<TrackUiModel>, TrackUiModel) -> Unit,
    onOpenTrack: (TrackUiModel, List<TrackUiModel>) -> Unit,
    onToggleTrack: (String) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onShowTracks: () -> Unit,
    onShowAlbums: () -> Unit,
    onShowArtists: () -> Unit,
) {
    val shownTracks = results.tracks.take(3)
    val shownAlbums = results.albums.take(4)
    val shownArtists = results.artists.take(3)
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = gridCell),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = pagePadding,
            end = pagePadding,
            top = 4.dp,
            bottom = 16.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (shownTracks.isNotEmpty()) {
            item(key = "tracks_header", span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.search_section_tracks),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() },
                    )
                    if (results.tracks.size > shownTracks.size) {
                        TextButton(onClick = onShowTracks) {
                            Text(
                                stringResource(R.string.search_view_all_count, results.tracks.size),
                            )
                        }
                    }
                }
            }
            items(shownTracks.size, key = { "track_${shownTracks[it].id}" }, span = { GridItemSpan(maxLineSpan) }) { index ->
                val track = shownTracks[index]
                TrackRow(
                    track = track,
                    highlight = highlight,
                    selected = if (selectionActive) isSelected(track.id) else null,
                    onClick = {
                        if (selectionActive) onToggleTrack(track.id) else onPlayTrack(shownTracks, track)
                    },
                    onLongClick = { onToggleTrack(track.id) },
                    onMore = if (selectionActive) null else ({ onOpenTrack(track, shownTracks) }),
                )
            }
        }
        if (shownAlbums.isNotEmpty()) {
            item(key = "albums_header", span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.search_section_albums),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() },
                    )
                    if (results.albums.size > shownAlbums.size) {
                        TextButton(onClick = onShowAlbums) {
                            Text(
                                stringResource(R.string.search_view_all_count, results.albums.size),
                            )
                        }
                    }
                }
            }
            items(shownAlbums.size, key = { "album_${shownAlbums[it].name}" }) { index ->
                val album = shownAlbums[index]
                AlbumCard(album = album, onClick = { onOpenAlbum(album.name) })
            }
        }
        if (shownArtists.isNotEmpty()) {
            item(key = "artists_header", span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.search_section_artists),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() },
                    )
                    if (results.artists.size > shownArtists.size) {
                        TextButton(onClick = onShowArtists) {
                            Text(
                                stringResource(R.string.search_view_all_count, results.artists.size),
                            )
                        }
                    }
                }
            }
            items(shownArtists.size, key = { "artist_${shownArtists[it].name}" }, span = { GridItemSpan(maxLineSpan) }) { index ->
                val artist = shownArtists[index]
                ArtistRow(artist = artist, onClick = { onOpenArtist(artist.name) })
            }
        }
    }
}
