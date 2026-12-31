package com.janeluo.tuneunseal.library

import android.content.Context
import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.LibraryData
import com.janeluo.tuneunseal.model.Playlist
import com.janeluo.tuneunseal.model.Track
import com.janeluo.tuneunseal.model.isEncryptedAudioExtension
import com.janeluo.tuneunseal.model.isSupportedExtension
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
 * it is removed; single-document permissions are persisted on import and
 * released when the single-file entry is removed.
 */
class LibraryManager internal constructor(
    private val store: Store,
    private val docIo: DocumentIo,
    private val permissions: UriPermissionController,
    private val coverCache: CoverCache,
    private val platformMetadata: PlatformMetadataReader?,
    private val clock: () -> Long,
) {
    constructor(
        context: Context,
        store: Store,
        clock: () -> Long = { System.currentTimeMillis() },
    ) : this(
        store = store,
        docIo = AndroidSafDocumentIo(context.applicationContext.contentResolver),
        permissions = SafPermissions(context.applicationContext.contentResolver),
        coverCache = CoverCache(store.coversDir),
        platformMetadata = MediaMetadataRetrieverMetadataReader(context.applicationContext),
        clock = clock,
    )

    private val engine = LibraryEngine(
        docIo = docIo,
        coverCache = coverCache,
        platformMetadata = platformMetadata,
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

    private fun registerPersistedRoots(library: LibraryData) {
        for (root in library.roots) docIo.registerTreeRoot(root)
    }

    /**
     * Persist the SAF tree grant and add/scan the folder root. Returns the
     * scan report (tracks, skipped count, encrypted/skip/error messages).
     */
    fun addTree(treeUri: String, requestWrite: Boolean = true): Future<ScanReport> = submit {
        val persisted = try {
            permissions.persistTreePermission(treeUri, requestWrite)
        } catch (_: Exception) {
            false
        }
        docIo.registerTreeRoot(treeUri)
        store.jsonStore.locked {
            val library = store.loadLibrary()
            val change = engine.addRoot(library, treeUri)
            store.saveLibrary(change.library)
            val report = change.report
            if (persisted) {
                report
            } else {
                val message = "无法持久化文件夹访问权限：$treeUri"
                val issue = ScanIssue(ScanIssueKind.PERMISSION_DENIED, message)
                report.copy(
                    errors = listOf(message) + report.errors,
                    issues = listOf(issue) + report.issues,
                )
            }
        }
    }

    /**
     * Import individual documents (`ACTION_OPEN_DOCUMENT` multi-select).
     *
     * Each selected document URI's read grant is persisted before scanning so
     * single-file imports remain readable after process restart. A selection
     * whose persistent grant is refused is skipped and reported with a
     * readable error instead of being silently stored as unreadable.
     */
    fun importFiles(uris: List<String>): Future<ScanReport> = submit {
        store.jsonStore.locked {
            val library = store.loadLibrary()
            registerPersistedRoots(library)
            val permitted = ArrayList<String>()
            val persistIssues = ArrayList<ScanIssue>()
            for (uri in uris) {
                val name = try {
                    docIo.displayName(docIo.canonicalUri(uri))
                } catch (_: Exception) {
                    uri.substringAfterLast('/')
                }
                val ext = extensionOf(name)
                if (!isSupportedExtension(ext)) {
                    // Unsupported/encrypted selections are skipped by
                    // extension only: never read and never persist a grant.
                    permitted.add(uri)
                    continue
                }
                val canonical = docIo.canonicalUri(uri)
                val underRoot = library.roots.any { LibraryEngine.isUnderRoot(canonical, it) }
                if (underRoot) {
                    // The persisted tree grant already covers this document.
                    if (uri in permissions.persistedDocuments()) {
                        permissions.releaseDocumentPermission(uri)
                    }
                    permitted.add(uri)
                } else if (permissions.persistDocumentPermission(uri)) {
                    permitted.add(uri)
                } else {
                    // Permission failures are failures (not skips) so the result
                    // panel never double-counts one file in skipped and failed.
                    persistIssues.add(
                        ScanIssue(
                            ScanIssueKind.PERMISSION_DENIED,
                            "无法持久化文件访问权限：$uri",
                        ),
                    )
                }
            }
            val change = engine.addFiles(library, permitted)
            store.saveLibrary(change.library)
            val report = change.report
            if (persistIssues.isEmpty()) {
                report
            } else {
                report.copy(
                    errors = persistIssues.map { it.message } + report.errors,
                    issues = persistIssues + report.issues,
                )
            }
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
            engine.cleanupCovers(updated)
        }
        permissions.releasePersistable(rootUri)
        docIo.unregisterTreeRoot(rootUri)
        Unit
    }

    /**
     * Remove a single-file library entry without deleting the audio document.
     * When the track lies outside every stored root, its persisted document
     * read grant is released; tracks under a root keep the tree grant until
     * [removeTree]. Orphan covers are cleaned up.
     */
    fun removeFile(trackId: String): Future<Unit> = submit {
        var removedPath: String? = null
        val libraryAfter = store.jsonStore.locked {
            val library = store.loadLibrary()
            val track = library.tracks.firstOrNull { it.id == trackId }
                ?: throw CoreError.NotFound("歌曲不存在：$trackId")
            removedPath = track.path
            val updated = library.copy(tracks = library.tracks.filterNot { it.id == trackId })
            store.saveLibrary(updated)
            engine.cleanupCovers(updated)
            updated
        }
        val path = removedPath
        if (path != null) {
            val outsideRoots = libraryAfter.roots.none { LibraryEngine.isUnderRoot(path, it) }
            if (outsideRoots || path in permissions.persistedDocuments()) {
                permissions.releaseDocumentPermission(path)
            }
        }
        Unit
    }

    /** Clean up cover cache files whose track ID is no longer in the library. */
    fun cleanupOrphanCovers(): Future<Int> = submit {
        store.jsonStore.locked {
            engine.cleanupCovers(store.loadLibrary())
        }
    }

    /** All persisted SAF tree roots known to the app (for diagnostics/settings). */
    fun persistedTreeRoots(): List<String> = permissions.persistedRoots()

    /** All persisted single-document grants known to the app. */
    fun persistedDocumentGrants(): List<String> = permissions.persistedDocuments()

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
        val historyTimes = store.loadHistoryTimes()
        if (oldId in historyTimes) {
            val updated = LinkedHashMap<String, Long>()
            for ((key, value) in historyTimes) {
                if (key == oldId) updated[newId] = value else updated[key] = value
            }
            store.saveHistoryTimes(updated)
        }
        val session = store.loadSession()
        if (session.queue.any { it.id == oldId }) {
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
    fun formatPlaylist(playlist: Playlist, library: LibraryData): String =
        m3u.formatPlaylist(playlist, library)

    /** Expose the track list helper for callers that need a cache of editable tracks. */
    fun libraryTracks(): List<Track> = store.loadLibrary().tracks

    // -----------------------------------------------------------------------
    // Track inspection / editability (UI read-only lookups, no mutation)
    // -----------------------------------------------------------------------

    /**
     * Cheap editability check for list badges/action sheets: format + whether
     * the track sits under a registered tree root with persisted write access.
     * Tags can only be written inside an authorized tree (M1-B atomic
     * replacement needs the parent document).
     */
    /**
     * Precompute which roots currently hold persisted write grants so callers
     * classifying many tracks (e.g. a library load) query the permission IPC
     * once per root instead of once per track.
     */
    fun writeGrantedRoots(roots: List<String>): Set<String> = roots.filterTo(LinkedHashSet()) { root ->
        try {
            permissions.hasPersistedWrite(root)
        } catch (_: Exception) {
            false
        }
    }

    fun editability(
        track: Track,
        roots: List<String> = store.loadLibrary().roots,
        writeGrantedRoots: Set<String>? = null,
    ): TrackEditability {
        val canonical = try {
            docIo.canonicalUri(track.path)
        } catch (_: Exception) {
            track.path
        }
        val ext = track.format.ifBlank { pathExtension(canonical) }
        if (isEncryptedAudioExtension(ext)) return TrackEditability.ENCRYPTED_FORMAT
        if (!TagWriter.isWritableExtension(ext)) return TrackEditability.UNSUPPORTED_FORMAT
        val exists = try {
            docIo.exists(canonical)
        } catch (_: Exception) {
            false
        }
        if (!exists) return TrackEditability.MISSING
        val root = roots.firstOrNull { LibraryEngine.isUnderRoot(canonical, it) }
            ?: return TrackEditability.NOT_IN_TREE
        val hasWrite = writeGrantedRoots?.contains(root)
            ?: permissions.hasPersistedWrite(root)
        if (!hasWrite) return TrackEditability.READ_ONLY_GRANT
        return TrackEditability.EDITABLE
    }

    /**
     * Read-only track details for the tag editor and details dialog: display
     * file name, format, duration, whether a same-name `.lrc` sidecar exists
     * and the current editability. Never mutates the audio document.
     */
    fun inspectTrack(track: Track): TrackInspection {
        val canonical = try {
            docIo.canonicalUri(track.path)
        } catch (_: Exception) {
            track.path
        }
        val fileName = try {
            docIo.displayName(canonical)
        } catch (_: Exception) {
            canonical.substringBefore('?').substringAfterLast('/').ifBlank { track.title }
        }
        val format = track.format.ifBlank { pathExtension(fileName) }
        var hasLrc = false
        var sidecarLyrics: String? = null
        val parent = try {
            docIo.parentOf(canonical)
        } catch (_: Exception) {
            null
        }
        if (parent != null) {
            val lrcName = stemOfName(fileName) + ".lrc"
            val sidecarEntry = try {
                docIo.findChild(parent, lrcName)?.takeIf { !it.isDirectory }
            } catch (_: Exception) {
                null
            }
            if (sidecarEntry != null) {
                sidecarLyrics = try {
                    val bytes = docIo.readBytes(sidecarEntry.uri)
                    val text = bytes.decodeUtf8OrNull(0, bytes.size)
                    text?.takeIf { it.trim().isNotEmpty() }
                } catch (_: Exception) {
                    null
                }
                hasLrc = sidecarLyrics != null
            }
        }
        val roots = store.loadLibrary().roots
        val root = roots.firstOrNull { LibraryEngine.isUnderRoot(canonical, it) }
        val localSourceLabel = root?.let { rootUri ->
            try {
                docIo.displayName(rootUri)
            } catch (_: Exception) {
                null
            }
        }
        val lyrics = sidecarLyrics ?: track.lyrics?.takeIf { it.trim().isNotEmpty() }
        val lyricsSource = when {
            sidecarLyrics != null -> LyricsSource.SIDECAR_LRC
            !track.lyrics.isNullOrBlank() -> LyricsSource.EMBEDDED
            else -> LyricsSource.NONE
        }
        val sizeBytes = try {
            docIo.sizeBytes(canonical)
        } catch (_: Exception) {
            null
        }
        return TrackInspection(
            trackId = track.id,
            fileName = fileName,
            format = format,
            durationMs = track.durationMs,
            sizeBytes = sizeBytes,
            hasSidecarLrc = hasLrc,
            editability = editability(track, roots),
            inTree = root != null,
            localSourceLabel = localSourceLabel,
            lyricsSource = lyricsSource,
            lyrics = lyrics,
        )
    }

    private fun pathExtension(path: String): String {
        val name = path.substringBefore('?').substringAfterLast('/')
        return extensionOf(name)
    }

    private fun stemOfName(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) name else name.substring(0, dot)
    }
}
