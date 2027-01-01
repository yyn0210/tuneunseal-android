package com.janeluo.tuneunseal.data

import android.content.Context
import com.janeluo.tuneunseal.library.AndroidSafDocumentIo
import com.janeluo.tuneunseal.library.LibraryManager
import com.janeluo.tuneunseal.library.M3uImportOutcome
import com.janeluo.tuneunseal.library.ScanReport
import com.janeluo.tuneunseal.library.TagEditResult
import com.janeluo.tuneunseal.library.TrackEditability
import com.janeluo.tuneunseal.library.TrackInspection
import com.janeluo.tuneunseal.library.TrackTagEdit
import com.janeluo.tuneunseal.model.Playlist
import com.janeluo.tuneunseal.model.Track
import com.janeluo.tuneunseal.store.Store
import com.janeluo.tuneunseal.store.StoreRoots
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future

/** One consistent read of all local library files used by the UI. */
data class LibrarySnapshot(
    val tracks: List<Track>,
    val editability: Map<String, TrackEditability>,
    val playlists: List<Playlist>,
    val favorites: List<String>,
    val history: List<String>,
    /** Optional Android extension `history_times.json` (track id -> last played epoch ms). */
    val historyTimes: Map<String, Long> = emptyMap(),
)

/**
 * UI-facing abstraction over `Store` + `LibraryManager`. Everything runs off
 * the main thread; the interface exists so ViewModel tests can substitute an
 * in-memory fake without a `ContentResolver`.
 */
interface LibraryGateway {
    suspend fun load(): LibrarySnapshot
    suspend fun addTree(treeUri: String): ScanReport
    suspend fun importFiles(uris: List<String>): ScanReport
    suspend fun rescan(): ScanReport
    suspend fun importM3uDocument(uri: String): M3uImportOutcome
    suspend fun exportPlaylist(playlistId: String, targetUri: String)
    suspend fun suggestedExportFileName(playlistId: String): String
    suspend fun displayName(uri: String): String?
    suspend fun createPlaylist(name: String): Playlist
    suspend fun renamePlaylist(playlistId: String, newName: String): Playlist
    suspend fun deletePlaylist(playlistId: String): Boolean
    suspend fun addTrackToPlaylist(playlistId: String, trackId: String): Boolean
    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String): Boolean
    suspend fun toggleFavorite(trackId: String): Boolean
    suspend fun setFavorite(trackIds: List<String>, favorite: Boolean)
    suspend fun clearHistory()
    /**
     * Reads the current track details/lyrics. Returns `null` when the track
     * does not exist in the library; a real read failure throws so callers can
     * show a retryable error instead of "no lyrics".
     */
    suspend fun inspectTrack(trackId: String): TrackInspection?
    suspend fun editTags(trackId: String, edit: TrackTagEdit): TagEditResult
    /** Clears cached files only; returns how many files were removed. */
    suspend fun clearCache(): Int = 0
    /** Release background resources (called from ViewModel.onCleared). */
    fun close() {}
}

/** Production gateway backed by app-private storage and SAF. */
class AndroidLibraryGateway(context: Context) : LibraryGateway {
    private val appContext = context.applicationContext
    private val store = Store(StoreRoots.appPrivate(appContext.filesDir, appContext.cacheDir))
    private val manager = LibraryManager(appContext, store)
    private val resolver = appContext.contentResolver
    private val docIo = AndroidSafDocumentIo(resolver)

    private suspend fun <T> await(future: Future<T>): T = withContext(Dispatchers.IO) {
        try {
            future.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    override suspend fun load(): LibrarySnapshot = withContext(Dispatchers.IO) {
        val library = store.loadLibrary()
        val roots = library.roots
        val writeRoots = manager.writeGrantedRoots(roots)
        val editability = HashMap<String, TrackEditability>(library.tracks.size)
        for (track in library.tracks) {
            editability[track.id] = try {
                manager.editability(track, roots, writeRoots)
            } catch (_: Exception) {
                // Fail closed: an unreadable/unqueryable track must not be
                // presented as editable when the check itself failed.
                TrackEditability.MISSING
            }
        }
        LibrarySnapshot(
            tracks = library.tracks,
            editability = editability,
            playlists = store.loadPlaylists(),
            favorites = store.loadFavorites(),
            history = store.loadHistory(),
            historyTimes = store.loadHistoryTimes(),
        )
    }

    override suspend fun addTree(treeUri: String): ScanReport = await(manager.addTree(treeUri))
    override suspend fun importFiles(uris: List<String>): ScanReport = await(manager.importFiles(uris))
    override suspend fun rescan(): ScanReport = await(manager.rescan())
    override suspend fun importM3uDocument(uri: String): M3uImportOutcome =
        await(manager.importM3uDocument(uri))

    override suspend fun exportPlaylist(playlistId: String, targetUri: String) {
        await(manager.exportPlaylistToDocument(playlistId, targetUri))
    }

    override suspend fun suggestedExportFileName(playlistId: String): String =
        withContext(Dispatchers.IO) {
            try {
                manager.suggestedExportFileName(playlistId)
            } catch (_: Exception) {
                "playlist.m3u8"
            }
        }

    override suspend fun displayName(uri: String): String? = withContext(Dispatchers.IO) {
        try {
            docIo.displayName(uri)
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun createPlaylist(name: String): Playlist = withContext(Dispatchers.IO) {
        store.createPlaylist(name)
    }

    override suspend fun renamePlaylist(playlistId: String, newName: String): Playlist =
        withContext(Dispatchers.IO) { store.renamePlaylist(playlistId, newName) }

    override suspend fun deletePlaylist(playlistId: String): Boolean = withContext(Dispatchers.IO) {
        store.deletePlaylist(playlistId)
    }

    override suspend fun addTrackToPlaylist(playlistId: String, trackId: String): Boolean =
        withContext(Dispatchers.IO) { store.addTrackToPlaylist(playlistId, trackId) }

    override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String): Boolean =
        withContext(Dispatchers.IO) { store.removeTrackFromPlaylist(playlistId, trackId) }

    override suspend fun toggleFavorite(trackId: String): Boolean = withContext(Dispatchers.IO) {
        store.toggleFavorite(trackId)
    }

    override suspend fun setFavorite(trackIds: List<String>, favorite: Boolean) =
        withContext(Dispatchers.IO) {
            store.jsonStore.locked {
                val current = store.loadFavorites().toMutableList()
                if (favorite) {
                    for (id in trackIds) if (id !in current) current.add(id)
                } else {
                    current.removeAll(trackIds.toSet())
                }
                store.saveFavorites(current)
            }
        }

    override suspend fun clearHistory() = withContext(Dispatchers.IO) {
        store.jsonStore.locked {
            store.saveHistory(emptyList())
            store.saveHistoryTimes(emptyMap())
        }
    }

    override suspend fun inspectTrack(trackId: String): TrackInspection? = withContext(Dispatchers.IO) {
        val track = store.loadLibrary().tracks.firstOrNull { it.id == trackId } ?: return@withContext null
        // Read failures propagate to the caller (retryable error state).
        manager.inspectTrack(track)
    }

    override suspend fun editTags(trackId: String, edit: TrackTagEdit): TagEditResult =
        await(manager.editTrackTags(trackId, edit))

    override suspend fun clearCache(): Int = withContext(Dispatchers.IO) { store.clearCache() }

    override fun close() {
        manager.close()
    }
}
