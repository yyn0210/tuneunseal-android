package com.janeluo.tuneunseal.library

import android.content.Context
import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.Playlist
import com.janeluo.tuneunseal.model.Track
import com.janeluo.tuneunseal.store.Store
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

/**
 * Application-facing local library facade.
 *
 * All mutating/scanning work runs on one daemon single-thread executor, so a
 * scan/import/tag-write never runs concurrently with another (desktop
 * "single background task" rule); callers receive [Future] results and can
 * observe [isBusy]. Persisted writes go through [Store] under its data lock.
 * SAF tree permissions are persisted when a tree is added and released when
 * it is removed.
 */
class LibraryManager(
    context: Context,
    private val store: Store,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val docIo = AndroidSafDocumentIo(resolver)
    private val permissions = SafPermissions(resolver)
    private val coverCache = CoverCache(store.coversDir)
    private val engine = LibraryEngine(
        docIo = docIo,
        coverCache = coverCache,
        platformMetadata = MediaMetadataRetrieverMetadataReader(appContext),
        clock = clock,
    )
    private val m3u = M3uService(docIo, engine)
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "tuneunseal-library").apply { isDaemon = true }
    }
    private val pending = AtomicInteger(0)

    /** True while at least one library task is queued or running. */
    val isBusy: Boolean get() = pending.get() > 0

    /** Shut down the background executor (call from app teardown/tests). */
    fun close() {
        executor.shutdownNow()
    }

    private fun <T> submit(block: () -> T): Future<T> {
        pending.incrementAndGet()
        return executor.submit(Callable {
            try {
                block()
            } finally {
                pending.decrementAndGet()
            }
        })
    }

    private fun registerPersistedRoots(library: com.janeluo.tuneunseal.model.LibraryData) {
        for (root in library.roots) docIo.registerTreeRoot(root)
    }

    /**
     * Persist the SAF tree grant and add/scan the folder root. Returns the
     * scan report (tracks, skipped count, encrypted/skip/error messages).
     */
    fun addTree(treeUri: String, requestWrite: Boolean = true): Future<ScanReport> = submit {
        permissions.persistTreePermission(treeUri, requestWrite)
        docIo.registerTreeRoot(treeUri)
        store.jsonStore.locked {
            val library = store.loadLibrary()
            val change = engine.addRoot(library, treeUri)
            store.saveLibrary(change.library)
            change.report
        }
    }

    /** Import individual documents (`ACTION_OPEN_DOCUMENT` multi-select). */
    fun importFiles(uris: List<String>): Future<ScanReport> = submit {
        store.jsonStore.locked {
            val library = store.loadLibrary()
            registerPersistedRoots(library)
            val change = engine.addFiles(library, uris)
            store.saveLibrary(change.library)
            change.report
        }
    }

    /**
     * Rescan all stored roots. Single-file imports outside roots survive while
     * their document still exists; revoked/unreadable roots report errors and
     * their tracks are dropped. Orphan cover cache files are cleaned up.
     */
    fun rescan(): Future<ScanReport> = submit {
        store.jsonStore.locked {
            val library = store.loadLibrary()
            registerPersistedRoots(library)
            val change = engine.rescanRoots(library)
            store.saveLibrary(change.library)
            engine.cleanupCovers(change.library)
            change.report
        }
    }

    /** Remove a stored root, its tracks and its persisted SAF permission. */
    fun removeTree(rootUri: String): Future<Unit> = submit {
        store.jsonStore.locked {
            val library = store.loadLibrary()
            val updated = engine.removeRoot(library, rootUri)
            store.saveLibrary(updated)
        }
        permissions.releasePersistable(rootUri)
        docIo.unregisterTreeRoot(rootUri)
        Unit
    }

    /** Clean up cover cache files whose track ID is no longer in the library. */
    fun cleanupOrphanCovers(): Future<Int> = submit {
        store.jsonStore.locked {
            engine.cleanupCovers(store.loadLibrary())
        }
    }

    /** All persisted SAF roots known to the app (for diagnostics/settings). */
    fun persistedTreeRoots(): List<String> = permissions.persistedRoots()

    // -----------------------------------------------------------------------
    // Tag editing
    // -----------------------------------------------------------------------

    /**
     * Edit tags for [trackId]. On success the library track is updated and,
     * when the SAF provider changed the document URI/ID, references in
     * playlists, favorites, history, session and lyric offsets are rekeyed so
     * playback lists keep pointing at the edited file.
     */
    fun editTrackTags(trackId: String, edit: TrackTagEdit): Future<TagEditResult> = submit {
        store.jsonStore.locked {
            val library = store.loadLibrary()
            registerPersistedRoots(library)
            val track = library.tracks.firstOrNull { it.id == trackId }
                ?: throw CoreError.NotFound("歌曲不存在：$trackId")
            val result = engine.editTags(track.path, edit)
            val newId = trackIdForPath(result.path)
            val updated = track.copy(
                id = newId,
                path = result.path,
                title = result.edit.title,
                artist = result.edit.artist,
                album = result.edit.album,
                lyrics = result.edit.lyrics.takeIf { it.isNotBlank() },
            )
            val updatedTracks = library.tracks.map { if (it.id == trackId) updated else it }
            store.saveLibrary(library.copy(tracks = updatedTracks))
            if (newId != trackId || result.path != track.path) {
                rekeyTrackReferences(trackId, newId, result.path)
            }
            result
        }
    }

    private fun rekeyTrackReferences(oldId: String, newId: String, newPath: String) {
        val playlists = store.loadPlaylists()
        if (playlists.any { oldId in it.trackIds }) {
            val updated = playlists.map { playlist ->
                if (oldId !in playlist.trackIds) {
                    playlist
                } else {
                    playlist.copy(
                        trackIds = playlist.trackIds
                            .map { if (it == oldId) newId else it }
                            .distinct(),
                    )
                }
            }
            store.savePlaylists(updated)
        }
        val favorites = store.loadFavorites()
        if (oldId in favorites) {
            store.saveFavorites(favorites.map { if (it == oldId) newId else it }.distinct())
        }
        val history = store.loadHistory()
        if (oldId in history) {
            store.saveHistory(history.map { if (it == oldId) newId else it }.distinct())
        }
        val session = store.loadSession()
        if (session.queue.any { it.id == oldId || it.path != newPath && it.id == oldId }) {
            val updatedQueue = session.queue.map { item ->
                if (item.id == oldId) item.copy(id = newId, path = newPath) else item
            }
            store.saveSession(session.copy(queue = updatedQueue))
        }
        val offsets = store.loadLyricOffsets()
        if (oldId in offsets) {
            val updated = LinkedHashMap<String, Long>()
            for ((key, value) in offsets) {
                if (key == oldId) updated[newId] = value else updated[key] = value
            }
            store.saveLyricOffsets(updated)
        }
    }

    // -----------------------------------------------------------------------
    // M3U import / export
    // -----------------------------------------------------------------------

    /**
     * Import an M3U/M3U8 document selected by the user. Relative entries are
     * resolved against the selected document's parent directory; `content://`
     * entries (D-M3U exports) resolve directly. Duplicate playlist names get
     * ` (2)`, ` (3)`… via `PlaylistLogic.uniquePlaylistName`.
     */
    fun importM3uDocument(playlistDocUri: String): Future<M3uImportOutcome> = submit {
        store.jsonStore.locked {
            val library = store.loadLibrary()
            registerPersistedRoots(library)
            val bytes = try {
                docIo.readBytes(playlistDocUri)
            } catch (e: Exception) {
                throw CoreError.Io(java.io.IOException("读取歌单失败：${e.message ?: "未知错误"}", e))
            }
            val content = String(bytes, Charsets.UTF_8)
            val fileName = try {
                docIo.displayName(playlistDocUri)
            } catch (_: Exception) {
                playlistDocUri.substringAfterLast('/')
            }
            val baseDir = docIo.parentOf(playlistDocUri)
            val prepared = m3u.prepareImport(
                content = content,
                fileStem = stemOf(fileName),
                baseDirUri = baseDir,
                knownTracks = library.tracks,
            )
            m3u.applyImport(store, prepared, clock())
        }
    }

    /** Import M3U content already read by the caller (e.g. from a share intent). */
    fun importM3uContent(
        content: String,
        fileStem: String,
        baseDirUri: String?,
    ): Future<M3uImportOutcome> = submit {
        store.jsonStore.locked {
            val library = store.loadLibrary()
            registerPersistedRoots(library)
            val prepared = m3u.prepareImport(
                content = content,
                fileStem = fileStem,
                baseDirUri = baseDirUri,
                knownTracks = library.tracks,
            )
            m3u.applyImport(store, prepared, clock())
        }
    }

    /** Format content for [playlistId] without writing a file. */
    fun exportPlaylistContent(playlistId: String): String = store.jsonStore.locked {
        val library = store.loadLibrary()
        val playlist = store.loadPlaylists().firstOrNull { it.id == playlistId }
            ?: throw CoreError.NotFound("歌单不存在：$playlistId")
        m3u.formatPlaylist(playlist, library)
    }

    /** Default export document name (`<歌单名>.m3u8`) for [playlistId]. */
    fun suggestedExportFileName(playlistId: String): String = store.jsonStore.locked {
        val playlist = store.loadPlaylists().firstOrNull { it.id == playlistId }
            ?: throw CoreError.NotFound("歌单不存在：$playlistId")
        m3u.defaultExportFileName(playlist.name)
    }

    /**
     * Write the UTF-8 M3U8 export into the document URI returned by
     * `ACTION_CREATE_DOCUMENT`.
     */
    fun exportPlaylistToDocument(playlistId: String, targetUri: String): Future<Unit> = submit {
        store.jsonStore.locked {
            val library = store.loadLibrary()
            val playlist = store.loadPlaylists().firstOrNull { it.id == playlistId }
                ?: throw CoreError.NotFound("歌单不存在：$playlistId")
            val content = m3u.formatPlaylist(playlist, library)
            m3u.exportToDocument(targetUri, content)
        }
    }

    /** Expose formatted content for a playlist snapshot (tests/tools). */
    fun formatPlaylist(playlist: Playlist, library: com.janeluo.tuneunseal.model.LibraryData): String =
        m3u.formatPlaylist(playlist, library)

    /** Expose the track list helper for callers that need a cache of editable tracks. */
    fun libraryTracks(): List<Track> = store.loadLibrary().tracks
}
