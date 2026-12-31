package com.janeluo.tuneunseal.library

import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.LibraryData
import com.janeluo.tuneunseal.model.Track
import com.janeluo.tuneunseal.model.isEncryptedAudioExtension
import com.janeluo.tuneunseal.model.isPlainAudioExtension
import com.janeluo.tuneunseal.model.isSupportedExtension
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** Structured category of a scan/import error (UI maps codes, never message prefixes). */
enum class ScanIssueKind {
    ROOT_MISSING,
    READ_DIR_FAILED,
    ENCRYPTED_FORMAT,
    FILE_MISSING,
    UNSUPPORTED_FORMAT,
    PERMISSION_DENIED,
    OTHER,
}

/** One structured scan/import issue; [message] stays the human-readable data-layer detail. */
data class ScanIssue(val kind: ScanIssueKind, val message: String)

/** Structured skip reason counts for scan/import, complementing [ScanReport.skipped]. */
enum class ScanSkipReason {
    ENCRYPTED_FORMAT,
    UNSUPPORTED_FORMAT,
}

/** Result of scanning one root folder or a set of single files. */
data class ScanReport(
    val tracks: List<Track> = emptyList(),
    val skipped: Int = 0,
    val errors: List<String> = emptyList(),
    /** Structured equivalents of [errors]; UI must classify by [ScanIssue.kind]. */
    val issues: List<ScanIssue> = emptyList(),
    /** Structured skip reason breakdown; sums never exceed [skipped]. */
    val skippedReasons: Map<ScanSkipReason, Int> = emptyMap(),
)

/** Updated library snapshot plus the scan/import report that produced it. */
data class LibraryChange(
    val library: LibraryData,
    val report: ScanReport,
)

/** Result of a verified tag edit writeback. */
data class TagEditResult(
    val edit: TrackTagEdit,
    /** Final document URI (may differ from the input URI on SAF providers). */
    val path: String,
)

/**
 * Local library engine: recursive scanning, metadata extraction, cover cache,
 * rescan rules and verified tag writeback.
 *
 * Mirrors desktop v0.6.1 `library.rs` + `tags.rs` rules while working over
 * [DocumentIo] (SAF document/tree URIs) instead of POSIX paths. All rules are
 * deterministic and exercised by JVM tests with an in-memory [DocumentIo].
 */
class LibraryEngine(
    private val docIo: DocumentIo,
    private val coverCache: CoverCache,
    private val platformMetadata: PlatformMetadataReader? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxBytes: Int = MAX_TAG_FILE_BYTES,
) {

    // -----------------------------------------------------------------------
    // Scanning
    // -----------------------------------------------------------------------

    /**
     * Recursively scan [rootUri]. Hidden directories (name starting with `.`)
     * are skipped. Encrypted containers are skipped by extension only and are
     * never opened or read; unsupported/no-extension files count as skipped.
     * Tracks are sorted by path string.
     */
    fun scanRoot(rootUri: String): ScanReport {
        if (!safeExists(rootUri) || !safeIsDirectory(rootUri)) {
            val message = "文件夹不存在：$rootUri"
            return ScanReport(
                errors = listOf(message),
                issues = listOf(ScanIssue(ScanIssueKind.ROOT_MISSING, message)),
            )
        }
        val tracks = ArrayList<Track>()
        val issues = ArrayList<ScanIssue>()
        var skipped = 0
        var encryptedSkipped = 0
        var unsupportedSkipped = 0
        val stack = ArrayDeque<String>()
        stack.addLast(rootUri)
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val children = try {
                docIo.listChildren(dir)
            } catch (e: Exception) {
                issues.add(
                    ScanIssue(ScanIssueKind.READ_DIR_FAILED, "读取目录失败 $dir：${e.message ?: "未知错误"}"),
                )
                continue
            }
            for (entry in children) {
                if (entry.isDirectory) {
                    if (!entry.name.startsWith(".")) stack.addLast(entry.uri)
                    continue
                }
                val ext = extensionOf(entry.name)
                if (ext.isEmpty()) {
                    skipped += 1
                    unsupportedSkipped += 1
                    continue
                }
                if (isEncryptedAudioExtension(ext)) {
                    // Compliance red line: never read or cache encrypted files.
                    skipped += 1
                    encryptedSkipped += 1
                    issues.add(
                        ScanIssue(
                            ScanIssueKind.ENCRYPTED_FORMAT,
                            "不支持的加密音频格式（已跳过）：${entry.uri}",
                        ),
                    )
                } else if (isPlainAudioExtension(ext)) {
                    val canonical = docIo.canonicalUri(entry.uri)
                    tracks.add(buildTrack(canonical, entry.name, ext, dir))
                } else {
                    skipped += 1
                    unsupportedSkipped += 1
                }
            }
        }
        tracks.sortBy { it.path }
        val skippedReasons = buildMap {
            if (encryptedSkipped > 0) put(ScanSkipReason.ENCRYPTED_FORMAT, encryptedSkipped)
            if (unsupportedSkipped > 0) put(ScanSkipReason.UNSUPPORTED_FORMAT, unsupportedSkipped)
        }
        return ScanReport(
            tracks = tracks,
            skipped = skipped,
            errors = issues.map { it.message },
            issues = issues,
            skippedReasons = skippedReasons,
        )
    }

    /**
     * Scan one local plain audio document. Missing documents fail with
     * `文件不存在：<uri>`, encrypted ones with `不支持加密音频格式：<uri>`
     * (extension check happens before any read), unsupported with
     * `不支持的音频格式：<uri>`.
     */
    fun scanFile(uri: String): Track {
        val target = docIo.canonicalUri(uri)
        if (!safeExists(target) || safeIsDirectory(target)) {
            throw CoreError.NotFound("文件不存在：$uri")
        }
        val name = try {
            docIo.displayName(target)
        } catch (e: Exception) {
            throw CoreError.Io(IOException("读取文件信息失败：${e.message ?: "未知错误"}", e))
        }
        val ext = extensionOf(name)
        if (isEncryptedAudioExtension(ext)) {
            throw CoreError.InvalidInput("不支持加密音频格式：$uri")
        }
        if (!isPlainAudioExtension(ext)) {
            throw CoreError.InvalidInput("不支持的音频格式：$uri")
        }
        return buildTrack(target, name, ext, docIo.parentOf(target))
    }

    /**
     * Add/scan a folder root and merge its tracks into [library] (same-ID
     * entries replaced, new ones appended). Adding the same root twice does not
     * duplicate roots or tracks. A missing/unreadable root is not registered
     * and reports an error (Android difference vs desktop, see
     * `docs/parity-differences.md`).
     */
    fun addRoot(library: LibraryData, rootUri: String): LibraryChange {
        val readable = safeExists(rootUri) && safeIsDirectory(rootUri)
        val report = scanRoot(rootUri)
        val roots = if (readable && rootUri !in library.roots) {
            library.roots + rootUri
        } else {
            library.roots
        }
        val tracks = mergeTracks(library.tracks, report.tracks)
        return LibraryChange(library.copy(roots = roots, tracks = tracks), report)
    }

    /**
     * Import individual documents without registering a root folder.
     * Unsupported/encrypted and missing entries count as skipped; missing
     * supported files also add `文件不存在：<uri>` to errors (desktop
     * `add_files_to_library`). IDs accepted within one batch are deduped.
     */
    fun addFiles(library: LibraryData, uris: List<String>): LibraryChange {
        val tracks = ArrayList<Track>()
        val issues = ArrayList<ScanIssue>()
        var skipped = 0
        var encryptedSkipped = 0
        var unsupportedSkipped = 0
        val acceptedIds = HashSet<String>()
        for (uri in uris) {
            val target = docIo.canonicalUri(uri)
            val name = try {
                docIo.displayName(target)
            } catch (_: Exception) {
                uri.substringAfterLast('/')
            }
            val ext = extensionOf(name)
            if (!isSupportedExtension(ext)) {
                skipped += 1
                if (isEncryptedAudioExtension(ext)) {
                    encryptedSkipped += 1
                } else {
                    unsupportedSkipped += 1
                }
                continue
            }
            if (!safeExists(target) || safeIsDirectory(target)) {
                skipped += 1
                issues.add(ScanIssue(ScanIssueKind.FILE_MISSING, "文件不存在：$uri"))
                continue
            }
            try {
                val track = scanFile(target)
                if (acceptedIds.add(track.id)) {
                    tracks.add(track)
                }
            } catch (e: CoreError) {
                skipped += 1
                issues.add(ScanIssue(ScanIssueKind.OTHER, e.message ?: "扫描失败"))
            } catch (e: Exception) {
                skipped += 1
                issues.add(ScanIssue(ScanIssueKind.OTHER, "扫描失败：${e.message ?: "未知错误"}"))
            }
        }
        val merged = mergeTracks(library.tracks, tracks)
        val skippedReasons = buildMap {
            if (encryptedSkipped > 0) put(ScanSkipReason.ENCRYPTED_FORMAT, encryptedSkipped)
            if (unsupportedSkipped > 0) put(ScanSkipReason.UNSUPPORTED_FORMAT, unsupportedSkipped)
        }
        return LibraryChange(
            library.copy(tracks = merged),
            ScanReport(
                tracks = tracks,
                skipped = skipped,
                errors = issues.map { it.message },
                issues = issues,
                skippedReasons = skippedReasons,
            ),
        )
    }

    /**
     * Rebuild tracks from all stored roots, dropping tracks under roots that
     * are gone and preserving single-file imports outside every root while
     * their document still exists and has a supported extension (desktop
     * `rescan_roots`). A revoked/unreadable root reports an error and its
     * tracks are dropped; the root entry itself stays until [removeRoot].
     */
    fun rescanRoots(library: LibraryData): LibraryChange {
        val roots = library.roots
        val previous = library.tracks
        val errors = ArrayList<String>()
        val issues = ArrayList<ScanIssue>()
        val skippedReasons = LinkedHashMap<ScanSkipReason, Int>()
        var skipped = 0
        val byId = LinkedHashMap<String, Track>()
        for (root in roots) {
            val report = scanRoot(root)
            for (track in report.tracks) {
                if (!byId.containsKey(track.id)) byId[track.id] = track
            }
            skipped += report.skipped
            errors.addAll(report.errors)
            issues.addAll(report.issues)
            for ((reason, count) in report.skippedReasons) {
                skippedReasons[reason] = (skippedReasons[reason] ?: 0) + count
            }
        }
        for (existing in previous) {
            if (byId.containsKey(existing.id)) continue
            val canonicalExisting = docIo.canonicalUri(existing.path)
            if (roots.any { isUnderRoot(canonicalExisting, it) }) continue
            val ext = extensionOf(canonicalExisting).ifEmpty { existing.format.lowercase() }
            if (isSupportedExtension(ext) &&
                safeExists(canonicalExisting) &&
                !safeIsDirectory(canonicalExisting)
            ) {
                byId[existing.id] = existing
            }
        }
        val finalTracks = byId.values.sortedBy { it.path }
        return LibraryChange(
            library.copy(tracks = finalTracks),
            ScanReport(
                tracks = finalTracks,
                skipped = skipped,
                errors = errors,
                issues = issues,
                skippedReasons = skippedReasons.toMap(),
            ),
        )
    }

    /**
     * Remove a stored root and drop tracks located under it. Callers should
     * also release the persisted SAF permission
     * (`SafPermissions.releasePersistable`).
     */
    fun removeRoot(library: LibraryData, rootUri: String): LibraryData = library.copy(
        roots = library.roots.filterNot { it == rootUri },
        tracks = library.tracks.filterNot { isUnderRoot(it.path, rootUri) },
    )

    /** Remove cached covers whose track IDs are not present in [library]. */
    fun cleanupCovers(library: LibraryData): Int =
        coverCache.cleanup(library.tracks.map { it.id }.toSet())

    // -----------------------------------------------------------------------
    // Track construction
    // -----------------------------------------------------------------------

    private fun buildTrack(uri: String, displayName: String, ext: String, parentDir: String?): Track {
        val id = trackIdForPath(uri)
        val normalizedExt = ext.lowercase()

        var parsed: ParsedTags? = null
        try {
            // Encrypted files are filtered before this point; only plain
            // supported containers are read.
            val bytes = docIo.readBytes(uri, maxBytes)
            parsed = TagReader.read(bytes, normalizedExt)
        } catch (_: Exception) {
            parsed = null
        }

        var platform: PlatformMetadata? = null
        if (platformMetadata != null && needsPlatformFallback(parsed)) {
            platform = try {
                platformMetadata.read(uri)
            } catch (_: Exception) {
                null
            }
        }

        val rawTitle = parsed?.title?.takeIf { it.isNotEmpty() } ?: platform?.title
        val title = repairTagText(rawTitle ?: "").trim().takeIf { it.isNotEmpty() }
            ?: stemOf(displayName).ifEmpty { "未知曲目" }
        val artist = repairTagText(
            parsed?.artist?.takeIf { it.isNotEmpty() } ?: platform?.artist ?: "",
        ).trim()
        val album = repairTagText(
            parsed?.album?.takeIf { it.isNotEmpty() } ?: platform?.album ?: "",
        ).trim()
        val durationMs = parsed?.durationMs?.takeIf { it > 0L }
            ?: platform?.durationMs?.takeIf { it > 0L }
            ?: 0L
        val coverBytes = parsed?.coverBytes?.takeIf { it.isNotEmpty() }
            ?: platform?.coverBytes?.takeIf { it.isNotEmpty() }
        val coverMime = if (parsed?.coverBytes?.isNotEmpty() == true) {
            parsed.coverMime
        } else {
            platform?.coverMime
        }
        val coverPath = if (coverBytes != null) coverCache.save(id, coverBytes, coverMime) else null

        val inlineLyrics = (
            parsed?.lyrics?.let { repairTagText(it) }?.takeIf { it.trim().isNotEmpty() }
                ?: platform?.lyrics?.let { repairTagText(it) }?.takeIf { it.trim().isNotEmpty() }
            )
        val lyrics = readSidecarLyrics(parentDir, displayName) ?: inlineLyrics

        return Track(
            id = id,
            path = uri,
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            format = normalizedExt,
            coverPath = coverPath,
            lyrics = lyrics,
            addedAtMs = clock(),
        )
    }

    private fun needsPlatformFallback(parsed: ParsedTags?): Boolean {
        if (parsed == null) return true
        if (parsed.durationMs <= 0L) return true
        return parsed.title.isNullOrBlank() && parsed.artist.isNullOrBlank() && parsed.album.isNullOrBlank()
    }

    /** Same-directory `.lrc` sidecar (UTF-8, nonblank) takes priority over embedded lyrics. */
    private fun readSidecarLyrics(parentDir: String?, displayName: String): String? {
        if (parentDir == null) return null
        val lrcName = stemOf(displayName) + ".lrc"
        val entry = try {
            docIo.findChild(parentDir, lrcName)
        } catch (_: Exception) {
            null
        } ?: return null
        if (entry.isDirectory) return null
        return try {
            val bytes = docIo.readBytes(entry.uri, maxBytes)
            val text = bytes.decodeUtf8OrNull(0, bytes.size) ?: return null
            if (text.trim().isEmpty()) null else text
        } catch (_: Exception) {
            null
        }
    }

    // -----------------------------------------------------------------------
    // Tag edit writeback (SAF same-directory temp document + rollback)
    // -----------------------------------------------------------------------

    /**
     * Validate and write tag edits back to a plain audio document.
     *
     * Steps (desktop `tags.rs` adapted to SAF):
    1. validate existence, title (trimmed non-empty), extension (encrypted and
        read-only formats are rejected before any read/write);
    2. copy bytes into a same-directory temporary document (`.stem.tagtmp-*`)
        via [DocumentIo.createDocument] + [DocumentIo.writeBytes];
    3. re-read the temporary document and verify title/artist/album/lyrics;
    4. if a same-name `.lrc` sidecar exists, write its temporary document and
        verify it;
    5. rename the original to a backup temp name, rename the new document to
        the original name, swap the sidecar, then delete the backup.
       Any failure restores the backup (original bytes unchanged) and deletes
       all temporary documents.
     */
    fun editTags(uri: String, edit: TrackTagEdit): TagEditResult {
        // Canonicalize plain document URIs under a registered tree so parent
        // lookup, .lrc sidecar sync and the resulting track path stay consistent
        // with tree-scanned tracks.
        val target = docIo.canonicalUri(uri)
        if (!safeExists(target) || safeIsDirectory(target)) {
            throw CoreError.NotFound("音频文件不存在：$uri")
        }
        val normalized = normalizeTagEdit(edit)
        val name = try {
            docIo.displayName(target)
        } catch (e: Exception) {
            throw coreIo("读取音频标签失败：${e.message ?: "未知错误"}", e)
        }
        val ext = extensionOf(name)
        if (isEncryptedAudioExtension(ext)) {
            // Compliance red line: reject without touching the container.
            throw CoreError.InvalidInput("不支持加密音频格式：$uri")
        }
        if (!TagWriter.isWritableExtension(ext)) {
            throw CoreError.InvalidInput("该音频格式不支持写入标签")
        }
        val parent = docIo.parentOf(target)
            ?: throw CoreError.InvalidInput("该音频文件不在已授权的文件夹中，无法写入标签")

        val originalBytes = try {
            docIo.readBytes(target, maxBytes)
        } catch (e: Exception) {
            throw coreIo("读取音频标签失败：${e.message ?: "未知错误"}", e)
        }

        val newBytes = try {
            TagWriter.apply(originalBytes, ext, normalized)
        } catch (e: TagWriteException) {
            throw tagWriteError(e.message ?: "写入音频标签失败：未知错误", e)
        } catch (e: Exception) {
            throw coreIo("读取音频标签失败：${e.message ?: "未知错误"}", e)
        }

        val stem = stemOf(name).ifEmpty { "audio" }
        val audioTempName = ".$stem.tagtmp-${clock()}-${TEMP_SEQ.incrementAndGet()}.$ext"
        val audioTemp = try {
            docIo.createDocument(parent, audioTempName, mimeTypeForExtension(ext))
        } catch (e: Exception) {
            throw coreIo("写入音频标签失败：${e.message ?: "未知错误"}", e)
        } ?: throw coreIo("写入音频标签失败：无法创建临时文件")

        try {
            docIo.writeBytes(audioTemp, newBytes)
        } catch (e: Exception) {
            deleteQuietly(audioTemp)
            throw coreIo("写入音频标签失败：${e.message ?: "未知错误"}", e)
        }

        // Re-read the written temporary document to confirm the bytes landed.
        val readBack = try {
            docIo.readBytes(audioTemp, maxBytes)
        } catch (e: Exception) {
            deleteQuietly(audioTemp)
            throw coreIo("校验音频标签失败：无法读取临时文件", e)
        }
        try {
            TagWriter.verify(readBack, ext, normalized)
        } catch (e: TagWriteException) {
            deleteQuietly(audioTemp)
            throw coreIo(e.message ?: "校验音频标签失败：未知错误", e)
        }

        // Existing same-name .lrc sidecar is synced atomically with the edit.
        val sidecarName = "$stem.lrc"
        val existingSidecar = try {
            docIo.findChild(parent, sidecarName)
        } catch (_: Exception) {
            null
        }?.takeIf { !it.isDirectory }

        var lrcTempUri: String? = null
        if (existingSidecar != null) {
            val lrcTempName = ".$stem.lrctmp-${clock()}-${TEMP_SEQ.incrementAndGet()}.lrc"
            val lrcTemp = try {
                docIo.createDocument(parent, lrcTempName, "text/plain")
            } catch (e: Exception) {
                deleteQuietly(audioTemp)
                throw coreIo("写入音频标签失败：${e.message ?: "未知错误"}", e)
            } ?: run {
                deleteQuietly(audioTemp)
                throw coreIo("写入音频标签失败：无法创建歌词临时文件")
            }
            lrcTempUri = lrcTemp
            val lrcBytes = normalized.lyrics.toByteArray(Charsets.UTF_8)
            try {
                docIo.writeBytes(lrcTemp, lrcBytes)
                val lrcReadBack = docIo.readBytes(lrcTemp, maxBytes)
                if (!lrcReadBack.contentEquals(lrcBytes)) {
                    deleteQuietly(lrcTemp)
                    deleteQuietly(audioTemp)
                    throw coreIo("校验音频标签失败：歌词文件未正确写入")
                }
            } catch (e: CoreError) {
                deleteQuietly(lrcTemp)
                deleteQuietly(audioTemp)
                throw e
            } catch (e: Exception) {
                deleteQuietly(lrcTemp)
                deleteQuietly(audioTemp)
                throw coreIo("写入音频标签失败：${e.message ?: "未知错误"}", e)
            }
        }

        val backupName = ".$stem.tagbak-${clock()}-${TEMP_SEQ.incrementAndGet()}.$ext"
        val backupUri = try {
            docIo.rename(target, backupName)
        } catch (e: Exception) {
            null
        } ?: run {
            deleteQuietly(audioTemp)
            if (lrcTempUri != null) deleteQuietly(lrcTempUri)
            throw coreIo("写入音频标签失败：无法备份原文件")
        }

        val finalUri = try {
            docIo.rename(audioTemp, name)
        } catch (_: Exception) {
            null
        }
        if (finalUri == null) {
            // Roll back: restore the original document name/URI.
            try {
                docIo.rename(backupUri, name)
            } catch (_: Exception) {
            }
            deleteQuietly(audioTemp)
            if (lrcTempUri != null) deleteQuietly(lrcTempUri)
            throw coreIo("写入音频标签失败：无法替换原文件")
        }

        if (lrcTempUri != null && existingSidecar != null) {
            // SAF providers differ on whether rename replaces an existing
            // document, so move the old sidecar to a backup first, then swap
            // the new sidecar in; any failure restores both files.
            val lrcBackupName = ".$stem.lrcbak-${clock()}-${TEMP_SEQ.incrementAndGet()}.lrc"
            val lrcBackup = try {
                docIo.rename(existingSidecar.uri, lrcBackupName)
            } catch (_: Exception) {
                null
            }
            var finalLrc: String? = null
            if (lrcBackup != null) {
                finalLrc = try {
                    docIo.rename(lrcTempUri, sidecarName)
                } catch (_: Exception) {
                    null
                }
            }
            if (finalLrc == null) {
                if (lrcBackup != null) {
                    try {
                        docIo.rename(lrcBackup, sidecarName)
                    } catch (_: Exception) {
                    }
                }
                try {
                    docIo.delete(finalUri)
                    docIo.rename(backupUri, name)
                } catch (_: Exception) {
                }
                deleteQuietly(lrcTempUri)
                throw coreIo("写入音频标签失败：无法更新歌词文件")
            }
            deleteQuietly(lrcBackup)
        }

        // Best-effort backup cleanup (desktop `let _ = fs::remove_file`).
        deleteQuietly(backupUri)
        return TagEditResult(normalized, finalUri)
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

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

    private fun deleteQuietly(uri: String?) {
        if (uri == null) return
        try {
            docIo.delete(uri)
        } catch (_: Exception) {
        }
    }

    private fun coreIo(message: String, cause: Throwable? = null): CoreError =
        CoreError.Io(IOException(message, cause))

    private fun tagWriteError(message: String, cause: Throwable): CoreError = when {
        message.startsWith("读取音频标签失败") || message.startsWith("校验音频标签失败") ||
            message.startsWith("写入音频标签失败") -> coreIo(message, cause)
        message.startsWith("该音频格式") -> CoreError.InvalidInput(message)
        else -> coreIo(message, cause)
    }

    companion object {
        private val TEMP_SEQ = AtomicLong(0L)

        /** True when [path] is [rootUri] itself or a document under it. */
        fun isUnderRoot(path: String, rootUri: String): Boolean =
            SafUriIdentity.isUnderRoot(path, rootUri)

        /** Replace existing same-ID tracks and append new ones (desktop `merge_tracks`). */
        fun mergeTracks(existing: List<Track>, incoming: List<Track>): List<Track> {
            val result = existing.toMutableList()
            val indexById = HashMap<String, Int>(existing.size + incoming.size)
            existing.forEachIndexed { index, track ->
                if (!indexById.containsKey(track.id)) indexById[track.id] = index
            }
            for (track in incoming) {
                val pos = indexById[track.id]
                if (pos != null) {
                    result[pos] = track
                } else {
                    indexById[track.id] = result.size
                    result.add(track)
                }
            }
            return result
        }
    }
}
