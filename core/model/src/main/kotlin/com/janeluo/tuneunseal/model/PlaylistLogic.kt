package com.janeluo.tuneunseal.model

import java.util.Locale

/** Maximum playlist name length in Unicode scalar values (code points). */
const val MAX_PLAYLIST_NAME_CHARS: Int = 60

/** Maximum number of entries kept in the play history. */
const val MAX_HISTORY_ITEMS: Int = 100

/** Default base name used when an imported playlist has no usable name. */
const val DEFAULT_IMPORTED_PLAYLIST_NAME: String = "导入的歌单"

/** Validation failure code for a playlist name (UI maps to localized resources). */
enum class PlaylistNameError {
    EMPTY,
    TOO_LONG,
    DUPLICATE,
}

/** Data-layer Chinese message for a validation code (kept for CoreError parity). */
fun playlistNameErrorMessage(error: PlaylistNameError): String = when (error) {
    PlaylistNameError.EMPTY -> "歌单名称不能为空"
    PlaylistNameError.TOO_LONG -> "歌单名称不能超过 $MAX_PLAYLIST_NAME_CHARS 个字符"
    PlaylistNameError.DUPLICATE -> "已存在同名歌单"
}

/**
 * Pure playlist, favorites, history and library search operations.
 *
 * A Kotlin port of desktop v0.6.1 `crates/tuneunseal-core/src/playlist.rs`
 * (PF-01) with the same validation rules, error messages, ID scheme and
 * ordering semantics. No I/O happens here; persistence lives in
 * `core/store`'s `Store` / `JsonStore`.
 */
object PlaylistLogic {

    /** Next playlist ID: `pl-<max numeric suffix + 1>` (starts at `pl-1`). */
    fun nextPlaylistId(playlists: List<Playlist>): String {
        val max = playlists
            .mapNotNull { playlist ->
                if (!playlist.id.startsWith("pl-")) return@mapNotNull null
                playlist.id.removePrefix("pl-")
                    .toLongOrNull()
                    ?.takeIf { it >= 0L && it != Long.MAX_VALUE }
            }
            .maxOrNull() ?: 0L
        return "pl-${max + 1}"
    }

    /** Create a playlist using the current wall clock for `created_at_ms`. */
    fun createPlaylist(playlists: MutableList<Playlist>, name: String): Playlist =
        createPlaylistAt(playlists, name, System.currentTimeMillis())

    /**
     * Create a playlist with a validated name.
     *
     * Rules (desktop parity): trim the name; reject blank, reject more than
     * 60 characters (code points), reject case-insensitive duplicates against
     * existing trimmed names. Appends the new playlist to [playlists].
     */
    fun createPlaylistAt(
        playlists: MutableList<Playlist>,
        name: String,
        createdAtMs: Long,
    ): Playlist {
        val error = validatePlaylistName(playlists, name)
        if (error != null) {
            throw CoreError.InvalidInput(playlistNameErrorMessage(error))
        }
        val trimmed = name.trim()
        val playlist = Playlist(
            id = nextPlaylistId(playlists),
            name = trimmed,
            trackIds = emptyList(),
            createdAtMs = createdAtMs,
        )
        playlists.add(playlist)
        return playlist
    }

    /**
     * Validate a playlist name using the same rules as create/rename and
     * return a structured error code, or null when valid. [excludeId] is the
     * playlist being renamed (excluded from duplicate checks). Both the data
     * layer and the UI dialog call this single source of truth.
     */
    fun validatePlaylistName(
        playlists: List<Playlist>,
        name: String,
        excludeId: String? = null,
    ): PlaylistNameError? =
        validatePlaylistNameAgainstNames(
            existingNames = playlists.filter { it.id != excludeId }.map { it.name },
            name = name,
        )

    /**
     * Same validation rules against plain existing names (used by the UI
     * dialog so it shares one rule source with create/rename).
     */
    fun validatePlaylistNameAgainstNames(
        existingNames: List<String>,
        name: String,
    ): PlaylistNameError? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return PlaylistNameError.EMPTY
        if (charCount(trimmed) > MAX_PLAYLIST_NAME_CHARS) return PlaylistNameError.TOO_LONG
        val lower = trimmed.lowercase(Locale.ROOT)
        if (existingNames.any { it.trim().lowercase(Locale.ROOT) == lower }) {
            return PlaylistNameError.DUPLICATE
        }
        return null
    }

    /** Unicode code-point length of a trimmed playlist name (UI counter). */
    fun playlistNameLength(name: String): Int = charCount(name.trim())

    /** Delete a playlist by ID. Returns true if one was removed. */
    fun deletePlaylist(playlists: MutableList<Playlist>, id: String): Boolean =
        playlists.removeAll { it.id == id }

    /**
     * Rename a playlist in place using the same validation rules as creation.
     *
     * Existence is checked first (matching desktop), then trim/non-empty,
     * length <= 60 code points and case-insensitive duplicate check excluding
     * the playlist being renamed. The ID, track order and creation time are
     * preserved.
     */
    fun renamePlaylist(
        playlists: MutableList<Playlist>,
        playlistId: String,
        newName: String,
    ): Playlist {
        val index = playlists.indexOfFirst { it.id == playlistId }
        if (index < 0) {
            throw CoreError.NotFound("歌单不存在：$playlistId")
        }
        val error = validatePlaylistName(playlists, newName, playlistId)
        if (error != null) {
            throw CoreError.InvalidInput(playlistNameErrorMessage(error))
        }
        val trimmed = newName.trim()
        val renamed = playlists[index].copy(name = trimmed)
        playlists[index] = renamed
        return renamed
    }

    /**
     * Return [base] if unused, otherwise append ` (2)`, ` (3)` ... while
     * keeping the result within [MAX_PLAYLIST_NAME_CHARS] characters.
     *
     * Mirrors desktop `unique_playlist_name`: trim and truncate the base to 60
     * code points, fall back to [DEFAULT_IMPORTED_PLAYLIST_NAME] when blank,
     * and compare case-insensitively against existing trimmed names.
     */
    fun uniquePlaylistName(playlists: List<Playlist>, base: String): String {
        val truncated = takeCodePoints(base.trim(), MAX_PLAYLIST_NAME_CHARS)
        val effective = truncated.ifEmpty { DEFAULT_IMPORTED_PLAYLIST_NAME }
        fun taken(name: String): Boolean {
            val lower = name.lowercase(Locale.ROOT)
            return playlists.any { it.name.trim().lowercase(Locale.ROOT) == lower }
        }
        if (!taken(effective)) return effective
        var serial = 2
        while (true) {
            val suffix = " ($serial)"
            val keep = MAX_PLAYLIST_NAME_CHARS - charCount(suffix)
            val stem = takeCodePoints(effective, keep.coerceAtLeast(0))
            val candidate = stem + suffix
            if (!taken(candidate)) return candidate
            serial += 1
        }
    }

    /**
     * Add a track to a playlist. Returns `false` if it was already present
     * (no duplicate is added). Throws [CoreError.NotFound] for unknown IDs.
     */
    fun addTrackToPlaylist(
        playlists: MutableList<Playlist>,
        playlistId: String,
        trackId: String,
    ): Boolean {
        val index = playlists.indexOfFirst { it.id == playlistId }
        if (index < 0) {
            throw CoreError.NotFound("歌单不存在：$playlistId")
        }
        val playlist = playlists[index]
        if (playlist.trackIds.any { it == trackId }) return false
        playlists[index] = playlist.copy(trackIds = playlist.trackIds + trackId)
        return true
    }

    /**
     * Remove a track from a playlist (all occurrences, mirroring desktop
     * `retain`). Returns `false` if it was not present. Throws
     * [CoreError.NotFound] for unknown playlist IDs.
     */
    fun removeTrackFromPlaylist(
        playlists: MutableList<Playlist>,
        playlistId: String,
        trackId: String,
    ): Boolean {
        val index = playlists.indexOfFirst { it.id == playlistId }
        if (index < 0) {
            throw CoreError.NotFound("歌单不存在：$playlistId")
        }
        val playlist = playlists[index]
        val remaining = playlist.trackIds.filter { it != trackId }
        if (remaining.size == playlist.trackIds.size) return false
        playlists[index] = playlist.copy(trackIds = remaining)
        return true
    }

    /** Toggle a track's favorite state; returns the new state (true = favorite). */
    fun toggleFavorite(favorites: MutableList<String>, trackId: String): Boolean {
        val pos = favorites.indexOfFirst { it == trackId }
        if (pos >= 0) {
            favorites.removeAt(pos)
            return false
        }
        favorites.add(trackId)
        return true
    }

    /** Record a play: newest first, deduplicated, capped at [MAX_HISTORY_ITEMS]. */
    fun recordHistory(history: MutableList<String>, trackId: String) {
        history.removeAll { it == trackId }
        history.add(0, trackId)
        while (history.size > MAX_HISTORY_ITEMS) {
            history.removeAt(history.size - 1)
        }
    }

    /**
     * Case-insensitive substring search over title, artist and album.
     * An empty or whitespace-only query returns no results.
     */
    fun searchTracks(tracks: List<Track>, query: String): List<Track> {
        val needle = query.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) return emptyList()
        return tracks.filter { track ->
            track.title.lowercase(Locale.ROOT).contains(needle) ||
                track.artist.lowercase(Locale.ROOT).contains(needle) ||
                track.album.lowercase(Locale.ROOT).contains(needle)
        }
    }

    /** Count Unicode scalar values (matches Rust `chars().count()`). */
    fun charCount(value: String): Int = value.codePointCount(0, value.length)

    /** Take at most [count] Unicode scalar values. */
    fun takeCodePoints(value: String, count: Int): String {
        if (count <= 0 || value.isEmpty()) return ""
        val total = value.codePointCount(0, value.length)
        if (total <= count) return value
        return value.substring(0, value.offsetByCodePoints(0, count))
    }
}
