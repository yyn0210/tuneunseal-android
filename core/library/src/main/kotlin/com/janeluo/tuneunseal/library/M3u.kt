package com.janeluo.tuneunseal.library

import com.janeluo.tuneunseal.model.Track

/** One meaningful entry parsed from an M3U file. */
data class M3uEntry(
    val title: String? = null,
    val durationSecs: Long? = null,
    val path: String,
)

/** Reason categories for M3U entries skipped during import (UI maps to labels). */
enum class M3uSkipReason {
    REMOTE_LINK,
    WINDOWS_PATH,
    UNC_PATH,
    POSIX_PATH,
    NOT_FOUND,
    UNSUPPORTED_FORMAT,
    ENCRYPTED_FORMAT,
    READ_FAILED,
}

/** Raw parse result before resolving entries against document storage. */
data class ParsedM3u(
    val name: String? = null,
    val entries: List<M3uEntry> = emptyList(),
    /** Entries skipped during parsing (remote URLs other than `content://`). */
    val skipped: Int = 0,
    val skippedReasons: Map<M3uSkipReason, Int> = emptyMap(),
)

/** Fully prepared M3U import, ready to merge into library/playlists. */
data class M3uImportPrepared(
    /** Base playlist name before deduplication against existing playlists. */
    val playlistName: String,
    /** Ordered track ids (existing or newly scanned), deduplicated. */
    val trackIds: List<String>,
    /** Tracks scanned from supported documents that were not in the library. */
    val newTracks: List<Track>,
    val skipped: Int,
    val skippedReasons: Map<M3uSkipReason, Int> = emptyMap(),
)

/** Classification of one M3U path line on Android. */
enum class M3uPathKind {
    CONTENT_URI,
    REMOTE,
    WINDOWS_ABSOLUTE,
    POSIX_ABSOLUTE,
    RELATIVE,
}

/** Explanatory comment written into exported Android M3U/M3U8 files. */
const val ANDROID_M3U_URI_COMMENT: String =
    "# 本文件由 TuneUnseal Android 导出：路径行为 content:// 文档 URI，可重新导入；桌面端无法直接打开"

/**
 * Pure M3U/M3U8 parsing and formatting (no I/O).
 *
 * A port of desktop v0.6.1 `m3u.rs::parse_m3u` / `format_m3u` adapted for
 * Android's SAF decision D-M3U: `content://` path lines are importable entries
 * (so export -> import restores a playlist), while all other `scheme://`
 * entries are counted as skipped. Windows drive/UNC absolute entries remain
 * in the parse result (desktop parity) and are counted as skipped when
 * resolved against SAF.
 */
object M3u {

    private const val DEFAULT_PLAYLIST_NAME = "导入的歌单"

    private fun isContentUri(path: String): Boolean =
        path.regionMatches(0, "content://", 0, "content://".length, ignoreCase = true)

    /** True when a path line is a remote/unsupported URI (not `content://`). */
    fun isRemoteUri(path: String): Boolean {
        val trimmed = path.trim()
        if (isContentUri(trimmed)) return false
        return trimmed.contains("://")
    }

    /** True for `content://` document URIs. */
    fun isContentUriPath(path: String): Boolean = isContentUri(path.trim())

    /** True for Windows drive (`C:\`, `C:/`) and UNC/backslash-rooted paths. */
    fun isWindowsAbsolutePath(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.startsWith("\\\\")) return true // UNC \\server\share or \\?\...
        if (trimmed.length >= 3 && trimmed[0].isLetter() && trimmed[1] == ':' &&
            (trimmed[2] == '\\' || trimmed[2] == '/')
        ) {
            return true
        }
        return false
    }

    /** Classify a raw M3U path line for Android resolution. */
    fun classifyPath(path: String): M3uPathKind {
        val trimmed = path.trim()
        return when {
            isContentUri(trimmed) -> M3uPathKind.CONTENT_URI
            trimmed.contains("://") -> M3uPathKind.REMOTE
            isWindowsAbsolutePath(trimmed) -> M3uPathKind.WINDOWS_ABSOLUTE
            trimmed.startsWith("/") || trimmed.startsWith("\\") -> M3uPathKind.POSIX_ABSOLUTE
            else -> M3uPathKind.RELATIVE
        }
    }

    /**
     * Split a relative entry into path segments, accepting `/` and `\` as
     * separators. `"."` segments are dropped; `".."` segments are preserved
     * for the resolver to walk up.
     */
    fun relativeSegments(path: String): List<String> =
        path.trim().replace('\\', '/').split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." }

    private fun stripPrefixIgnoreAsciiCase(text: String, prefix: String): String? {
        if (text.length < prefix.length) return null
        val head = text.substring(0, prefix.length)
        if (!head.equals(prefix, ignoreCase = true)) return null
        return text.substring(prefix.length)
    }

    private fun parseExtinf(rest: String): Pair<Long?, String?> {
        val comma = rest.indexOf(',')
        val durationPart: String
        val titlePart: String?
        if (comma >= 0) {
            durationPart = rest.substring(0, comma).trim()
            titlePart = rest.substring(comma + 1).trim()
        } else {
            durationPart = rest.trim()
            titlePart = null
        }
        val duration = durationPart.toLongOrNull()?.takeIf { it >= 0L }
        val title = titlePart?.takeIf { it.isNotEmpty() }
        return duration to title
    }

    /** Parse M3U/M3U8 content into playlist name, entries and skipped count. */
    fun parse(content: String): ParsedM3u {
        var name: String? = null
        val entries = ArrayList<M3uEntry>()
        var skipped = 0
        var remoteSkipped = 0
        var pendingTitle: String? = null
        var pendingDuration: Long? = null

        for (rawLine in content.trimStart('\uFEFF').lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                val rest = line.substring(1)
                val playlistRest = stripPrefixIgnoreAsciiCase(rest, "PLAYLIST:")
                if (playlistRest != null) {
                    if (name == null) {
                        val candidate = playlistRest.trim()
                        if (candidate.isNotEmpty()) name = candidate
                    }
                } else {
                    val extinfRest = stripPrefixIgnoreAsciiCase(rest, "EXTINF:")
                    if (extinfRest != null) {
                        val (duration, title) = parseExtinf(extinfRest)
                        pendingDuration = duration
                        pendingTitle = title
                    }
                }
                continue
            }
            val path = line.trim().trim('"').trim()
            if (path.isEmpty()) {
                pendingTitle = null
                pendingDuration = null
                continue
            }
            if (isRemoteUri(path)) {
                skipped += 1
                remoteSkipped += 1
            } else {
                entries.add(
                    M3uEntry(
                        title = pendingTitle,
                        durationSecs = pendingDuration,
                        path = path,
                    ),
                )
            }
            pendingTitle = null
            pendingDuration = null
        }
        return ParsedM3u(
            name = name,
            entries = entries,
            skipped = skipped,
            skippedReasons = if (remoteSkipped > 0) {
                mapOf(M3uSkipReason.REMOTE_LINK to remoteSkipped)
            } else {
                emptyMap()
            },
        )
    }

    /**
     * Playlist name priority (desktop `prepare_m3u_import`):
     * `#PLAYLIST` (trimmed) > playlist file stem (trimmed) > `导入的歌单`.
     */
    fun playlistName(parsedName: String?, fileStem: String): String {
        val explicit = parsedName?.trim()
        if (!explicit.isNullOrEmpty()) return explicit
        val stem = fileStem.trim()
        if (stem.isNotEmpty()) return stem
        return DEFAULT_PLAYLIST_NAME
    }

    private fun sanitizeLine(text: String): String = text.replace('\r', ' ').replace('\n', ' ')

    /** Desktop `printable_path`: strip Windows verbatim prefixes. */
    fun printablePath(path: String): String {
        if (path.startsWith("\\\\?\\UNC\\")) return "\\\\" + path.removePrefix("\\\\?\\UNC\\")
        if (path.startsWith("\\\\?\\")) return path.removePrefix("\\\\?\\")
        return path
    }

    /**
     * Format a playlist as UTF-8 M3U text. Path lines are written as-is
     * (Android tracks hold `content://` URIs; D-M3U) with the explanatory
     * comment line after `#PLAYLIST`.
     */
    fun format(playlistName: String, tracks: List<Track>): String {
        val out = StringBuilder()
        out.append("#EXTM3U\n")
        out.append("#PLAYLIST:").append(sanitizeLine(playlistName.trim())).append('\n')
        out.append(ANDROID_M3U_URI_COMMENT).append('\n')
        for (track in tracks) {
            val secs = track.durationMs / 1000L
            val artist = sanitizeLine(track.artist.trim())
            val title = sanitizeLine(track.title.trim())
            val display = if (artist.isEmpty()) title else "$artist - $title"
            out.append("#EXTINF:").append(secs).append(',').append(display).append('\n')
            out.append(printablePath(track.path)).append('\n')
        }
        return out.toString()
    }
}
