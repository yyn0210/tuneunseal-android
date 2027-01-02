package com.janeluo.tuneunseal.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import com.janeluo.tuneunseal.BuildConfig
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.AddToPlaylistItem
import com.janeluo.tuneunseal.designsystem.component.AddToPlaylistSheet
import com.janeluo.tuneunseal.designsystem.component.ImportResultSheet
import com.janeluo.tuneunseal.designsystem.component.ImportSourceSheet
import com.janeluo.tuneunseal.designsystem.component.MiniPlayerBar
import com.janeluo.tuneunseal.designsystem.component.PlaylistNameDialog
import com.janeluo.tuneunseal.designsystem.component.TrackActionSheet
import com.janeluo.tuneunseal.designsystem.component.TrackDetailsDialog
import com.janeluo.tuneunseal.designsystem.model.NotificationPermissionUiState
import com.janeluo.tuneunseal.designsystem.model.TagSaveResult
import com.janeluo.tuneunseal.designsystem.model.TrackInspectionUi
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel
import com.janeluo.tuneunseal.designsystem.model.buildHistorySections
import com.janeluo.tuneunseal.designsystem.model.buildPlaylistUiModels
import com.janeluo.tuneunseal.designsystem.model.notificationPermissionState
import com.janeluo.tuneunseal.designsystem.model.playbackProgressFraction
import com.janeluo.tuneunseal.designsystem.model.shouldShowMiniPlayer
import com.janeluo.tuneunseal.feature.equalizer.EqualizerScreen
import com.janeluo.tuneunseal.feature.home.HomeScreen
import com.janeluo.tuneunseal.feature.library.AlbumDetailScreen
import com.janeluo.tuneunseal.feature.library.ArtistDetailScreen
import com.janeluo.tuneunseal.feature.library.FavoritesScreen
import com.janeluo.tuneunseal.feature.library.LibraryScreen
import com.janeluo.tuneunseal.feature.library.RecentScreen
import com.janeluo.tuneunseal.feature.library.TagEditScreen
import com.janeluo.tuneunseal.feature.lyrics.ImmersiveLyricsScreen
import com.janeluo.tuneunseal.feature.online.OnlineScreen
import com.janeluo.tuneunseal.feature.online.OnlineSettingsSection
import com.janeluo.tuneunseal.feature.online.OnlineUiState
import com.janeluo.tuneunseal.online.OnlineTrack
import com.janeluo.tuneunseal.model.isSafTreeUri
import com.janeluo.tuneunseal.feature.player.PlayerScreen
import com.janeluo.tuneunseal.feature.player.QueueAddTracksScreen
import com.janeluo.tuneunseal.feature.player.QueueScreen
import com.janeluo.tuneunseal.feature.playlists.AddTracksScreen
import com.janeluo.tuneunseal.feature.playlists.PlaylistDetailScreen
import com.janeluo.tuneunseal.feature.plugins.PluginPermissionPromptHost
import com.janeluo.tuneunseal.feature.plugins.PluginSettingsSlots
import com.janeluo.tuneunseal.feature.plugins.PluginsScreen
import com.janeluo.tuneunseal.feature.playlists.PlaylistsScreen
import com.janeluo.tuneunseal.feature.search.SearchScreen
import com.janeluo.tuneunseal.feature.settings.SettingsScreen
import com.janeluo.tuneunseal.library.SafIntents
import com.janeluo.tuneunseal.library.TrackTagEdit
import kotlinx.coroutines.launch

object Routes {
    const val HOME = "home"
    const val LIBRARY = "library"
    const val ONLINE = "online"
    const val PLUGINS = "plugins"
    const val SETTINGS = "settings"
    const val PLAYER = "player"
    const val LYRICS = "player/lyrics"
    const val EQUALIZER = "equalizer"
    const val QUEUE = "queue"
    const val QUEUE_ADD = "queue/add-tracks"
    const val PLAYLISTS = "playlists"
    const val RECENT = "library/recent"
    const val FAVORITES = "library/favorites"
    const val SEARCH = "search"
    const val ALBUM = "library/album/{name}"
    const val ARTIST = "library/artist/{name}"
    const val PLAYLIST_DETAIL = "playlists/{playlistId}"
    const val PLAYLIST_ADD_TRACKS = "playlists/{playlistId}/add-tracks"
    const val TAG_EDIT = "track/{trackId}/edit-tags"

    fun album(name: String): String = "library/album/${android.net.Uri.encode(name)}"
    fun artist(name: String): String = "library/artist/${android.net.Uri.encode(name)}"
    fun playlist(id: String): String = "playlists/${android.net.Uri.encode(id)}"
    fun playlistAddTracks(id: String): String = "playlists/${android.net.Uri.encode(id)}/add-tracks"
    fun tagEdit(id: String): String = "track/${android.net.Uri.encode(id)}/edit-tags"
}

/**
 * Five top-level destinations: Home / Library / Online (M5) / Plugins (M4) /
 * Settings, matching the target IA slots.
 */
internal enum class TopDestination(val route: String, val labelRes: Int, val icon: ImageVector) {
    HOME(Routes.HOME, R.string.nav_home, Icons.Rounded.Home),
    LIBRARY(Routes.LIBRARY, R.string.nav_library, Icons.Rounded.LibraryMusic),
    ONLINE(Routes.ONLINE, R.string.nav_online, Icons.Rounded.CloudDownload),
    PLUGINS(Routes.PLUGINS, R.string.nav_plugins, Icons.Rounded.Extension),
    SETTINGS(Routes.SETTINGS, R.string.nav_settings, Icons.Rounded.Settings),
}

internal val TOP_ROUTES = setOf(Routes.HOME, Routes.LIBRARY, Routes.ONLINE, Routes.PLUGINS, Routes.SETTINGS)

/** Keeps the ViewModel factory stable across recompositions (no new gateway per frame). */
@Composable
private fun rememberAndroidVmFactory(): ViewModelProvider.Factory {
    val context = LocalContext.current
    return remember(context) { AppViewModel.androidFactory(context) }
}

@Composable
fun TuneUnsealApp(
    viewModel: AppViewModel = viewModel(factory = rememberAndroidVmFactory()),
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val onlineState by viewModel.online.collectAsStateWithLifecycle()
    val importResult by viewModel.importResult.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: Routes.HOME
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val playback = state.playback

    // Notification permission: requested once on the first user play attempt,
    // never blocking playback. Status refreshes on resume (returning from
    // system settings) and after the permission dialog result.
    val prefs = remember(context) { context.getSharedPreferences("tuneunseal_ui", Context.MODE_PRIVATE) }
    var notificationGranted by remember { mutableStateOf(context.hasNotificationPermission()) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationGranted = granted
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationGranted = context.hasNotificationPermission()
                viewModel.pluginPrompter.foregroundAvailable = true
                viewModel.refreshOnlineSources()
            } else if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                // D-ASK: background calls never show a dialog and resolve `ask` to deny+audit.
                viewModel.pluginPrompter.foregroundAvailable = false
                viewModel.pluginPrompter.cancelPending()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun ensureNotificationPermissionForPlay() {
        val grantedNow = context.hasNotificationPermission()
        notificationGranted = grantedNow
        val alreadyRequested = prefs.getBoolean(NOTIFICATION_PERMISSION_REQUESTED_KEY, false)
        if (shouldRequestNotificationPermission(Build.VERSION.SDK_INT, grantedNow, alreadyRequested)) {
            prefs.edit().putBoolean(NOTIFICATION_PERMISSION_REQUESTED_KEY, true).apply()
            runCatching {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // Notification permission is requested at most once per install. Mark
    // the prompt as handled once the permission is granted (e.g. via system
    // settings) so a later play never triggers a second prompt.
    LaunchedEffect(notificationGranted) {
        if (Build.VERSION.SDK_INT >= 33 && notificationGranted) {
            prefs.edit().putBoolean(NOTIFICATION_PERMISSION_REQUESTED_KEY, true).apply()
        }
    }

    fun playTracks(source: List<TrackUiModel>, track: TrackUiModel) {
        ensureNotificationPermissionForPlay()
        viewModel.playTrack(source, track)
    }

    fun togglePlayPause() {
        ensureNotificationPermissionForPlay()
        viewModel.togglePlayPause()
    }

    fun nextTrack() {
        ensureNotificationPermissionForPlay()
        viewModel.nextTrack()
    }

    fun previousTrack() {
        ensureNotificationPermissionForPlay()
        viewModel.previousTrack()
    }

    fun jumpQueue(index: Int) {
        ensureNotificationPermissionForPlay()
        viewModel.jumpToQueue(index)
    }

    fun retryPlayback() {
        ensureNotificationPermissionForPlay()
        viewModel.retryPlayback()
    }

    // One saver-friendly object pairs the track id with its playlist context,
    // so recreation restores both together (never a stale playlist id alone).
    var actionTarget by rememberSaveable(stateSaver = TrackActionTarget.Saver) {
        mutableStateOf<TrackActionTarget?>(null)
    }
    var addToPlaylistIds by remember { mutableStateOf<List<String>?>(null) }
    var showImportSource by remember { mutableStateOf(false) }
    var detailsTrack by remember { mutableStateOf<TrackUiModel?>(null) }
    var detailsInspection by remember { mutableStateOf<TrackInspectionUi?>(null) }
    var pendingExportId by rememberSaveable { mutableStateOf<String?>(null) }
    // Raised by screens that currently have a multi-select session; hides
    // bottom navigation / rail (and any FAB) per baseline §3.10.
    var selectionActive by remember { mutableStateOf(false) }

    var showBatchCreate by remember { mutableStateOf(false) }
    var batchCreateIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var batchCreateSaving by remember { mutableStateOf(false) }
    var batchCreateError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(currentRoute) {
        if (currentRoute == Routes.ONLINE || currentRoute == Routes.SETTINGS) {
            viewModel.refreshOnlineSources()
        }
    }

    fun navigateTop(route: String) {
        navigateTopLevel(
            targetRoute = route,
            startRoute = Routes.HOME,
            host = NavControllerTopLevelHost(navController),
        )
    }

    fun openPlaylists() {
        if (currentRoute != Routes.PLAYLISTS) {
            navController.navigate(Routes.PLAYLISTS)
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

    // Predictive back matrix: at top-level destinations other than Home, back
    // returns to Home; Home itself delegates to system predictive back.
    BackHandler(enabled = currentRoute in TOP_ROUTES && currentRoute != Routes.HOME) {
        navigateTop(Routes.HOME)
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

    val downloadDirLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val granted = runCatching {
                context.contentResolver.takePersistableUriPermission(uri, flags)
                true
            }.getOrDefault(false)
            val value = uri.toString()
            if (!granted || !isSafTreeUri(value)) {
                showMessage(resources.getString(com.janeluo.tuneunseal.core.designsystem.R.string.settings_download_dir_invalid))
            } else {
                viewModel.setOnlineDownloadDir(value)
                showMessage(resources.getString(com.janeluo.tuneunseal.core.designsystem.R.string.settings_download_dir_updated))
            }
        }
    }

    // Launcher failures (e.g. no DocumentsUI activity) are mapped to a
    // localized message instead of surfacing raw English Intent text.
    fun launchImportM3u() {
        if (state.busy) return
        runCatching { m3uOpenLauncher.launch(SafIntents.openM3uDocumentIntent()) }
            .onFailure { showMessage(resources.getString(R.string.error_open_picker)) }
    }

    fun launchExportPlaylist(playlistId: String) {
        if (state.busy) return
        pendingExportId = playlistId
        scope.launch {
            // Suggested name reads persisted playlist data: resolve off the
            // main thread before opening the create-document picker.
            val fileName = runCatching { viewModel.suggestedExportFileName(playlistId) }
                .getOrDefault("playlist.m3u8")
            runCatching {
                m3uCreateLauncher.launch(SafIntents.createM3uDocumentIntent(fileName))
            }.onFailure {
                pendingExportId = null
                showMessage(
                    resources.getString(
                        R.string.error_export,
                        resources.getString(R.string.error_open_picker),
                    ),
                )
            }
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
                        showMessage(resources.getString(R.string.error_open_picker))
                    }
            },
            onChooseFiles = {
                showImportSource = false
                runCatching { filesLauncher.launch(SafIntents.openAudioDocumentsIntent()) }
                    .onFailure {
                        showMessage(resources.getString(R.string.error_open_picker))
                    }
            },
        )
    }

    actionTarget?.let { target ->
        val latest = state.track(target.trackId) ?: return@let
        val playlistContextId = target.playlistId?.takeIf { pid ->
            state.playlists.firstOrNull { it.id == pid }?.trackIds?.contains(latest.id) == true
        }
        val sourceTracks = remember(target.sourceTrackIds, state.tracks, latest.id) {
            if (target.sourceTrackIds.isEmpty()) {
                listOf(latest)
            } else {
                val mapped = target.sourceTrackIds.mapNotNull { id -> state.track(id) }
                if (mapped.any { it.id == latest.id }) mapped else mapped + latest
            }
        }
        TrackActionSheet(
            track = latest,
            onDismiss = { actionTarget = null },
            onPlay = if (target.showPlayActions) {
                {
                    actionTarget = null
                    playTracks(sourceTracks, latest)
                }
            } else {
                null
            },
            onPlayNext = if (target.showPlayActions) {
                {
                    actionTarget = null
                    viewModel.playNext(latest)
                }
            } else {
                null
            },
            onEditTags = {
                actionTarget = null
                if (latest.isEditable) {
                    navController.navigate(Routes.tagEdit(latest.id))
                }
            },
            onAddToPlaylist = {
                actionTarget = null
                addToPlaylistIds = listOf(latest.id)
            },
            onToggleFavorite = {
                actionTarget = null
                viewModel.toggleFavorite(latest.id)
            },
            onRemoveFromPlaylist = playlistContextId?.let { pid ->
                {
                    actionTarget = null
                    viewModel.removeTrackFromPlaylist(pid, latest.id)
                }
            },
            onDetails = {
                actionTarget = null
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
            onRetry = viewModel::retryLastImport,
        )
    }

    // ---------------------------------------------------------------------
    // Layout shell: bottom navigation (compact) / navigation rail (wide),
    // MiniPlayerBar above navigation, Snackbar above the mini player.
    // ---------------------------------------------------------------------
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        val topLevel = currentRoute in TOP_ROUTES
        val playlists = remember(state.playlists, state.tracks) {
            buildPlaylistUiModels(state.playlists, state.tracks)
        }
        val showMini = shouldShowMiniPlayer(playback.current != null, playback.queueLen) &&
            currentRoute != Routes.PLAYER &&
            currentRoute != Routes.LYRICS &&
            currentRoute != Routes.EQUALIZER &&
            currentRoute != Routes.QUEUE &&
            !selectionActive

        @Composable
        fun MiniPlayerHost() {
            val current = playback.current ?: return
            MiniPlayerBar(
                coverSeed = current.id,
                title = current.title.ifBlank { resources.getString(R.string.unknown_title) },
                artist = current.artist,
                isPlaying = playback.isPlaying,
                isBuffering = playback.isBuffering,
                progress = playbackProgressFraction(playback.positionMs, playback.durationMs),
                onClick = {
                    if (currentRoute != Routes.PLAYER) {
                        navController.navigate(Routes.PLAYER) { launchSingleTop = true }
                    }
                },
                onTogglePlayPause = { togglePlayPause() },
                onNext = { nextTrack() },
            )
        }

        Column(modifier = Modifier.fillMaxSize()) {
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (wide && topLevel && !selectionActive) {
                    NavigationRail {
                        TopDestination.entries.forEach { item ->
                            val label = stringResource(item.labelRes)
                            NavigationRailItem(
                                selected = currentRoute == item.route,
                                onClick = { navigateTop(item.route) },
                                icon = { Icon(imageVector = item.icon, contentDescription = null) },
                                label = { Text(label) },
                            )
                        }
                    }
                }
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        AppNavHost(
                            navController = navController,
                            viewModel = viewModel,
                            state = state,
                            onlineState = onlineState,
                            playlists = playlists,
                            currentRoute = currentRoute,
                            onPlayTrack = { source, track -> playTracks(source, track) },
                            onOpenTrack = { track, source ->
                                actionTarget = trackActionTarget(track, source.map { it.id })
                            },
                            onOpenTrackFromPlaylist = { playlistId, track, source ->
                                actionTarget = playlistTrackActionTarget(
                                    playlistId,
                                    track,
                                    source.map { it.id },
                                )
                            },
                            onOpenPlayerMore = { track ->
                                actionTarget = trackActionTarget(
                                    track = track,
                                    sourceTrackIds = emptyList(),
                                    showPlayActions = false,
                                )
                            },
                            onOpenPlaylists = { openPlaylists() },
                            onBatchAddToPlaylist = { ids -> addToPlaylistIds = ids },
                            onBatchToggleFavorite = { ids -> viewModel.toggleFavoriteBatch(ids) },
                            onRequestImport = { showImportSource = true },
                            onImportM3u = { launchImportM3u() },
                            onExportPlaylist = { launchExportPlaylist(it) },
                            onOpenSearch = {
                                if (currentRoute != Routes.SEARCH) navController.navigate(Routes.SEARCH)
                            },
                            onOnlinePlay = { track ->
                                ensureNotificationPermissionForPlay()
                                viewModel.playOnline(track)
                            },
                            onChooseDownloadDir = { downloadDirLauncher.launch(null) },
                            onSelectionActiveChange = { selectionActive = it },
                            navigateTop = { navigateTop(it) },
                            onTogglePlayPause = { togglePlayPause() },
                            onNextTrack = { nextTrack() },
                            onPreviousTrack = { previousTrack() },
                            onJumpQueue = { index -> jumpQueue(index) },
                            onRetryPlayback = { retryPlayback() },
                            onRemoveFromQueue = viewModel::removeFromQueue,
                            onClearQueue = viewModel::clearQueue,
                            onSetSpeed = viewModel::setPlaybackSpeed,
                            onSetSleepMinutes = viewModel::setSleepTimerMinutes,
                            onSetSleepAfterCurrent = viewModel::setSleepAfterCurrent,
                            onClearSleepTimer = viewModel::clearSleepTimer,
                            onClearInterruption = viewModel::clearInterruption,
                            onShowMessage = { text -> showMessage(text) },
                            notificationPermissionState = notificationPermissionState(
                                Build.VERSION.SDK_INT,
                                notificationGranted,
                            ),
                            onOpenNotificationSettings = {
                                if (!openAppNotificationSettings(context)) {
                                    showMessage(resources.getString(R.string.error_open_picker))
                                }
                            },
                            onClearCache = { viewModel.clearCache() },
                            clearingCache = state.clearingCache,
                        )
                        if (state.importingM3u) {
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .fillMaxWidth()
                                    .statusBarsPadding(),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                tonalElevation = 3.dp,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        text = stringResource(R.string.m3u_importing),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            }
                        }
                        SnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(16.dp),
                        )
                        PluginPermissionPromptHost(viewModel.pluginPrompter)
                    }
                    if (wide && showMini) {
                        // On wide screens there is no bottom NavigationBar to
                        // absorb the navigation/taskbar inset, so lift the
                        // mini player above the system navigation area.
                        Box(modifier = Modifier.navigationBarsPadding()) {
                            MiniPlayerHost()
                        }
                    }
                }
            }
            if (!wide) {
                if (showMini) {
                    MiniPlayerHost()
                }
                if (topLevel && !selectionActive) {
                    NavigationBar {
                        TopDestination.entries.forEach { item ->
                            val label = stringResource(item.labelRes)
                            NavigationBarItem(
                                selected = currentRoute == item.route,
                                onClick = { navigateTop(item.route) },
                                icon = { Icon(imageVector = item.icon, contentDescription = null) },
                                label = { Text(label) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Adapts the Compose [NavHostController] to [TopLevelNavHost] so top-level
 * navigation semantics are unit-testable with a faithful fake.
 */
private class NavControllerTopLevelHost(
    private val navController: NavHostController,
) : TopLevelNavHost {
    override val currentRoute: String?
        get() = navController.currentDestination?.route

    override fun popBackStack(route: String, inclusive: Boolean, saveState: Boolean): Boolean =
        navController.popBackStack(route, inclusive = inclusive, saveState = saveState)

    override fun navigateTopLevel(route: String, restoreState: Boolean) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            this.restoreState = restoreState
        }
    }

    override fun popRestoredChildPagesAbove(route: String): Boolean =
        navController.popBackStack(route, inclusive = false)
}

@Composable
private fun AppNavHost(
    navController: NavHostController,
    viewModel: AppViewModel,
    state: AppUiState,
    onlineState: OnlineUiState,
    playlists: List<com.janeluo.tuneunseal.designsystem.model.PlaylistUiModel>,
    currentRoute: String,
    onPlayTrack: (List<TrackUiModel>, TrackUiModel) -> Unit,
    onOpenTrack: (TrackUiModel, List<TrackUiModel>) -> Unit,
    onOpenTrackFromPlaylist: (String, TrackUiModel, List<TrackUiModel>) -> Unit,
    onOpenPlayerMore: (TrackUiModel) -> Unit,
    onOpenPlaylists: () -> Unit,
    onBatchAddToPlaylist: (List<String>) -> Unit,
    onBatchToggleFavorite: (List<String>) -> Unit,
    onRequestImport: () -> Unit,
    onImportM3u: () -> Unit,
    onExportPlaylist: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onOnlinePlay: (OnlineTrack) -> Unit,
    onChooseDownloadDir: () -> Unit,
    onSelectionActiveChange: (Boolean) -> Unit,
    navigateTop: (String) -> Unit,
    onTogglePlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onPreviousTrack: () -> Unit,
    onJumpQueue: (Int) -> Unit,
    onRetryPlayback: () -> Unit,
    onRemoveFromQueue: (Int) -> Unit,
    onClearQueue: () -> Unit,
    onSetSpeed: (Double) -> Unit,
    onSetSleepMinutes: (Int) -> Unit,
    onSetSleepAfterCurrent: () -> Unit,
    onClearSleepTimer: () -> Unit,
    onClearInterruption: () -> Unit,
    notificationPermissionState: NotificationPermissionUiState,
    onOpenNotificationSettings: () -> Unit,
    onClearCache: () -> Unit,
    clearingCache: Boolean,
    onShowMessage: (String) -> Unit,
) {
    val back: () -> Unit = {
        if (!navController.popBackStack()) {
            navController.navigate(Routes.HOME) {
                popUpTo(navController.graph.findStartDestination().id) { inclusive = true }
            }
        }
    }
    val playback = state.playback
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
                onOpenPlaylists = onOpenPlaylists,
                onOpenRecent = { navController.navigate(Routes.RECENT) },
                onOpenFavorites = { navController.navigate(Routes.FAVORITES) },
                onRequestImport = onRequestImport,
                onImportM3u = onImportM3u,
                onPlayTrack = onPlayTrack,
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
                onOpenPlaylists = onOpenPlaylists,
                onImportMusic = onRequestImport,
                onImportM3u = onImportM3u,
                onRescan = viewModel::rescan,
                onOpenAlbum = { navController.navigate(Routes.album(it)) },
                onOpenArtist = { navController.navigate(Routes.artist(it)) },
                onPlayTrack = onPlayTrack,
                onOpenTrack = onOpenTrack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
                onSelectionActiveChange = onSelectionActiveChange,
            )
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                snapshot = playback,
                permissionState = notificationPermissionState,
                clearingCache = clearingCache,
                appVersion = BuildConfig.VERSION_NAME,
                onBack = null,
                onSetMode = viewModel::setPlayMode,
                onSetSpeed = onSetSpeed,
                onOpenNotificationSettings = onOpenNotificationSettings,
                onClearCache = onClearCache,
                onOpenEqualizer = {
                    navController.navigate(Routes.EQUALIZER) { launchSingleTop = true }
                },
                onOpenPlugins = { navigateTop(Routes.PLUGINS) },
                pluginSettingsSlot = {
                    PluginSettingsSlots(
                        manager = viewModel.pluginManager,
                        onMessage = onShowMessage,
                    )
                },
                onlineSettingsSlot = {
                    val restoredMessage = stringResource(R.string.settings_download_dir_restored)
                    OnlineSettingsSection(
                        sources = onlineState.sources,
                        availability = onlineState.availability,
                        limit = onlineState.limit,
                        downloadDirDisplay = onlineState.downloadDirDisplay,
                        downloadDirIsCustom = onlineState.downloadDirIsCustom,
                        onToggleSource = viewModel::toggleOnlineSource,
                        onSelectAllSources = viewModel::selectAllOnlineSources,
                        onLimitChange = viewModel::setOnlineLimit,
                        onChooseDir = onChooseDownloadDir,
                        onRestoreDefault = {
                            viewModel.restoreDefaultOnlineDownloadDir()
                            onShowMessage(restoredMessage)
                        },
                    )
                },
            )
        }
        composable(Routes.PLUGINS) {
            PluginsScreen(
                manager = viewModel.pluginManager,
                onBack = { navigateTop(Routes.HOME) },
                onPluginsChanged = viewModel::refreshOnlineSources,
            )
        }
        composable(Routes.ONLINE) {
            OnlineScreen(
                state = onlineState,
                onQueryChange = viewModel::setOnlineQuery,
                onSearch = viewModel::searchOnline,
                onToggleSource = viewModel::toggleOnlineSource,
                onSelectAllSources = viewModel::selectAllOnlineSources,
                onLimitChange = viewModel::setOnlineLimit,
                onFilterChange = viewModel::setOnlineFilter,
                onToggleShowHidden = viewModel::setOnlineShowHidden,
                onToggleSelect = viewModel::toggleOnlineSelection,
                onToggleSelectAll = viewModel::toggleOnlineSelectAll,
                onPlay = onOnlinePlay,
                onDownload = viewModel::downloadOnline,
                onBatchDownload = {
                    val selected = onlineState.tracks.filter {
                        it.playable && it.key() in onlineState.selectedKeys
                    }
                    viewModel.downloadOnlineBatch(selected)
                },
                onOpenPlugins = { navigateTop(Routes.PLUGINS) },
            )
        }
        composable(Routes.PLAYLISTS) {
            PlaylistsScreen(
                playlists = playlists,
                loading = state.loading,
                loadError = state.loadError,
                importingM3u = state.importingM3u,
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
                onBack = back,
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
                onPlayTrack = onPlayTrack,
                onOpenTrack = onOpenTrack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
                onSelectionActiveChange = onSelectionActiveChange,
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
                onPlayTrack = onPlayTrack,
                onOpenTrack = onOpenTrack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
                onSelectionActiveChange = onSelectionActiveChange,
            )
        }
        composable(Routes.RECENT) {
            val nowMs = remember(state.history, state.historyTimes, state.tracks) {
                System.currentTimeMillis()
            }
            val sections = remember(state.history, state.historyTimes, state.tracks, nowMs) {
                buildHistorySections(
                    history = state.history,
                    historyTimes = state.historyTimes,
                    tracks = state.tracks,
                    nowMs = nowMs,
                )
            }
            RecentScreen(
                sections = sections,
                loading = state.loading,
                loadError = state.loadError,
                onBack = back,
                onRetry = viewModel::refresh,
                onOpenLibrary = { navigateTop(Routes.LIBRARY) },
                onPlayTrack = onPlayTrack,
                onOpenTrack = onOpenTrack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
                onClearHistory = viewModel::clearHistory,
                onSelectionActiveChange = onSelectionActiveChange,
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
                onPlayTrack = onPlayTrack,
                onOpenTrack = onOpenTrack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
                onSelectionActiveChange = onSelectionActiveChange,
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
                onPlayTrack = onPlayTrack,
                onOpenTrack = onOpenTrack,
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
                onSelectionActiveChange = onSelectionActiveChange,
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
                onPlayTrack = onPlayTrack,
                onOpenTrack = { track, source ->
                    onOpenTrackFromPlaylist(playlistId, track, source)
                },
                onRemoveTracks = { viewModel.removeTracksFromPlaylist(playlistId, it) },
                onBatchAddToPlaylist = onBatchAddToPlaylist,
                onBatchToggleFavorite = onBatchToggleFavorite,
                onRetry = viewModel::refresh,
                onSelectionActiveChange = onSelectionActiveChange,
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
                saving = state.savingTagTrackId == trackId,
                saveError = state.tagSaveError,
                onBack = back,
                onRetryInspect = { inspectTrigger += 1 },
                onSaved = back,
                onSave = { form ->
                    viewModel.saveTags(
                        trackId = trackId,
                        edit = TrackTagEdit(
                            title = form.title,
                            artist = form.artist,
                            album = form.album,
                            lyrics = form.lyrics,
                        ),
                    )
                },
                onClearSaveError = viewModel::clearTagSaveError,
            )
        }
        composable(Routes.PLAYER) {
            val current = playback.current
            val libraryTrack = current?.let { state.track(it.id) }
            val track = libraryTrack ?: current?.let { item ->
                TrackUiModel(
                    id = item.id,
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    durationMs = item.durationMs,
                )
            }
            PlayerScreen(
                snapshot = playback,
                track = track,
                onBack = back,
                onOpenQueue = {
                    navController.navigate(Routes.QUEUE) { launchSingleTop = true }
                },
                onOpenMore = {
                    if (track != null) onOpenPlayerMore(track)
                },
                onGoLibrary = { navigateTop(Routes.LIBRARY) },
                onToggleFavorite = {
                    if (track != null) viewModel.toggleFavorite(track.id)
                },
                onTogglePlayPause = onTogglePlayPause,
                onNext = onNextTrack,
                onPrevious = onPreviousTrack,
                onCycleMode = viewModel::cyclePlayMode,
                onSeek = viewModel::seekTo,
                onRetry = onRetryPlayback,
                onRemoveCurrent = {
                    playback.queueIndex?.let { onRemoveFromQueue(it) }
                },
                onDismissInterruption = onClearInterruption,
                onSetSpeed = onSetSpeed,
                onSetSleepMinutes = onSetSleepMinutes,
                onSetSleepAfterCurrent = onSetSleepAfterCurrent,
                onClearSleepTimer = onClearSleepTimer,
                spectrumFlow = viewModel.spectrum,
                onSpectrumVisibilityChanged = viewModel::setSpectrumConsumerActive,
                onOpenLyrics = {
                    navController.navigate(Routes.LYRICS) { launchSingleTop = true }
                },
                onOpenEqualizer = {
                    navController.navigate(Routes.EQUALIZER) { launchSingleTop = true }
                },
            )
        }
        composable(Routes.LYRICS) {
            val current = playback.current
            val libraryTrack = current?.let { state.track(it.id) }
            val trackTitle = libraryTrack?.title?.takeIf { it.isNotBlank() }
                ?: current?.title?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.unknown_title)
            val trackArtist = (libraryTrack?.artist ?: current?.artist).orEmpty()
            val trackId = current?.id
            ImmersiveLyricsScreen(
                snapshot = playback,
                trackTitle = trackTitle,
                trackArtist = trackArtist,
                lyrics = state.lyrics,
                offsetMs = trackId?.let { state.lyricOffsets[it] } ?: 0L,
                onBack = back,
                onSeekLine = viewModel::seekTo,
                onStepOffset = { delta ->
                    trackId?.let { viewModel.adjustLyricOffset(it, delta) }
                },
                onResetOffset = {
                    trackId?.let { viewModel.setLyricOffset(it, 0L) }
                },
                onRetryLyrics = viewModel::retryLyrics,
                onPrevious = onPreviousTrack,
                onTogglePlayPause = onTogglePlayPause,
                onNext = onNextTrack,
                onSeek = viewModel::seekTo,
            )
        }
        composable(Routes.EQUALIZER) {
            EqualizerScreen(
                dsp = state.dsp,
                onBack = back,
                onSetEqEnabled = viewModel::setEqEnabled,
                onSelectPreset = viewModel::selectEqPreset,
                onSetBandGain = viewModel::setEqBandGain,
                onSetLoudnessEnabled = viewModel::setLoudnessEnabled,
                onReset = viewModel::resetDsp,
            )
        }
        composable(Routes.QUEUE) {
            QueueScreen(
                snapshot = playback,
                canAddTracks = state.tracks.isNotEmpty(),
                onBack = back,
                onJump = { index -> onJumpQueue(index) },
                onPlayNext = { item -> viewModel.playNextItem(item) },
                onRemove = onRemoveFromQueue,
                onClear = onClearQueue,
                onAddTracks = {
                    navController.navigate(Routes.QUEUE_ADD) { launchSingleTop = true }
                },
                onGoLibrary = { navigateTop(Routes.LIBRARY) },
                onOpenPlayer = {
                    if (currentRoute != Routes.PLAYER) {
                        navController.navigate(Routes.PLAYER) { launchSingleTop = true }
                    }
                },
            )
        }
        composable(Routes.QUEUE_ADD) {
            QueueAddTracksScreen(
                allTracks = state.tracks,
                onBack = back,
                onImportMusic = {
                    back()
                    navigateTop(Routes.LIBRARY)
                    onRequestImport()
                },
                onAdd = { ids ->
                    val selected = ids.mapNotNull { state.track(it) }
                    viewModel.appendToQueue(selected)
                    back()
                },
            )
        }
    }
}
