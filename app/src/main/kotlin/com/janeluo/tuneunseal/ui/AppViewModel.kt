package com.janeluo.tuneunseal.ui

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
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
import com.janeluo.tuneunseal.designsystem.model.TrackEditability
import com.janeluo.tuneunseal.library.TrackEditability as LibTrackEditability
import com.janeluo.tuneunseal.designsystem.model.TrackInspectionUi
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel
import com.janeluo.tuneunseal.designsystem.model.buildAlbumUiModels
import com.janeluo.tuneunseal.designsystem.model.buildArtistUiModels
import com.janeluo.tuneunseal.library.M3uImportOutcome
import com.janeluo.tuneunseal.library.ScanReport
import com.janeluo.tuneunseal.library.TrackTagEdit
import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.Playlist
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
    val scanning: Boolean = false,
    val importingM3u: Boolean = false,
    val exportingPlaylistId: String? = null,
) {
    fun track(id: String): TrackUiModel? = tracks.firstOrNull { it.id == id }
    fun favoriteTracks(): List<TrackUiModel> {
        val byId = tracks.associateBy { it.id }
        return favorites.mapNotNull { byId[it] }
    }
    fun historyTracks(): List<TrackUiModel> {
        val byId = tracks.associateBy { it.id }
        return history.mapNotNull { byId[it] }
    }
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
class AppViewModel(private val gateway: LibraryGateway) : ViewModel() {

    private val _state = MutableStateFlow(AppUiState())
    val state: StateFlow<AppUiState> = _state.asStateFlow()

    private val _importResult = MutableStateFlow<ImportResultUi?>(null)
    val importResult: StateFlow<ImportResultUi?> = _importResult.asStateFlow()

    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private var resultSeq = 0L

    init {
        refresh()
    }

    private fun nextResultId(): Long = ++resultSeq

    private fun emit(event: UiEvent) {
        _events.trySend(event)
    }

    fun readable(t: Throwable): String = (t as? CoreError)?.message ?: "未知错误"

    fun refresh() {
        viewModelScope.launch { loadNow() }
    }

    private suspend fun loadNow() {
        try {
            val snapshot = gateway.load()
            applySnapshot(snapshot)
            _state.update { it.copy(loading = false, loadError = false) }
        } catch (_: Throwable) {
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
        _state.update {
            it.copy(
                tracks = uiTracks,
                albums = buildAlbumUiModels(uiTracks),
                artists = buildArtistUiModels(uiTracks),
                playlists = snapshot.playlists,
                favorites = snapshot.favorites,
                history = snapshot.history,
            )
        }
    }

    // -----------------------------------------------------------------------
    // Import / scan
    // -----------------------------------------------------------------------

    fun importFolder(treeUri: String) {
        if (_state.value.scanning) return
        _state.update { it.copy(scanning = true) }
        viewModelScope.launch {
            try {
                val report = gateway.addTree(treeUri)
                loadNow()
                _state.update { it.copy(scanning = false) }
                if (report.errors.any { it.startsWith("文件夹不存在") } && report.tracks.isEmpty()) {
                    emit(UiEvent.Message(DsR.string.error_permission))
                } else {
                    _importResult.value = scanResult(report)
                }
            } catch (t: Throwable) {
                _state.update { it.copy(scanning = false) }
                _importResult.value = errorResult(readable(t))
            }
        }
    }

    fun importFiles(uris: List<String>) {
        if (uris.isEmpty() || _state.value.scanning) return
        _state.update { it.copy(scanning = true) }
        viewModelScope.launch {
            try {
                val encryptedSelected = uris.count { uri ->
                    val name = gateway.displayName(uri) ?: return@count false
                    com.janeluo.tuneunseal.model.isEncryptedAudioExtension(Formatters.extensionOf(name))
                }
                val report = gateway.importFiles(uris)
                loadNow()
                _state.update { it.copy(scanning = false) }
                _importResult.value = ImportResultMapping.adjustEncryptedSelection(
                    scanResult(report),
                    encryptedSelected,
                )
            } catch (t: Throwable) {
                _state.update { it.copy(scanning = false) }
                _importResult.value = errorResult(readable(t))
            }
        }
    }

    fun rescan() {
        if (_state.value.scanning) return
        _state.update { it.copy(scanning = true) }
        viewModelScope.launch {
            try {
                val report = gateway.rescan()
                loadNow()
                _state.update { it.copy(scanning = false) }
                emit(
                    UiEvent.Message(
                        DsR.string.library_scan_complete,
                        listOf(report.tracks.size, report.skipped),
                    ),
                )
            } catch (t: Throwable) {
                _state.update { it.copy(scanning = false) }
                emit(UiEvent.Message(DsR.string.error_generic, listOf(readable(t))))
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
        if (_state.value.importingM3u) return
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
                _state.update { it.copy(importingM3u = false) }
                _importResult.value = ImportResultMapping.fromError(
                    nextResultId(),
                    ImportResultUi.Kind.M3U,
                    readable(t),
                )
            }
        }
    }

    private fun m3uResult(outcome: M3uImportOutcome): ImportResultUi =
        ImportResultMapping.fromM3u(nextResultId(), outcome)

    fun suggestedExportFileName(playlistId: String): String =
        gateway.suggestedExportFileName(playlistId).ifBlank { "playlist.m3u8" }

    fun exportPlaylist(playlistId: String, targetUri: String) {
        if (_state.value.exportingPlaylistId != null) return
        _state.update { it.copy(exportingPlaylistId = playlistId) }
        viewModelScope.launch {
            try {
                gateway.exportPlaylist(playlistId, targetUri)
                val name = gateway.displayName(targetUri)?.takeIf { it.isNotBlank() }
                    ?: suggestedExportFileName(playlistId)
                emit(UiEvent.Message(DsR.string.m3u_exported, listOf(name)))
            } catch (t: Throwable) {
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
                emit(UiEvent.Message(DsR.string.error_generic, listOf(readable(t))))
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            try {
                gateway.clearHistory()
                loadNow()
                emit(UiEvent.Message(DsR.string.recent_cleared))
            } catch (t: Throwable) {
                emit(UiEvent.Message(DsR.string.error_generic, listOf(readable(t))))
            }
        }
    }

    // -----------------------------------------------------------------------
    // Track inspection / tag editing
    // -----------------------------------------------------------------------

    suspend fun inspectTrack(trackId: String): TrackInspectionUi? {
        val inspection = gateway.inspectTrack(trackId) ?: return null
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
            localSourceLabel = null,
            lyrics = track.lyrics,
        )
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

    fun saveTags(trackId: String, edit: TrackTagEdit, onResult: (TagSaveOutcome) -> Unit) {
        viewModelScope.launch {
            try {
                gateway.editTags(trackId, edit)
                loadNow()
                onResult(TagSaveOutcome.Saved)
                emit(UiEvent.Message(DsR.string.tag_saved))
            } catch (t: Throwable) {
                onResult(TagSaveOutcome.Failed(readable(t)))
            }
        }
    }

    companion object {
        fun factory(gateway: LibraryGateway): ViewModelProvider.Factory = viewModelFactory {
            initializer { AppViewModel(gateway) }
        }

        fun androidFactory(context: android.content.Context): ViewModelProvider.Factory =
            factory(AndroidLibraryGateway(context))
    }
}
