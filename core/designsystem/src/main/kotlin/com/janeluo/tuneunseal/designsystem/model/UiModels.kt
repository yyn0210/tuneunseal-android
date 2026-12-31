package com.janeluo.tuneunseal.designsystem.model

import com.janeluo.tuneunseal.model.Track
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Editability state of a local track's tags (maps M1-B data-layer result codes). */
enum class TrackEditability {
    EDITABLE,
    UNSUPPORTED_FORMAT,
    ENCRYPTED_FORMAT,
    READ_ONLY_GRANT,
    NOT_IN_TREE,
    MISSING,
}

/** Where the current lyrics come from (classified by the data layer). */
enum class LyricsSourceUi { SIDECAR_LRC, EMBEDDED, NONE }

/** Read-only/editable track details shown in the tag editor and details dialog. */
data class TrackInspectionUi(
    val trackId: String,
    val fileName: String,
    val format: String,
    val durationMs: Long,
    val sizeBytes: Long? = null,
    val hasSidecarLrc: Boolean = false,
    val editability: TrackEditability = TrackEditability.EDITABLE,
    val inTree: Boolean = true,
    val localSourceLabel: String? = null,
    val lyricsSource: LyricsSourceUi = LyricsSourceUi.NONE,
    val lyrics: String? = null,
)

/** Result of an asynchronous tag save ([Failed.detail] is user-readable). */
sealed interface TagSaveResult {
    data object Saved : TagSaveResult
    data class Failed(val detail: String) : TagSaveResult
}

/** UI projection of a local track. Contains only local library data. */
data class TrackUiModel(
    val id: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val coverPath: String? = null,
    val format: String = "",
    val isFavorite: Boolean = false,
    val editability: TrackEditability = TrackEditability.EDITABLE,
    val lyrics: String? = null,
) {
    /** Raw artist; blank values are localized by the UI via string resources. */
    val displayArtist: String get() = artist
    val displayAlbum: String get() = album
    val isEditable: Boolean get() = editability == TrackEditability.EDITABLE

    companion object {
        fun from(
            track: Track,
            isFavorite: Boolean = false,
            editability: TrackEditability = TrackEditability.EDITABLE,
        ): TrackUiModel = TrackUiModel(
            id = track.id,
            title = track.title,
            artist = track.artist,
            album = track.album,
            durationMs = track.durationMs,
            coverPath = track.coverPath,
            format = track.format,
            isFavorite = isFavorite,
            editability = editability,
            lyrics = track.lyrics,
        )
    }
}

/** Normalized skip/failure reasons mapped to localized labels by the UI. */
enum class ImportReason {
    ENCRYPTED_FORMAT,
    DUPLICATE,
    UNSUPPORTED_FORMAT,
    MISSING_FILE,
    READ_FAILED,
    PERMISSION_DENIED,
    REMOTE_LINK,
    WINDOWS_PATH,
    UNC_PATH,
    POSIX_PATH,
    PLAYLIST_WRITE_FAILED,
    OTHER,
}

data class ReasonCount(val reason: ImportReason, val count: Int)

/** Result panel model shared by SAF scan/import and M3U import. */
data class ImportResultUi(
    val id: Long,
    val kind: Kind,
    val isError: Boolean = false,
    val errorMessage: String? = null,
    val imported: Int = 0,
    val skipped: Int = 0,
    val skippedReasons: List<ReasonCount> = emptyList(),
    val failed: Int = 0,
    val failureReasons: List<ReasonCount> = emptyList(),
    val playlistId: String? = null,
    val playlistName: String? = null,
    val playlistTrackCount: Int = 0,
    val newTrackCount: Int = 0,
) {
    enum class Kind { SCAN, M3U }
}

/** UI projection of a playlist row. */
data class PlaylistUiModel(
    val id: String,
    val name: String,
    val trackCount: Int,
    val totalDurationMs: Long,
    val createdAtMs: Long,
)

/** Search category filter on the global search page. */
enum class SearchFilter { ALL, TRACKS, ALBUMS, ARTISTS }

data class AlbumUiModel(
    val name: String,
    val artist: String,
    val trackCount: Int,
    val totalDurationMs: Long,
    val coverPath: String?,
    val tracks: List<TrackUiModel>,
)

data class ArtistUiModel(
    val name: String,
    val trackCount: Int,
    val albumCount: Int,
    val coverPath: String?,
    val tracks: List<TrackUiModel>,
) {
    val initial: String get() = name.firstOrNull()?.toString() ?: "?"
    val albums: List<AlbumUiModel> get() = buildAlbumUiModels(tracks)
}

/** Editable tag form payload passed from the tag editor to the ViewModel. */
data class TagEditForm(
    val title: String,
    val artist: String,
    val album: String,
    val lyrics: String,
)

/** Build album groups from UI track models (blank albums skipped, sorted by name). */
fun buildAlbumUiModels(tracks: List<TrackUiModel>): List<AlbumUiModel> =
    tracks.filter { it.album.isNotBlank() }
        .groupBy { it.album }
        .toSortedMap()
        .map { (name, albumTracks) ->
            AlbumUiModel(
                name = name,
                artist = albumTracks.first().artist,
                trackCount = albumTracks.size,
                totalDurationMs = albumTracks.sumOf { it.durationMs },
                coverPath = albumTracks.firstNotNullOfOrNull { it.coverPath },
                tracks = albumTracks,
            )
        }

/** Build artist groups from UI track models (blank artists skipped, sorted by name). */
fun buildArtistUiModels(tracks: List<TrackUiModel>): List<ArtistUiModel> =
    tracks.filter { it.artist.isNotBlank() }
        .groupBy { it.artist }
        .toSortedMap()
        .map { (name, artistTracks) ->
            ArtistUiModel(
                name = name,
                trackCount = artistTracks.size,
                albumCount = artistTracks.map { it.album }.filter { it.isNotBlank() }.distinct().size,
                coverPath = artistTracks.firstNotNullOfOrNull { it.coverPath },
                tracks = artistTracks,
            )
        }

/** Build playlist rows with total durations derived from the current track list. */
fun buildPlaylistUiModels(
    playlists: List<com.janeluo.tuneunseal.model.Playlist>,
    tracks: List<TrackUiModel>,
): List<PlaylistUiModel> {
    val byId = tracks.associateBy { it.id }
    return playlists.map { playlist ->
        val total = playlist.trackIds.sumOf { byId[it]?.durationMs ?: 0L }
        PlaylistUiModel(
            id = playlist.id,
            name = playlist.name,
            trackCount = playlist.trackIds.size,
            totalDurationMs = total,
            createdAtMs = playlist.createdAtMs,
        )
    }
}

/** Pure "artist · album" subtitle with localized fallbacks for blank fields. */
fun formatTrackSubtitle(
    artist: String,
    album: String,
    unknownArtist: String,
    unknownAlbum: String,
): String = "${artist.ifBlank { unknownArtist }} · ${album.ifBlank { unknownAlbum }}"

/** History bucket used by the Recently played screen (local calendar dates). */
enum class HistoryGroup { TODAY, YESTERDAY, THIS_WEEK, EARLIER }

/** One history section: bucket + tracks in newest-first play order. */
data class HistorySection(val group: HistoryGroup, val tracks: List<TrackUiModel>)

/**
 * Bucket a play timestamp by local calendar date: same day -> TODAY,
 * previous day -> YESTERDAY, within the last 7 days (today-6..) -> THIS_WEEK,
 * older or missing timestamps -> EARLIER.
 */
fun historyGroupFor(playedAtMs: Long?, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): HistoryGroup {
    if (playedAtMs == null || playedAtMs <= 0L) return HistoryGroup.EARLIER
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val playedDate: LocalDate = Instant.ofEpochMilli(playedAtMs).atZone(zone).toLocalDate()
    return when {
        playedDate == today -> HistoryGroup.TODAY
        playedDate == today.minusDays(1) -> HistoryGroup.YESTERDAY
        !playedDate.isBefore(today.minusDays(6)) -> HistoryGroup.THIS_WEEK
        else -> HistoryGroup.EARLIER
    }
}

/** Group history ids (newest first) into TODAY / YESTERDAY / THIS_WEEK / EARLIER sections. */
fun buildHistorySections(
    history: List<String>,
    historyTimes: Map<String, Long>,
    tracks: List<TrackUiModel>,
    nowMs: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): List<HistorySection> {
    val byId = tracks.associateBy { it.id }
    val grouped = LinkedHashMap<HistoryGroup, MutableList<TrackUiModel>>()
    for (id in history) {
        val track = byId[id] ?: continue
        val group = historyGroupFor(historyTimes[id], nowMs, zone)
        grouped.getOrPut(group) { ArrayList() }.add(track)
    }
    return HistoryGroup.entries.mapNotNull { group ->
        grouped[group]?.takeIf { it.isNotEmpty() }?.let { HistorySection(group, it) }
    }
}
