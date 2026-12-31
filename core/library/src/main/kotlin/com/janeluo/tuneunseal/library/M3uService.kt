package com.janeluo.tuneunseal.library

import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.LibraryData
import com.janeluo.tuneunseal.model.Playlist
import com.janeluo.tuneunseal.model.PlaylistLogic
import com.janeluo.tuneunseal.model.Track
import com.janeluo.tuneunseal.model.isEncryptedAudioExtension
import com.janeluo.tuneunseal.model.isSupportedExtension
import com.janeluo.tuneunseal.store.Store
import java.io.IOException

/** Result of applying an M3U import to persisted library/playlists. */
data class M3uImportOutcome(
    val playlist: Playlist,
    val library: LibraryData,
    val playlists: List<Playlist>,
    /** Total entries skipped during parse/resolution (URLs, absolute paths, missing/unsupported). */
    val skipped: Int,
    /** Number of newly scanned tracks merged into the library. */
    val newTrackCount: Int,
    /** Skipped entries grouped by reason. */
    val skippedReasons: Map<M3uSkipReason, Int> = emptyMap(),
)

/**
 * SAF-backed M3U/M3U8 import/export orchestration. Pure parsing/formatting
 * lives in [M3u]; this class resolves entries through [DocumentIo] and scans
 * new supported documents with [LibraryEngine].
 */
class M3uService(
    private val docIo: DocumentIo,
    private val engine: LibraryEngine,
) {

    /**
     * Parse [content] and prepare its import:
     * - `#PLAYLIST`/file-stem/`导入的歌单` name priority;
     * - known tracks matched by id or path;
     * - relative entries resolved against [baseDirUri] (the selected playlist
     *   document's parent directory), walking `..` via [DocumentIo.parentOf];
     * - `content://` entries resolved directly (D-M3U export -> import);
     * - `http(s)://` and other remote schemes, Windows drive/UNC absolute
     *   paths and POSIX absolute paths counted as skipped;
     * - missing/unsupported documents counted as skipped;
     * - supported local documents not in the library are scanned into
     *   [M3uImportPrepared.newTracks];
     * - track IDs deduplicated preserving first-seen order.
     */
    fun prepareImport(
        content: String,
        fileStem: String,
        baseDirUri: String?,
        knownTracks: List<Track>,
    ): M3uImportPrepared {
        val parsed = M3u.parse(content)
        val playlistName = M3u.playlistName(parsed.name, fileStem)
        val trackIds = ArrayList<String>()
        val newTracks = ArrayList<Track>()
        var skipped = parsed.skipped
        val reasons = parsed.skippedReasons.toMutableMap()
        fun recordSkip(reason: M3uSkipReason) {
            skipped += 1
            reasons[reason] = (reasons[reason] ?: 0) + 1
        }

        for (entry in parsed.entries) {
            val resolved = resolveEntry(entry.path, baseDirUri)
            if (resolved == null) {
                val path = entry.path.trim()
                val reason = when (M3u.classifyPath(path)) {
                    M3uPathKind.WINDOWS_ABSOLUTE ->
                        if (path.startsWith("\\\\")) M3uSkipReason.UNC_PATH else M3uSkipReason.WINDOWS_PATH
                    M3uPathKind.POSIX_ABSOLUTE -> M3uSkipReason.POSIX_PATH
                    M3uPathKind.REMOTE -> M3uSkipReason.REMOTE_LINK
                    M3uPathKind.CONTENT_URI, M3uPathKind.RELATIVE -> M3uSkipReason.NOT_FOUND
                }
                recordSkip(reason)
                continue
            }
            // A plain document URI in the M3U may point at a document already
            // imported through a tree; canonicalize to the same identity before
            // ID/path matching and scanning.
            val canonical = docIo.canonicalUri(resolved)
            val id = trackIdForPath(canonical)
            val known = knownTracks.firstOrNull { it.id == id || it.path == canonical }
            if (known != null) {
                if (known.id !in trackIds) trackIds.add(known.id)
                continue
            }
            if (newTracks.any { it.id == id } || id in trackIds) {
                if (id !in trackIds) trackIds.add(id)
                continue
            }
            val displayName = try {
                docIo.displayName(canonical)
            } catch (_: Exception) {
                canonical.substringBefore('?').substringAfterLast('/')
            }
            val ext = extensionOf(displayName).ifEmpty {
                extensionOf(canonical.substringBefore('?'))
            }
            if (isEncryptedAudioExtension(ext)) {
                // Encrypted containers are never opened/read, only classified.
                recordSkip(M3uSkipReason.ENCRYPTED_FORMAT)
                continue
            }
            if (!isSupportedExtension(ext)) {
                recordSkip(M3uSkipReason.UNSUPPORTED_FORMAT)
                continue
            }
            val track = try {
                engine.scanFile(canonical)
            } catch (_: Exception) {
                recordSkip(M3uSkipReason.READ_FAILED)
                continue
            }
            val trackId = track.id
            if (trackId !in trackIds) trackIds.add(trackId)
            newTracks.add(track)
        }
        return M3uImportPrepared(
            playlistName = playlistName,
            trackIds = trackIds,
            newTracks = newTracks,
            skipped = skipped,
            skippedReasons = reasons.toMap(),
        )
    }

    private fun resolveEntry(rawPath: String, baseDirUri: String?): String? {
        val path = rawPath.trim()
        return when (M3u.classifyPath(path)) {
            M3uPathKind.CONTENT_URI -> {
                val canonical = docIo.canonicalUri(path)
                if (safeExists(canonical) && !safeIsDirectory(canonical)) canonical else null
            }
            M3uPathKind.REMOTE,
            M3uPathKind.WINDOWS_ABSOLUTE,
            M3uPathKind.POSIX_ABSOLUTE,
            -> null
            M3uPathKind.RELATIVE -> resolveRelative(path, baseDirUri)
        }
    }

    private fun resolveRelative(rawPath: String, baseDirUri: String?): String? {
        val base = baseDirUri ?: return null
        val segments = M3u.relativeSegments(rawPath)
        if (segments.isEmpty()) return null
        var current = base
        for ((index, segment) in segments.withIndex()) {
            if (segment == "..") {
                current = try {
                    docIo.parentOf(current)
                } catch (_: Exception) {
                    null
                } ?: return null
                continue
            }
            val child = try {
                docIo.findChild(current, segment)
            } catch (_: Exception) {
                null
            } ?: return null
            if (index == segments.lastIndex) {
                return if (child.isDirectory) null else child.uri
            }
            if (!child.isDirectory) return null
            current = child.uri
        }
        return null
    }

    private fun safeExists(uri: String): Boolean = try {
        docIo.exists(uri)
    } catch (_: Exception) {
        false
    }

    private fun safeIsDirectory(uri: String): Boolean = try {
        docIo.isDirectory(uri)
    } catch (_: Exception) {
        false
    }

    /**
     * Commit a prepared import: merge new tracks into the library, allocate a
     * unique playlist name (` (2)`, ` (3)` ... via
     * [PlaylistLogic.uniquePlaylistName]) and persist both files under the
     * store lock.
     */
    fun applyImport(
        store: Store,
        prepared: M3uImportPrepared,
        createdAtMs: Long = System.currentTimeMillis(),
    ): M3uImportOutcome = store.jsonStore.locked {
        val library = store.loadLibrary()
        val mergedLibrary = library.copy(
            tracks = LibraryEngine.mergeTracks(library.tracks, prepared.newTracks),
        )
        val playlists = store.loadPlaylists().toMutableList()
        val uniqueName = PlaylistLogic.uniquePlaylistName(playlists, prepared.playlistName)
        val created = PlaylistLogic.createPlaylistAt(playlists, uniqueName, createdAtMs)
        val withTracks = created.copy(trackIds = prepared.trackIds.distinct())
        playlists[playlists.indexOfFirst { it.id == created.id }] = withTracks
        store.saveLibrary(mergedLibrary)
        store.savePlaylists(playlists)
        M3uImportOutcome(
            playlist = withTracks,
            library = mergedLibrary,
            playlists = playlists.toList(),
            skipped = prepared.skipped,
            newTrackCount = prepared.newTracks.size,
            skippedReasons = prepared.skippedReasons,
        )
    }

    // -----------------------------------------------------------------------
    // Export
    // -----------------------------------------------------------------------

    /** Format [playlist] as UTF-8 M3U8 content (desktop fields + D-M3U URI comment). */
    fun formatPlaylist(playlist: Playlist, library: LibraryData): String {
        val byId = library.tracks.associateBy { it.id }
        val tracks = playlist.trackIds.mapNotNull { byId[it] }
        return M3u.format(playlist.name, tracks)
    }

    /** Default export file name: `<歌单名>.m3u8` with unsafe characters replaced. */
    fun defaultExportFileName(playlistName: String): String {
        val base = playlistName.trim().map { ch ->
            if (ch in "/\\:*?\"<>|" || ch.code < 0x20) '_' else ch
        }.joinToString("").trim().trim('.').ifEmpty { "歌单" }
        return "$base.m3u8"
    }

    /**
     * Write exported content to a user-picked document URI
     * (`ACTION_CREATE_DOCUMENT` result) in UTF-8. On failure the partial
     * document is deleted best-effort and a readable error is thrown.
     */
    fun exportToDocument(uri: String, content: String) {
        try {
            docIo.writeBytes(uri, content.toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            try {
                docIo.delete(uri)
            } catch (_: Exception) {
            }
            throw CoreError.Io(IOException("导出歌单失败：${e.message ?: "无法写入文件"}", e))
        }
    }

    /**
     * Create a new export document inside [parentUri] and write [content].
     * Returns the created document URI.
     */
    fun exportNewDocument(parentUri: String, fileName: String, content: String): String {
        val uri = try {
            docIo.createDocument(parentUri, fileName, "audio/x-mpegurl")
        } catch (e: Exception) {
            throw CoreError.Io(IOException("导出歌单失败：${e.message ?: "无法创建文件"}", e))
        } ?: throw CoreError.Io(IOException("导出歌单失败：无法创建文件"))
        exportToDocument(uri, content)
        return uri
    }
}
