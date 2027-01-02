package com.janeluo.tuneunseal.ui

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.janeluo.tuneunseal.core.designsystem.R as DsR
import com.janeluo.tuneunseal.data.AndroidLibraryGateway
import com.janeluo.tuneunseal.data.LibraryGateway
import com.janeluo.tuneunseal.data.LibrarySnapshot
import com.janeluo.tuneunseal.designsystem.format.Formatters
import com.janeluo.tuneunseal.designsystem.model.AlbumUiModel
import com.janeluo.tuneunseal.designsystem.model.ArtistUiModel
import com.janeluo.tuneunseal.designsystem.model.ImportResultUi
import com.janeluo.tuneunseal.designsystem.model.LyricsSourceUi
import com.janeluo.tuneunseal.designsystem.model.TrackEditability
import com.janeluo.tuneunseal.library.TrackEditability as LibTrackEditability
import com.janeluo.tuneunseal.designsystem.model.TrackInspectionUi
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel
import com.janeluo.tuneunseal.designsystem.model.buildAlbumUiModels
import com.janeluo.tuneunseal.designsystem.model.buildArtistUiModels
import com.janeluo.tuneunseal.library.LyricsSource as LibLyricsSource
import com.janeluo.tuneunseal.library.M3uImportOutcome
import com.janeluo.tuneunseal.library.ScanIssueKind
import com.janeluo.tuneunseal.library.ScanReport
import com.janeluo.tuneunseal.library.TrackTagEdit
import com.janeluo.tuneunseal.feature.lyrics.LyricsUiState
import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.DspSettings
import com.janeluo.tuneunseal.model.Lyrics
import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.clampLyricOffset
import com.janeluo.tuneunseal.model.defaultDspSettings
import com.janeluo.tuneunseal.model.resetToDefaults
import com.janeluo.tuneunseal.model.withEqBandGain
import com.janeluo.tuneunseal.model.withEqEnabled
import com.janeluo.tuneunseal.model.withEqPreset
import com.janeluo.tuneunseal.model.withLoudnessEnabled
import kotlinx.coroutines.Job
import com.janeluo.tuneunseal.model.Playlist
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.playback.PlaybackControllerHolder
import com.janeluo.tuneunseal.playback.PlaybackEvent
import com.janeluo.tuneunseal.playback.PlaybackSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Single UI state for the M1 local library screens. */
data class AppUiState(
    val loading: Boolean = true,
    val loadError: Boolean = false,
    val tracks: List<TrackUiModel> = emptyList(),
    val albums: List<AlbumUiModel> = emptyList(),
    val artists: List<ArtistUiModel> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val favorites: List<String> = emptyList(),
    val history: List<String> = emptyList(),
    /** Android extension `history_times.json`: track id -> last-played epoch ms. */
    val historyTimes: Map<String, Long> = emptyMap(),
    val scanning: Boolean = false,
    val importingM3u: Boolean = false,
    val exportingPlaylistId: String? = null,
    /** Track whose tag save is in flight (survives rotation via ViewModel). */
    val savingTagTrackId: String? = null,
    /** Last tag-save failure detail for the tag editor banner. */
    val tagSaveError: String? = null,
    /** Live playback snapshot owned by the process-wide controller. */
    val playback: PlaybackSnapshot = PlaybackSnapshot(),
    /** Library track id -> playable queue item (raw path kept out of UI models). */
    val queueItemsById: Map<String, QueueItem> = emptyMap(),
    /** True while the cache clear action is running on the settings page. */
    val clearingCache: Boolean = false,
    /** Persisted DSP settings (M3 equalizer / loudness). */
    val dsp: DspSettings = defaultDspSettings(),
    /** Per-track lyric offsets in ms (`lyric_offsets.json`, non-zero only). */
    val lyricOffsets: Map<String, Long> = emptyMap(),
    /** Synced lyrics of the current track (M3 immersive lyrics). */
    val lyrics: LyricsUiState = LyricsUiState.NoTrack,
) {
    /** True while any scan/import/export background task is in flight. */
    val busy: Boolean get() = scanning || importingM3u || exportingPlaylistId != null

    fun track(id: String): TrackUiModel? = tracks.firstOrNull { it.id == id }
    fun favoriteTracks(): List<TrackUiModel> {
        val byId = tracks.associateBy { it.id }
        return favorites.mapNotNull { byId[it] }
    }
    fun historyTracks(): List<TrackUiModel> {
        val byId = tracks.associateBy { it.id }
        return history.mapNotNull { byId[it] }
    }
    @Suppress("unused")
    fun playlistTracks(playlist: Playlist): List<TrackUiModel> {
        val byId = tracks.associateBy { it.id }
        return playlist.trackIds.mapNotNull { byId[it] }
    }
    fun album(name: String): AlbumUiModel? = albums.firstOrNull { it.name == name }
    fun artist(name: String): ArtistUiModel? = artists.firstOrNull { it.name == name }
}

/** One-shot snackbar message; [viewPlaylistId] adds a "View" action. */
sealed interface UiEvent {
    data class Message(
        @param:StringRes val id: Int,
        val args: List<Any> = emptyList(),
        val viewPlaylistId: String? = null,
    ) : UiEvent
}

sealed interface TagSaveOutcome {
    data object Saved : TagSaveOutcome
    data class Failed(val detail: String) : TagSaveOutcome
}

/**
 * App-scoped M1 ViewModel: owns library/playlist/favorite/history state and
 * exposes suspend-backed actions. All mutations refresh from the gateway so
 * every screen observes one consistent snapshot.
 */
class AppViewModel(
    application: Application,
    private val gateway: LibraryGateway,
) : AndroidViewModel(application) {

    private val _state = MutableStateFlow(AppUiState())
    val state: StateFlow<AppUiState> = _state.asStateFlow()

    private val controller = PlaybackControllerHolder.get(application)

    /** M4 plugin host wiring (manager + foreground `ask` prompt controller). */
    private val pluginHostBinding = com.janeluo.tuneunseal.plugin.PluginHostWiring.get(application)
    val pluginManager: com.janeluo.tuneunseal.plugin.host.PluginManager get() = pluginHostBinding.manager
    val pluginPrompter: com.janeluo.tuneunseal.feature.plugins.PluginPermissionPromptController
        get() = pluginHostBinding.prompter

    /** M5 process-wide online search/cache/download coordinator. */
    private val onlineCoordinator = com.janeluo.tuneunseal.online.OnlineHost.get(application)
    val online: StateFlow<com.janeluo.tuneunseal.feature.online.OnlineUiState> get() = onlineCoordinator.state

    private val tagSaveCoordinator = TagSaveCoordinator(
        editTags = { trackId, edit -> gateway.editTags(trackId, edit) },
        refreshLibrary = { loadNow() },
        updatePlaybackMetadata = { id, title, artist, album ->
            controller.updateTrackMetadata(id, title, artist, album)
        },
        reloadLyrics = { trackId ->
            if (lyricsTrackId == trackId) loadLyrics(trackId)
        },
    )

    private val _importResult = MutableStateFlow<ImportResultUi?>(null)
    val importResult: StateFlow<ImportResultUi?> = _importResult.asStateFlow()

    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    /** 32-band spectrum snapshot updated ~30 fps while the player page is visible and playing (M3). */
    val spectrum: StateFlow<FloatArray> get() = controller.spectrum

    /** Called by the player page lifecycle to run the spectrum loop only while visible. */
    fun setSpectrumConsumerActive(active: Boolean) = controller.setSpectrumConsumerActive(active)

    private var resultSeq = 0L
    private var lyricsJob: Job? = null
    private var lyricsTrackId: String? = null

    /** Re-runs the last import/scan action when the error sheet offers Retry. */
    private var retryAction: (() -> Unit)? = null

    init {
        viewModelScope.launch {
            controller.snapshot.collect { snapshot ->
                _state.update { it.copy(playback = snapshot) }
                onPlaybackTrackChanged(snapshot.current?.id)
            }
        }
        viewModelScope.launch {
            controller.dsp.collect { dsp ->
                _state.update { it.copy(dsp = dsp) }
            }
        }
        viewModelScope.launch {
            controller.lyricOffsets.collect { offsets ->
                _state.update { it.copy(lyricOffsets = offsets) }
            }
        }
        viewModelScope.launch {
            controller.events.collect { event ->
                when (event) {
                    PlaybackEvent.SLEEP_COUNTDOWN_EXPIRED ->
                        emit(UiEvent.Message(DsR.string.sleep_expired))
                    PlaybackEvent.SLEEP_AFTER_CURRENT_STOPPED ->
                        emit(UiEvent.Message(DsR.string.sleep_after_stopped))
                }
            }
        }
        viewModelScope.launch {
            controller.historyEvents.collect { loadNow() }
        }
        refresh()
    }

    override fun onCleared() {
        gateway.close()
        super.onCleared()
    }

    /** True while any scan/import/export is running: only one background task at a time. */
    private fun isBusy(): Boolean = _state.value.busy

    private fun nextResultId(): Long = ++resultSeq

    private fun emit(event: UiEvent) {
        _events.trySend(event)
    }

    /** Data-layer [CoreError] messages stay as-is; anything else resolves to a localized fallback. */
    fun readable(t: Throwable): String = (t as? CoreError)?.message
        ?: getApplication<Application>().getString(DsR.string.unknown_error)

    private fun Throwable.rethrowIfCancelled() {
        if (this is CancellationException) throw this
    }

    fun refresh() {
        viewModelScope.launch { loadNow() }
    }

    private suspend fun loadNow() {
        try {
            val snapshot = gateway.load()
            applySnapshot(snapshot)
            _state.update { it.copy(loading = false, loadError = false) }
        } catch (t: Throwable) {
            t.rethrowIfCancelled()
            _state.update { it.copy(loading = false, loadError = true) }
        }
    }

    private fun applySnapshot(snapshot: LibrarySnapshot) {
        val favorites = snapshot.favorites.toSet()
        val uiTracks = snapshot.tracks.map { track ->
            TrackUiModel.from(
                track = track,
                isFavorite = track.id in favorites,
                editability = mapEditability(snapshot.editability[track.id] ?: LibTrackEditability.EDITABLE),
            )
        }
        val queueItems = snapshot.tracks.associate { track ->
            track.id to QueueItem(
                id = track.id,
                title = track.title,
                artist = track.artist,
                album = track.album,
                path = track.path,
                durationMs = track.durationMs,
            )
        }
        _state.update {
            it.copy(
                tracks = uiTracks,
                albums = buildAlbumUiModels(uiTracks),
                artists = buildArtistUiModels(uiTracks),
                playlists = snapshot.playlists,
                favorites = snapshot.favorites,
                history = snapshot.history,
                historyTimes = snapshot.historyTimes,
                queueItemsById = queueItems,
            )
        }
        // Lyrics are reloaded by onPlaybackTrackChanged (track change) and by
    // TagSaveCoordinator.reloadLyrics (tag edit of the current track).
    }

    // -----------------------------------------------------------------------
    // M3: lyrics, lyric offset, DSP
    // -----------------------------------------------------------------------

    private fun onPlaybackTrackChanged(trackId: String?) {
        if (trackId == lyricsTrackId) return
        lyricsTrackId = trackId
        lyricsJob?.cancel()
        lyricsJob = null
        if (trackId == null) {
            _state.update { it.copy(lyrics = LyricsUiState.NoTrack) }
        } else {
            loadLyrics(trackId)
        }
    }

    private fun loadLyrics(trackId: String) {
        lyricsJob?.cancel()
        _state.update { it.copy(lyrics = LyricsUiState.Loading(trackId)) }
        lyricsJob = viewModelScope.launch {
            val next = loadLyricsUiState(
                trackId = trackId,
                inspect = { gateway.inspectTrack(trackId) },
                parse = Lyrics::parse,
                mapSource = ::mapLyricsSource,
            )
            if (lyricsTrackId == trackId) {
                _state.update { it.copy(lyrics = next) }
            }
        }
    }

    /** Retry loading the lyrics of the current track (error state action). */
    fun retryLyrics() {
        val trackId = lyricsTrackId ?: return
        loadLyrics(trackId)
    }

    /** Applies [settings] to the live playback pipeline and persists them. */
    fun setDsp(settings: DspSettings) = controller.setDsp(settings)

    fun setEqEnabled(enabled: Boolean) =
        controller.setDsp(controller.dsp.value.withEqEnabled(enabled))

    fun selectEqPreset(presetId: String) =
        controller.setDsp(controller.dsp.value.withEqPreset(presetId))

    fun setEqBandGain(index: Int, gainDb: Double) =
        controller.setDsp(controller.dsp.value.withEqBandGain(index, gainDb))

    fun setLoudnessEnabled(enabled: Boolean) =
        controller.setDsp(controller.dsp.value.withLoudnessEnabled(enabled))

    fun resetDsp() = controller.setDsp(controller.dsp.value.resetToDefaults())

    fun setLyricOffset(trackId: String, offsetMs: Long) =
        controller.setLyricOffset(trackId, offsetMs)

    /** Steps the per-track lyric offset by [deltaMs], clamped to ±10 s. */
    fun adjustLyricOffset(trackId: String, deltaMs: Long) {
        val current = controller.lyricOffsets.value[trackId] ?: 0L
        controller.setLyricOffset(trackId, clampLyricOffset(current + deltaMs))
    }

    // -----------------------------------------------------------------------
    // Playback (M2)
    // -----------------------------------------------------------------------

    private fun queueItemFor(track: TrackUiModel): QueueItem? =
        _state.value.queueItemsById[track.id]

    /**
     * Plays [source] as the queue starting at [track]. Tracks without a raw
     * library entry (e.g. a removed row) are skipped; an empty result falls
     * back to a single-track queue for [track] when its queue item is known.
     */
    fun playTrack(source: List<TrackUiModel>, track: TrackUiModel) {
        val byId = _state.value.queueItemsById
        val items = source.mapNotNull { byId[it.id] }
        val startIndex = items.indexOfFirst { it.id == track.id }
        if (startIndex >= 0) {
            controller.playQueue(items, startIndex)
            return
        }
        val single = byId[track.id] ?: return
        controller.playQueue(listOf(single), 0)
    }

    fun playNext(track: TrackUiModel) {
        val item = queueItemFor(track) ?: return
        controller.playNext(item)
    }

    fun playNextItem(item: QueueItem) = controller.playNext(item)

    fun appendToQueue(tracks: List<TrackUiModel>) {
        val byId = _state.value.queueItemsById
        val items = tracks.mapNotNull { byId[it.id] }
        if (items.isEmpty()) return
        controller.appendToQueue(items)
        emit(UiEvent.Message(DsR.string.queue_added, listOf(items.size)))
    }

    fun togglePlayPause() = controller.togglePlayPause()
    fun nextTrack() = controller.next()
    fun previousTrack() = controller.previous()
    fun seekTo(positionMs: Long) = controller.seek(positionMs)
    fun jumpToQueue(index: Int) = controller.jumpTo(index)
    fun removeFromQueue(index: Int) = controller.removeFromQueue(index)
    fun clearQueue() = controller.clearQueue()
    fun retryPlayback() = controller.retry()
    fun stopPlayback() = controller.stop()
    fun cyclePlayMode() = controller.cycleMode()
    fun setPlayMode(mode: PlayMode) = controller.setMode(mode)
    fun setPlaybackSpeed(speed: Double) = controller.setSpeed(speed)
    fun setSleepTimerMinutes(minutes: Int) = controller.setSleepCountdown(minutes)
    fun setSleepAfterCurrent() = controller.setSleepAfterCurrent()
    fun clearSleepTimer() = controller.clearSleepTimer()
    fun clearInterruption() = controller.clearInterruption()

    /** Clears cached files only (library/playlists/history/session stay intact). */
    fun clearCache(onResult: (removed: Int?, error: String?) -> Unit = { _, _ -> }) {
        if (_state.value.clearingCache) return
        _state.update { it.copy(clearingCache = true) }
        viewModelScope.launch {
            try {
                val removed = gateway.clearCache()
                _state.update { it.copy(clearingCache = false) }
                onResult(removed, null)
                emit(UiEvent.Message(DsR.string.settings_cache_cleared, listOf(removed)))
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                val detail = readable(t)
                _state.update { it.copy(clearingCache = false) }
                onResult(null, detail)
                emit(UiEvent.Message(DsR.string.settings_cache_clear_failed, listOf(detail)))
            }
        }
    }

    // -----------------------------------------------------------------------
    // Import / scan
    // -----------------------------------------------------------------------

    fun importFolder(treeUri: String) {
        if (isBusy()) return
        retryAction = { importFolder(treeUri) }
        _state.update { it.copy(scanning = true) }
        viewModelScope.launch {
            try {
                val report = gateway.addTree(treeUri)
                loadNow()
                _state.update { it.copy(scanning = false) }
                if (report.issues.any { it.kind == ScanIssueKind.ROOT_MISSING } && report.tracks.isEmpty()) {
                    emit(UiEvent.Message(DsR.string.error_permission))
                } else {
                    _importResult.value = scanResult(report)
                }
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                _state.update { it.copy(scanning = false) }
                _importResult.value = errorResult(readable(t))
            }
        }
    }

    fun importFiles(uris: List<String>) {
        if (uris.isEmpty() || isBusy()) return
        retryAction = { importFiles(uris) }
        _state.update { it.copy(scanning = true) }
        viewModelScope.launch {
            try {
                val report = gateway.importFiles(uris)
                loadNow()
                _state.update { it.copy(scanning = false) }
                // Encrypted selections are already classified by the data layer
                // (ScanReport.skippedReasons), so no message-prefix heuristics.
                _importResult.value = scanResult(report)
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                _state.update { it.copy(scanning = false) }
                _importResult.value = errorResult(readable(t))
            }
        }
    }

    fun rescan() {
        if (isBusy()) return
        retryAction = { rescan() }
        val before = _state.value.tracks.size
        _state.update { it.copy(scanning = true) }
        viewModelScope.launch {
            try {
                val report = gateway.rescan()
                loadNow()
                _state.update { it.copy(scanning = false) }
                if (report.issues.isNotEmpty() || report.skipped > 0) {
                    // Surface skipped/failed details in the result sheet instead
                    // of silently dropping them into a one-line snackbar.
                    _importResult.value = scanResult(report)
                } else {
                    val added = (report.tracks.size - before).coerceAtLeast(0)
                    emit(
                        UiEvent.Message(
                            DsR.string.library_scan_complete_added,
                            listOf(report.tracks.size, added, report.skipped),
                        ),
                    )
                }
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                _state.update { it.copy(scanning = false) }
                _importResult.value = errorResult(readable(t))
            }
        }
    }

    private fun scanResult(report: ScanReport): ImportResultUi =
        ImportResultMapping.fromScan(nextResultId(), report)

    private fun errorResult(detail: String): ImportResultUi =
        ImportResultMapping.fromError(nextResultId(), ImportResultUi.Kind.SCAN, detail)

    fun dismissImportResult() {
        _importResult.value = null
    }

    // -----------------------------------------------------------------------
    // M3U import / export
    // -----------------------------------------------------------------------

    fun importM3u(uri: String) {
        if (isBusy()) return
        retryAction = { importM3u(uri) }
        viewModelScope.launch {
            val name = gateway.displayName(uri) ?: uri
            val ext = Formatters.extensionOf(name)
            if (ext != "m3u" && ext != "m3u8") {
                emit(UiEvent.Message(DsR.string.error_m3u_type))
                return@launch
            }
            _state.update { it.copy(importingM3u = true) }
            try {
                val outcome = gateway.importM3uDocument(uri)
                loadNow()
                _state.update { it.copy(importingM3u = false) }
                _importResult.value = m3uResult(outcome)
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                _state.update { it.copy(importingM3u = false) }
                _importResult.value = ImportResultMapping.fromError(
                    nextResultId(),
                    ImportResultUi.Kind.M3U,
                    readable(t),
                )
            }
        }
    }

    /** Retry the last import/scan after an error result sheet. */
    fun retryLastImport() {
        val action = retryAction ?: return
        if (isBusy()) return
        _importResult.value = null
        action()
    }

    private fun m3uResult(outcome: M3uImportOutcome): ImportResultUi =
        ImportResultMapping.fromM3u(nextResultId(), outcome)

    /** Suggested export document name; runs on the gateway IO dispatcher. */
    suspend fun suggestedExportFileName(playlistId: String): String =
        gateway.suggestedExportFileName(playlistId).ifBlank { "playlist.m3u8" }

    fun exportPlaylist(playlistId: String, targetUri: String) {
        if (_state.value.busy) return
        _state.update { it.copy(exportingPlaylistId = playlistId) }
        viewModelScope.launch {
            try {
                gateway.exportPlaylist(playlistId, targetUri)
                val name = gateway.displayName(targetUri)?.takeIf { it.isNotBlank() }
                    ?: suggestedExportFileName(playlistId)
                emit(UiEvent.Message(DsR.string.m3u_exported, listOf(name)))
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                emit(UiEvent.Message(DsR.string.error_export, listOf(readable(t))))
            } finally {
                _state.update { it.copy(exportingPlaylistId = null) }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Playlists
    // -----------------------------------------------------------------------

    fun createPlaylist(
        name: String,
        addTrackIds: List<String> = emptyList(),
        onResult: (error: String?, createdId: String?) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val created = gateway.createPlaylist(name)
                var added = 0
                var skipped = 0
                if (addTrackIds.isNotEmpty()) {
                    val ids = addTrackIds.distinct()
                    for (trackId in ids) {
                        if (gateway.addTrackToPlaylist(created.id, trackId)) added += 1 else skipped += 1
                    }
                }
                loadNow()
                onResult(null, created.id)
                if (addTrackIds.isEmpty()) {
                    emit(UiEvent.Message(DsR.string.playlist_created, listOf(created.name)))
                } else if (added == 0) {
                    emit(UiEvent.Message(DsR.string.playlist_all_already_added, listOf(created.name)))
                } else if (skipped == 0) {
                    emit(
                        UiEvent.Message(
                            DsR.string.playlist_added_batch,
                            listOf(added, created.name),
                            viewPlaylistId = created.id,
                        ),
                    )
                } else {
                    emit(
                        UiEvent.Message(
                            DsR.string.playlist_added_batch_skipped,
                            listOf(added, created.name, skipped),
                            viewPlaylistId = created.id,
                        ),
                    )
                }
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                onResult(readable(t), null)
            }
        }
    }

    fun renamePlaylist(playlistId: String, newName: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            try {
                val renamed = gateway.renamePlaylist(playlistId, newName)
                loadNow()
                onResult(null)
                emit(UiEvent.Message(DsR.string.playlist_renamed, listOf(renamed.name)))
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                onResult(readable(t))
            }
        }
    }

    fun deletePlaylist(playlistId: String) {
        viewModelScope.launch {
            val name = _state.value.playlists.firstOrNull { it.id == playlistId }?.name
            try {
                gateway.deletePlaylist(playlistId)
                loadNow()
                if (name != null) {
                    emit(UiEvent.Message(DsR.string.playlist_deleted, listOf(name)))
                }
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                emit(UiEvent.Message(DsR.string.playlist_delete_failed, listOf(readable(t))))
            }
        }
    }

    fun addTracksToPlaylist(playlistId: String, trackIds: List<String>) {
        val ids = trackIds.distinct()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val name = _state.value.playlists.firstOrNull { it.id == playlistId }?.name ?: return@launch
            try {
                var added = 0
                var skipped = 0
                for (id in ids) {
                    if (gateway.addTrackToPlaylist(playlistId, id)) added += 1 else skipped += 1
                }
                loadNow()
                when {
                    added == 0 -> emit(UiEvent.Message(DsR.string.playlist_all_already_added, listOf(name)))
                    ids.size == 1 && skipped == 0 -> emit(
                        UiEvent.Message(
                            DsR.string.playlist_added_to_name,
                            listOf(name),
                            viewPlaylistId = playlistId,
                        ),
                    )
                    skipped == 0 -> emit(
                        UiEvent.Message(
                            DsR.string.playlist_added_batch,
                            listOf(added, name),
                            viewPlaylistId = playlistId,
                        ),
                    )
                    else -> emit(
                        UiEvent.Message(
                            DsR.string.playlist_added_batch_skipped,
                            listOf(added, name, skipped),
                            viewPlaylistId = playlistId,
                        ),
                    )
                }
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                emit(UiEvent.Message(DsR.string.error_generic, listOf(readable(t))))
            }
        }
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        viewModelScope.launch {
            val title = _state.value.track(trackId)?.title
            try {
                val removed = gateway.removeTrackFromPlaylist(playlistId, trackId)
                loadNow()
                if (removed && title != null) {
                    emit(UiEvent.Message(DsR.string.playlist_remove_track, listOf(title)))
                }
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                emit(UiEvent.Message(DsR.string.error_generic, listOf(readable(t))))
            }
        }
    }

    fun removeTracksFromPlaylist(playlistId: String, trackIds: List<String>) {
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            try {
                var removed = 0
                for (id in trackIds.distinct()) {
                    if (gateway.removeTrackFromPlaylist(playlistId, id)) removed += 1
                }
                loadNow()
                if (removed > 0) {
                    emit(UiEvent.Message(DsR.string.playlist_removed_count, listOf(removed)))
                }
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                emit(UiEvent.Message(DsR.string.error_generic, listOf(readable(t))))
            }
        }
    }

    // -----------------------------------------------------------------------
    // Favorites / history
    // -----------------------------------------------------------------------

    fun toggleFavorite(trackId: String) {
        viewModelScope.launch {
            try {
                val state = gateway.toggleFavorite(trackId)
                loadNow()
                emit(
                    UiEvent.Message(
                        if (state) DsR.string.favorites_added else DsR.string.favorites_removed,
                    ),
                )
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                emit(UiEvent.Message(DsR.string.error_generic, listOf(readable(t))))
            }
        }
    }

    fun toggleFavoriteBatch(trackIds: List<String>) {
        val ids = trackIds.distinct()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val current = _state.value.favorites.toSet()
            val allFavorite = ids.all { it in current }
            try {
                gateway.setFavorite(ids, !allFavorite)
                loadNow()
                emit(
                    UiEvent.Message(
                        if (allFavorite) DsR.string.favorites_batch_removed else DsR.string.favorites_batch_added,
                        listOf(ids.size),
                    ),
                )
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                emit(UiEvent.Message(DsR.string.error_generic, listOf(readable(t))))
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            try {
                gateway.clearHistory()
                controller.onHistoryCleared()
                loadNow()
                emit(UiEvent.Message(DsR.string.recent_cleared))
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                emit(UiEvent.Message(DsR.string.error_generic, listOf(readable(t))))
            }
        }
    }

    // -----------------------------------------------------------------------
    // Track inspection / tag editing
    // -----------------------------------------------------------------------

    suspend fun inspectTrack(trackId: String): TrackInspectionUi? {
        val inspection = try {
            gateway.inspectTrack(trackId)
        } catch (t: Throwable) {
            t.rethrowIfCancelled()
            null
        } ?: return null
        val track = _state.value.track(trackId) ?: return null
        return TrackInspectionUi(
            trackId = inspection.trackId,
            fileName = inspection.fileName,
            format = inspection.format,
            durationMs = inspection.durationMs,
            sizeBytes = inspection.sizeBytes,
            hasSidecarLrc = inspection.hasSidecarLrc,
            editability = mapEditability(inspection.editability),
            inTree = inspection.inTree,
            localSourceLabel = inspection.localSourceLabel,
            lyricsSource = mapLyricsSource(inspection.lyricsSource),
            lyrics = inspection.lyrics ?: track.lyrics,
        )
    }

    private fun mapLyricsSource(source: LibLyricsSource): LyricsSourceUi = when (source) {
        LibLyricsSource.SIDECAR_LRC -> LyricsSourceUi.SIDECAR_LRC
        LibLyricsSource.EMBEDDED -> LyricsSourceUi.EMBEDDED
        LibLyricsSource.NONE -> LyricsSourceUi.NONE
    }

    private fun mapEditability(editability: LibTrackEditability): TrackEditability =
        when (editability) {
            LibTrackEditability.EDITABLE -> TrackEditability.EDITABLE
            LibTrackEditability.UNSUPPORTED_FORMAT -> TrackEditability.UNSUPPORTED_FORMAT
            LibTrackEditability.ENCRYPTED_FORMAT -> TrackEditability.ENCRYPTED_FORMAT
            LibTrackEditability.READ_ONLY_GRANT -> TrackEditability.READ_ONLY_GRANT
            LibTrackEditability.NOT_IN_TREE -> TrackEditability.NOT_IN_TREE
            LibTrackEditability.MISSING -> TrackEditability.MISSING
        }

    fun saveTags(
        trackId: String,
        edit: TrackTagEdit,
        onResult: (TagSaveOutcome) -> Unit = {},
    ) {
        if (_state.value.savingTagTrackId != null) return
        _state.update { it.copy(savingTagTrackId = trackId, tagSaveError = null) }
        viewModelScope.launch {
            try {
                tagSaveCoordinator.save(trackId, edit)
                _state.update { it.copy(savingTagTrackId = null) }
                onResult(TagSaveOutcome.Saved)
                emit(UiEvent.Message(DsR.string.tag_saved))
            } catch (t: Throwable) {
                t.rethrowIfCancelled()
                val detail = readable(t)
                _state.update { it.copy(savingTagTrackId = null, tagSaveError = detail) }
                onResult(TagSaveOutcome.Failed(detail))
            }
        }
    }

    /** Clear the tag editor error banner (user edits the form or retries). */
    fun clearTagSaveError() {
        if (_state.value.tagSaveError != null) {
            _state.update { it.copy(tagSaveError = null) }
        }
    }

    // -----------------------------------------------------------------------
    // Online search / playback cache / downloads (M5)
    // -----------------------------------------------------------------------

    fun refreshOnlineSources() = onlineCoordinator.refreshSources()

    fun setOnlineQuery(query: String) = onlineCoordinator.setQuery(query)

    fun setOnlineFilter(filter: String) = onlineCoordinator.setFilter(filter)

    fun setOnlineShowHidden(show: Boolean) = onlineCoordinator.setShowHidden(show)

    fun toggleOnlineSelection(track: com.janeluo.tuneunseal.online.OnlineTrack) =
        onlineCoordinator.toggleSelect(track)

    fun toggleOnlineSelectAll(select: Boolean) = onlineCoordinator.toggleSelectAll(select)

    fun searchOnline() = onlineCoordinator.search()

    fun playOnline(track: com.janeluo.tuneunseal.online.OnlineTrack) = onlineCoordinator.play(track)

    fun downloadOnline(track: com.janeluo.tuneunseal.online.OnlineTrack) =
        onlineCoordinator.downloadSingle(track)

    fun downloadOnlineBatch(tracks: List<com.janeluo.tuneunseal.online.OnlineTrack>) =
        onlineCoordinator.downloadBatch(tracks)

    fun toggleOnlineSource(sourceId: String, selected: Boolean) =
        onlineCoordinator.toggleSource(sourceId, selected)

    fun selectAllOnlineSources(select: Boolean) = onlineCoordinator.selectAllSources(select)

    fun setOnlineLimit(limit: Int) = onlineCoordinator.setLimit(limit)

    fun setOnlineDownloadDir(treeUri: String) = onlineCoordinator.setDownloadDir(treeUri)

    fun restoreDefaultOnlineDownloadDir() = onlineCoordinator.setDownloadDir("")

    companion object {
        fun factory(
            application: Application,
            gateway: LibraryGateway,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { AppViewModel(application, gateway) }
        }

        fun androidFactory(context: android.content.Context): ViewModelProvider.Factory {
            val app = context.applicationContext as Application
            return factory(app, AndroidLibraryGateway(app))
        }
    }
}
