package com.janeluo.tuneunseal.model

/** Product name used in documents and user agents. */
const val APP_NAME: String = "TuneUnseal"

/** Display label for tracks whose `artist` tag is missing or blank. */
const val UNKNOWN_ARTIST: String = "未知歌手"

/** Display label for tracks whose `album` tag is missing or blank. */
const val UNKNOWN_ALBUM: String = "未知专辑"

/**
 * A track in the local library (`library.json` -> `tracks[]`).
 *
 * Field names and defaults match the desktop v0.6.1 `Track` serde schema:
 * `id`, `path`, `title`, `artist`, `album`, `duration_ms`, `format`,
 * `cover_path`, `lyrics`, `added_at_ms`.
 *
 * [path] is kept as a string for JSON compatibility. Desktop stores an
 * absolute filesystem path; Android (M1-B) stores a SAF document URI string in
 * the same field (see `docs/parity-differences.md`).
 */
data class Track(
    val id: String,
    val path: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val format: String = "",
    val coverPath: String? = null,
    val lyrics: String? = null,
    val addedAtMs: Long = 0L,
)

/**
 * One playable entry in the playback queue (`session.json` -> `queue[]`).
 *
 * Mirrors desktop `QueueItem`: `id`, `title`, `artist`, `album`, `path`,
 * `duration_ms`, `source_label` (nullable).
 */
data class QueueItem(
    val id: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val path: String,
    val durationMs: Long = 0L,
    val sourceLabel: String? = null,
)

/**
 * Persisted local library (`library.json`).
 *
 * Desktop stores registered scan roots plus the track snapshot. On Android
 * `roots` holds persisted SAF tree URI strings (M1-B); the JSON field names are
 * unchanged.
 */
data class LibraryData(
    val roots: List<String> = emptyList(),
    val tracks: List<Track> = emptyList(),
)

/**
 * A playlist (`playlists.json` element).
 *
 * `track_ids` preserves insertion order; duplicate IDs are not added by
 * [addTrackToPlaylist]. `created_at_ms` is epoch milliseconds and is preserved
 * across renames.
 */
data class Playlist(
    val id: String,
    val name: String,
    val trackIds: List<String> = emptyList(),
    val createdAtMs: Long = 0L,
)

/**
 * Aggregated album card derived from library tracks.
 *
 * Mirrors desktop `LibraryTab::Albums`: tracks with a blank `album` are
 * skipped, albums are keyed by the raw album string and sorted by name; the
 * displayed artist comes from the first track of the album (or
 * [UNKNOWN_ARTIST] when blank).
 */
data class AlbumView(
    val name: String,
    val artist: String,
    val tracks: List<Track>,
) {
    val trackCount: Int get() = tracks.size
    val displayArtist: String get() = artist.ifBlank { UNKNOWN_ARTIST }
    val coverPath: String? get() = tracks.firstOrNull()?.coverPath
}

/**
 * Aggregated artist row derived from library tracks.
 *
 * Mirrors desktop `LibraryTab::Artists`: tracks with a blank `artist` are
 * skipped; rows are sorted by artist name.
 */
data class ArtistView(
    val name: String,
    val tracks: List<Track>,
) {
    val trackCount: Int get() = tracks.size
    val initial: String get() = name.firstOrNull()?.toString() ?: "?"
}

/**
 * Group library tracks into album views, sorted by album name.
 *
 * Mirrors the desktop album tab grouping: blank albums are ignored, the
 * album artist is taken from the first track in library order.
 */
fun buildAlbumViews(tracks: List<Track>): List<AlbumView> {
    val grouped = LinkedHashMap<String, MutableList<Track>>()
    for (track in tracks) {
        if (track.album.isBlank()) continue
        grouped.getOrPut(track.album) { ArrayList() }.add(track)
    }
    return grouped.entries
        .sortedBy { it.key }
        .map { (name, albumTracks) ->
            AlbumView(
                name = name,
                artist = albumTracks.first().artist,
                tracks = albumTracks.toList(),
            )
        }
}

/**
 * Group library tracks into artist views, sorted by artist name.
 *
 * Mirrors the desktop artist tab grouping: blank artists are ignored.
 */
fun buildArtistViews(tracks: List<Track>): List<ArtistView> {
    val grouped = LinkedHashMap<String, MutableList<Track>>()
    for (track in tracks) {
        if (track.artist.isBlank()) continue
        grouped.getOrPut(track.artist) { ArrayList() }.add(track)
    }
    return grouped.entries
        .sortedBy { it.key }
        .map { (name, artistTracks) -> ArtistView(name, artistTracks.toList()) }
}

/**
 * Convert a library track into a queue entry for [playPath] (desktop
 * `Track::to_queue_item`). Android M5 will pass the playable source (local
 * path, SAF URI or cached remote file) here; `source_label` starts as null.
 */
fun Track.toQueueItem(playPath: String = path): QueueItem = QueueItem(
    id = id,
    title = title,
    artist = artist,
    album = album,
    path = playPath,
    durationMs = durationMs,
    sourceLabel = null,
)

/** Display artist label for a track (blank -> [UNKNOWN_ARTIST]). */
fun Track.displayArtist(): String = artist.ifBlank { UNKNOWN_ARTIST }

/** Display album label for a track (blank -> [UNKNOWN_ALBUM]). */
fun Track.displayAlbum(): String = album.ifBlank { UNKNOWN_ALBUM }
