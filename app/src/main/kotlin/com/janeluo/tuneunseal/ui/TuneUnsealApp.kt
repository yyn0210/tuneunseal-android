package com.janeluo.tuneunseal.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.AddToPlaylistItem
import com.janeluo.tuneunseal.designsystem.component.AddToPlaylistSheet
import com.janeluo.tuneunseal.designsystem.component.ImportResultSheet
import com.janeluo.tuneunseal.designsystem.component.ImportSourceSheet
import com.janeluo.tuneunseal.designsystem.component.PlaylistNameDialog
import com.janeluo.tuneunseal.designsystem.component.TrackActionSheet
import com.janeluo.tuneunseal.designsystem.component.TrackDetailsDialog
import com.janeluo.tuneunseal.designsystem.model.TagSaveResult
import com.janeluo.tuneunseal.designsystem.model.TrackInspectionUi
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel
import com.janeluo.tuneunseal.designsystem.model.buildPlaylistUiModels
import com.janeluo.tuneunseal.feature.home.HomeScreen
import com.janeluo.tuneunseal.feature.library.AlbumDetailScreen
import com.janeluo.tuneunseal.feature.library.ArtistDetailScreen
import com.janeluo.tuneunseal.feature.library.FavoritesScreen
import com.janeluo.tuneunseal.feature.library.LibraryScreen
import com.janeluo.tuneunseal.feature.library.RecentScreen
import com.janeluo.tuneunseal.feature.library.TagEditScreen
import com.janeluo.tuneunseal.feature.playlists.AddTracksScreen
import com.janeluo.tuneunseal.feature.playlists.PlaylistDetailScreen
import com.janeluo.tuneunseal.feature.playlists.PlaylistsScreen
import com.janeluo.tuneunseal.feature.search.SearchScreen
import com.janeluo.tuneunseal.library.SafIntents
import com.janeluo.tuneunseal.library.TrackTagEdit
import kotlinx.coroutines.launch

object Routes {
    const val HOME = "home"
    const val LIBRARY = "library"
    const val PLAYLISTS = "playlists"
    const val RECENT = "library/recent"
    const val FAVORITES = "library/favorites"
    const val SEARCH = "search"
    const val ALBUM = "library/album/{name}"
    const val ARTIST = "library/artist/{name}"
    const val PLAYLIST_DETAIL = "playlists/{playlistId}"
    const val PLAYLIST_ADD_TRACKS = "playlists/{playlistId}/add-tracks"
    const val TAG_EDIT = "track/{trackId}/edit-tags"

    fun album(name: String): String = "library/album/${Uri.encode(name)}"
    fun artist(name: String): String = "library/artist/${Uri.encode(name)}"
    fun playlist(id: String): String = "playlists/${Uri.encode(id)}"
    fun playlistAddTracks(id: String): String = "playlists/${Uri.encode(id)}/add-tracks"
    fun tagEdit(id: String): String = "track/${Uri.encode(id)}/edit-tags"
}

private enum class TopDestination(val route: String, val labelRes: Int, val icon: ImageVector) {
    HOME(Routes.HOME, R.string.nav_home, Icons.Rounded.Home),
    LIBRARY(Routes.LIBRARY, R.string.nav_library, Icons.Rounded.LibraryMusic),
    PLAYLISTS(Routes.PLAYLISTS, R.string.nav_playlists, Icons.AutoMirrored.Rounded.QueueMusic),
}

private val TOP_ROUTES = setOf(Routes.HOME, Routes.LIBRARY, Routes.PLAYLISTS)

@Composable
fun TuneUnsealApp(
    viewModel: AppViewModel = viewModel(
        factory = AppViewModel.androidFactory(LocalContext.current),
    ),
) {
    val resources = LocalResources.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val importResult by viewModel.importResult.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: Routes.HOME
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var actionTrack by remember { mutableStateOf<TrackUiModel?>(null) }
    var addToPlaylistIds by remember { mutableStateOf<List<String>?>(null) }
    var showImportSource by remember { mutableStateOf(false) }
    var detailsTrack by remember { mutableStateOf<TrackUiModel?>(null) }
    var detailsInspection by remember { mutableStateOf<TrackInspectionUi?>(null) }
    var pendingExportId by remember { mutableStateOf<String?>(null) }

    var showBatchCreate by remember { mutableStateOf(false) }
    var batchCreateIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var batchCreateSaving by remember { mutableStateOf(false) }
    var batchCreateError by remember { mutableStateOf<String?>(null) }

    fun navigateTop(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun showMessage(text: String, viewPlaylistId: String? = null) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = text,
                actionLabel = viewPlaylistId?.let { resources.getString(R.string.action_view) },
                duration = if (viewPlaylistId != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed && viewPlaylistId != null) {
                navController.navigate(Routes.playlist(viewPlaylistId))
            }
        }
    }

    // ---------------------------------------------------------------------
    // SAF launchers
    // ---------------------------------------------------------------------
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uri = result.data?.data
        if (uri != null) {
            viewModel.importFolder(uri.toString())
        }
    }
    val filesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uris = SafIntents.selectedUris(
            result.resultCode,
            result.data,
        )
        if (uris.isNotEmpty()) {
            viewModel.importFiles(uris)
        }
    }
    val m3uOpenLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uris = SafIntents.selectedUris(result.resultCode, result.data)
        uris.firstOrNull()?.let { viewModel.importM3u(it) }
    }
    val m3uCreateLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val playlistId = pendingExportId
        pendingExportId = null
        val target = result.data?.data
        if (playlistId != null && target != null) {
            viewModel.exportPlaylist(playlistId, target.toString())
        }
    }

    fun launchImportM3u() {
        runCatching { m3uOpenLauncher.launch(SafIntents.openM3uDocumentIntent()) }
            .onFailure { showMessage(resources.getString(R.string.error_generic, it.message ?: "")) }
    }

    fun launchExportPlaylist(playlistId: String) {
        pendingExportId = playlistId
        runCatching {
            m3uCreateLauncher.launch(
                SafIntents.createM3uDocumentIntent(viewModel.suggestedExportFileName(playlistId)),
            )
        }.onFailure {
            pendingExportId = null
            showMessage(resources.getString(R.string.error_export, it.message ?: ""))
        }
    }

    // ---------------------------------------------------------------------
    // One-shot messages
    // ---------------------------------------------------------------------
    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is UiEvent.Message -> {
                    val text = resources.getString(event.id, *event.args.toTypedArray())
                    showMessage(text, event.viewPlaylistId)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // Overlays: dialogs and sheets hosted at app level
    // ---------------------------------------------------------------------
    if (showBatchCreate) {
        PlaylistNameDialog(
            title = stringResource(R.string.playlist_create_title),
            confirmLabel = stringResource(R.string.action_create),
            initialName = "",
            existingNames = state.playlists.map { it.name },
            isSaving = batchCreateSaving,
            externalError = batchCreateError,
            onConfirm = { name ->
                batchCreateSaving = true
                batchCreateError = null
                viewModel.createPlaylist(name, batchCreateIds) { error, _ ->
                    batchCreateSaving = false
                    if (error == null) {
                        showBatchCreate = false
                        batchCreateIds = emptyList()
                        batchCreateError = null
                    } else {
                        batchCreateError = error
                    }
                }
            },
            onDismiss = {
                if (!batchCreateSaving) {
                    showBatchCreate = false
                    batchCreateError = null
                }
            },
        )
    }

    if (showImportSource) {
        ImportSourceSheet(
            onDismiss = { showImportSource = false },
            onChooseFolder = {
                showImportSource = false
                runCatching { folderLauncher.launch(SafIntents.openTreeIntent()) }
                    .onFailure {
                        showMessage(resources.getString(R.string.error_generic, it.message ?: ""))
                    }
            },
            onChooseFiles = {
                showImportSource = false
                runCatching { filesLauncher.launch(SafIntents.openAudioDocumentsIntent()) }
                    .onFailure {
                        showMessage(resources.getString(R.string.error_generic, it.message ?: ""))
                    }
            },
        )
    }

    actionTrack?.let { track ->
        val latest = state.track(track.id) ?: track
        TrackActionSheet(
            track = latest,
            onDismiss = { actionTrack = null },
            onEditTags = {
                actionTrack = null
                if (latest.isEditable) {
                    navController.navigate(Routes.tagEdit(latest.id))
                }
            },
            onAddToPlaylist = {
                actionTrack = null
                addToPlaylistIds = listOf(latest.id)
            },
            onToggleFavorite = {
                actionTrack = null
                viewModel.toggleFavorite(latest.id)
            },
            onDetails = {
                actionTrack = null
                scope.launch {
                    val inspection = viewModel.inspectTrack(latest.id)
                    if (inspection != null) {
                        detailsTrack = latest
                        detailsInspection = inspection
                    } else {
                        showMessage(resources.getString(R.string.error_generic, resources.getString(R.string.error_read_track)))
                    }
                }
            },
        )
    }

    val addIds = addToPlaylistIds
    if (addIds != null) {
        AddToPlaylistSheet(
            trackCount = addIds.size,
            playlists = state.playlists.map { playlist ->
                AddToPlaylistItem(
                    id = playlist.id,
                    name = playlist.name,
                    trackCount = playlist.trackIds.size,
                    containsCount = addIds.count { it in playlist.trackIds },
                )
            },
            onDismiss = { addToPlaylistIds = null },
            onSelectPlaylist = { item ->
                addToPlaylistIds = null
                viewModel.addTracksToPlaylist(item.id, addIds)
            },
            onNewPlaylist = {
                addToPlaylistIds = null
                batchCreateIds = addIds
                batchCreateError = null
                showBatchCreate = true
            },
        )
    }

    detailsTrack?.let { track ->
        detailsInspection?.let { inspection ->
            TrackDetailsDialog(
                track = state.track(track.id) ?: track,
                inspection = inspection,
                onDismiss = {
                    detailsTrack = null
                    detailsInspection = null
                },
            )
        }
    }

    importResult?.let { result ->
        ImportResultSheet(
            result = result,
            onDismiss = { viewModel.dismissImportResult() },
            onViewLibrary = {
                viewModel.dismissImportResult()
                navigateTop(Routes.LIBRARY)
            },
            onOpenPlaylist = { playlistId ->
                viewModel.dismissImportResult()
                navController.navigate(Routes.playlist(playlistId))
            },
        )
    }

    // ---------------------------------------------------------------------
    // Layout shell: bottom navigation (compact) / navigation rail (wide)
    // ---------------------------------------------------------------------
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        val topLevel = currentRoute in TOP_ROUTES
        val playlists = remember(state.playlists, state.tracks) {
            buildPlaylistUiModels(state.playlists, state.tracks)
        }
        Column(modifier = Modifier.fillMaxSize()) {
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (wide && topLevel) {
                    NavigationRail {
                        TopDestination.entries.forEach { item ->
                            NavigationRailItem(
                                selected = currentRoute == item.route,
                                onClick = { navigateTop(item.route) },
                                icon = {
                                    Icon(
                                        imageVector = item.icon,
                                        contentDescription = null,
                                    )
                                },
                                label = { Text(stringResource(item.labelRes)) },
                            )
                        }
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    AppNavHost(
                        navController = navController,
                        viewModel = viewModel,
                        state = state,
                        playlists = playlists,
                        onOpenTrack = { actionTrack = it },
                        onBatchAddToPlaylist = { ids -> addToPlaylistIds = ids },
                        onBatchToggleFavorite = { ids -> viewModel.toggleFavoriteBatch(ids) },
                        onRequestImport = { showImportSource = true },
                        onImportM3u = { launchImportM3u() },
                        onExportPlaylist = { launchExportPlaylist(it) },
                        onOpenSearch = {
                            if (currentRoute != Routes.SEARCH) navController.navigate(Routes.SEARCH)
                        },
                        navigateTop = { navigateTop(it) },
                    )
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(16.dp),
                    )
                }
            }
            if (!wide && topLevel) {
                NavigationBar {
                    TopDestination.entries.forEach { item ->
                        NavigationBarItem(
                            selected = currentRoute == item.route,
                            onClick = { navigateTop(item.route) },
                            icon = {
                                Icon(
                                    imageVector = item.icon,
                                    contentDescription = null,
                                )
                            },
                            label = { Text(stringResource(item.labelRes)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AppNavHost(
    navController: NavHostController,
    viewModel: AppViewModel,
    state: AppUiState,
    playlists: List<com.janeluo.tuneunseal.designsystem.model.PlaylistUiModel>,
    onOpenTrack: (TrackUiModel) -> Unit,
    onBatchAddToPlaylist: (List<String>) -> Unit,
    onBatchToggleFavorite: (List<String>) -> Unit,
    onRequestImport: () -> Unit,
    onImportM3u: () -> Unit,
    onExportPlaylist: (String) -> Unit,
    onOpenSearch: () -> Unit,
    navigateTop: (String) -> Unit,
) {
    val back: () -> Unit = { navController.popBackStack() }
    NavHost(
        navController = navController,
        startDestination = Routes.HOME,
        modifier = Modifier.fillMaxSize(),
    ) {
        composable(Routes.HOME) {
            HomeScreen(
                loading = state.loading,
                loadError = state.loadError,
                scanning = state.scanning,
                trackCount = state.tracks.size,
                albumCount = state.albums.size,
                artistCount = state.artists.size,
                playlistCount = state.playlists.size,
                favoriteCount = state.favoriteTracks().size,
                historyCount = state.historyTracks().size,
                recentTracks = state.historyTracks(),
                onRetry = viewModel::refresh,
                onSearch = onOpenSearch,
                onOpenLibrary = { navigateTop(Routes.LIBRARY) },
                onOpenPlaylists = { navigateTop(Routes.PLAYLISTS) },
                onOpenRecent = { navController.navigate(Routes.RECENT) },
                onOpenFavorites = { navController.navigate(Routes.FAVORITES) },
                onRequestImport = onRequestImport,
                onImportM3u = onImportM3u,
                onOpenTrack = onOpenTrack,
            )
        }
        composable(Routes.LIBRARY) {
            LibraryScreen(
                tracks = state.tracks,
                albums = state.albums,
                artists = state.artists,
                loading = state.loading,
                loadError = state.loadError,
                scanning = state.scanning,
                onRetry = viewModel::refresh,
                onSearch = onOpenSearch,
                onImportMusic = onRequestImport,
                onImportM3u = onImportM3u,
                onRescan = viewModel::rescan,
                onOpenAlbum = { navController.navigate(Routes.album(it)) },
                onOpenArtist = { navController.navigate(Routes.artist(it)) },
                onOpenTrack = onOpenTrack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
            )
        }
        composable(Routes.PLAYLISTS) {
            PlaylistsScreen(
                playlists = playlists,
                loading = state.loading,
                loadError = state.loadError,
                onRetry = viewModel::refresh,
                onSearch = onOpenSearch,
                onImportM3u = onImportM3u,
                onOpenPlaylist = { navController.navigate(Routes.playlist(it)) },
                onCreatePlaylist = { name, callback -> viewModel.createPlaylist(name, onResult = callback) },
                onRenamePlaylist = { id, name, callback ->
                    viewModel.renamePlaylist(id, name, callback)
                },
                onDeletePlaylist = { viewModel.deletePlaylist(it) },
                onExportPlaylist = onExportPlaylist,
            )
        }
        composable(
            Routes.ALBUM,
            arguments = listOf(navArgument("name") { type = NavType.StringType }),
        ) { entry ->
            val name = entry.arguments?.getString("name").orEmpty()
            AlbumDetailScreen(
                album = state.album(name),
                loading = state.loading,
                loadError = state.loadError,
                onBack = back,
                onSearch = onOpenSearch,
                onRetry = viewModel::refresh,
                onOpenTrack = onOpenTrack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
            )
        }
        composable(
            Routes.ARTIST,
            arguments = listOf(navArgument("name") { type = NavType.StringType }),
        ) { entry ->
            val name = entry.arguments?.getString("name").orEmpty()
            ArtistDetailScreen(
                artist = state.artist(name),
                loading = state.loading,
                loadError = state.loadError,
                onBack = back,
                onSearch = onOpenSearch,
                onRetry = viewModel::refresh,
                onOpenAlbum = { navController.navigate(Routes.album(it)) },
                onOpenTrack = onOpenTrack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
            )
        }
        composable(Routes.RECENT) {
            RecentScreen(
                tracks = state.historyTracks(),
                loading = state.loading,
                loadError = state.loadError,
                onBack = back,
                onRetry = viewModel::refresh,
                onOpenLibrary = { navigateTop(Routes.LIBRARY) },
                onOpenTrack = onOpenTrack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
                onClearHistory = viewModel::clearHistory,
            )
        }
        composable(Routes.FAVORITES) {
            FavoritesScreen(
                tracks = state.favoriteTracks(),
                loading = state.loading,
                loadError = state.loadError,
                onBack = back,
                onSearch = onOpenSearch,
                onRetry = viewModel::refresh,
                onOpenLibrary = { navigateTop(Routes.LIBRARY) },
                onOpenTrack = onOpenTrack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
            )
        }
        composable(Routes.SEARCH) {
            SearchScreen(
                allTracks = state.tracks,
                allAlbums = state.albums,
                allArtists = state.artists,
                loading = state.loading,
                loadError = state.loadError,
                onBack = back,
                onRetry = viewModel::refresh,
                onOpenAlbum = { navController.navigate(Routes.album(it)) },
                onOpenArtist = { navController.navigate(Routes.artist(it)) },
                onOpenTrack = onOpenTrack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
            )
        }
        composable(
            Routes.PLAYLIST_DETAIL,
            arguments = listOf(navArgument("playlistId") { type = NavType.StringType }),
        ) { entry ->
            val playlistId = entry.arguments?.getString("playlistId").orEmpty()
            val playlist = playlists.firstOrNull { it.id == playlistId }
            PlaylistDetailScreen(
                playlist = playlist,
                tracks = state.playlists.firstOrNull { it.id == playlistId }
                    ?.let { state.playlistTracks(it) }
                    .orEmpty(),
                existingNames = state.playlists.map { it.name },
                loading = state.loading,
                loadError = state.loadError,
                exporting = state.exportingPlaylistId == playlistId,
                onBack = back,
                onRenamePlaylist = { id, name, callback ->
                    viewModel.renamePlaylist(id, name, callback)
                },
                onDeletePlaylist = { id ->
                    viewModel.deletePlaylist(id)
                    back()
                },
                onExportM3u = { onExportPlaylist(playlistId) },
                onAddTracks = { navController.navigate(Routes.playlistAddTracks(playlistId)) },
                onOpenTrack = onOpenTrack,
                onRemoveTracks = { viewModel.removeTracksFromPlaylist(playlistId, it) },
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
            )
        }
        composable(
            Routes.PLAYLIST_ADD_TRACKS,
            arguments = listOf(navArgument("playlistId") { type = NavType.StringType }),
        ) { entry ->
            val playlistId = entry.arguments?.getString("playlistId").orEmpty()
            val playlist = playlists.firstOrNull { it.id == playlistId }
            AddTracksScreen(
                playlist = playlist,
                existingIds = state.playlists.firstOrNull { it.id == playlistId }
                    ?.trackIds
                    ?.toSet()
                    .orEmpty(),
                allTracks = state.tracks,
                onBack = back,
                onImportMusic = {
                    back()
                    navigateTop(Routes.LIBRARY)
                    onRequestImport()
                },
                onAdd = { ids ->
                    viewModel.addTracksToPlaylist(playlistId, ids)
                    back()
                },
            )
        }
        composable(
            Routes.TAG_EDIT,
            arguments = listOf(navArgument("trackId") { type = NavType.StringType }),
        ) { entry ->
            val trackId = entry.arguments?.getString("trackId").orEmpty()
            val track = state.track(trackId)
            var inspection by remember { mutableStateOf<TrackInspectionUi?>(null) }
            var inspectError by remember { mutableStateOf(false) }
            var inspectTrigger by remember { mutableIntStateOf(0) }
            LaunchedEffect(trackId, inspectTrigger) {
                inspection = null
                inspectError = false
                val result = viewModel.inspectTrack(trackId)
                if (result == null) {
                    inspectError = true
                } else {
                    inspection = result
                }
            }
            TagEditScreen(
                track = track,
                loading = state.loading,
                loadError = inspectError,
                inspection = inspection,
                onBack = back,
                onRetryInspect = { inspectTrigger += 1 },
                onSaved = back,
                onSave = { form, callback ->
                    viewModel.saveTags(
                        trackId = trackId,
                        edit = TrackTagEdit(
                            title = form.title,
                            artist = form.artist,
                            album = form.album,
                            lyrics = form.lyrics,
                        ),
                    ) { outcome ->
                        callback(
                            when (outcome) {
                                TagSaveOutcome.Saved -> TagSaveResult.Saved
                                is TagSaveOutcome.Failed -> TagSaveResult.Failed(outcome.detail)
                            },
                        )
                    }
                },
            )
        }
    }
}
