package com.janeluo.tuneunseal.feature.online

import com.janeluo.tuneunseal.model.clampOnlineLimit
import com.janeluo.tuneunseal.online.HiddenReason
import com.janeluo.tuneunseal.online.OnlinePluginAvailability
import com.janeluo.tuneunseal.online.OnlineSourceError
import com.janeluo.tuneunseal.online.OnlineTrack
import com.janeluo.tuneunseal.online.formatSizeText
import com.janeluo.tuneunseal.online.hiddenSummaryText
import com.janeluo.tuneunseal.online.onlineHiddenCounts
import com.janeluo.tuneunseal.online.visibleOnlineTracks

/** Per-row download state rendered in the online result table. */
enum class OnlineDownloadStatus { QUEUED, RUNNING, SUCCESS, FAILED }

data class OnlineDownloadRowUi(
    val status: OnlineDownloadStatus,
    val message: String? = null,
    val fileName: String? = null,
    val coverWarning: String? = null,
)

/** Batch download progress + completion summary shown on the online page. */
data class OnlineBatchUi(
    val total: Int,
    val done: Int,
    val success: Int,
    val failure: Int,
    val coverWarnings: Int,
    val active: Boolean,
    val summaryMessage: String? = null,
    val firstError: String? = null,
)

/** One selectable online source in the UI (display name + persisted selection). */
data class OnlineSourceUi(
    val id: String,
    val name: String,
    val selected: Boolean,
)

/** Complete UI state for the M5 online search page. */
data class OnlineUiState(
    val query: String = "",
    val sources: List<OnlineSourceUi> = emptyList(),
    val availability: OnlinePluginAvailability = OnlinePluginAvailability.NOT_INSTALLED,
    val limit: Int = 20,
    val searching: Boolean = false,
    val hasSearched: Boolean = false,
    val probing: Boolean = false,
    val completedSourceIds: Set<String> = emptySet(),
    val failedSourceIds: Set<String> = emptySet(),
    val tracks: List<OnlineTrack> = emptyList(),
    val sourceErrors: List<OnlineSourceError> = emptyList(),
    val filterText: String = "",
    val showHidden: Boolean = false,
    val selectedKeys: Set<String> = emptySet(),
    val playingKey: String? = null,
    val playingTitle: String? = null,
    val downloadRows: Map<String, OnlineDownloadRowUi> = emptyMap(),
    val batch: OnlineBatchUi? = null,
    val downloadDirDisplay: String = "",
    val downloadDirIsCustom: Boolean = false,
    val statusMessage: String? = null,
    val validationMessage: String? = null,
) {
    /** Visible rows after the default hide-unplayable policy and filter. */
    val visibleTracks: List<OnlineTrack>
        get() = visibleOnlineTracks(tracks, showHidden, filterText)

    val hiddenCount: Int
        get() = onlineHiddenCounts(tracks).let { (noLink, trial) -> noLink + trial }

    val hiddenSummary: String?
        get() = if (hiddenCount > 0) hiddenSummaryText(tracks) else null

    val allVisibleSelected: Boolean
        get() = visibleTracks.any { it.playable } &&
            visibleTracks.filter { it.playable }.all { it.key() in selectedKeys }

    val selectedPlayableCount: Int
        get() = tracks.count { it.playable && it.key() in selectedKeys }
}

// ---------------------------------------------------------------------------
// Pure display/format helpers (unit-testable without Compose)
// ---------------------------------------------------------------------------

const val MISSING_PLACEHOLDER: String = "—"
const val UNKNOWN_ARTIST: String = "未知歌手"
const val UNKNOWN_ALBUM: String = "未知专辑"

fun onlineSourceName(sources: List<OnlineSourceUi>, sourceId: String): String =
    sources.firstOrNull { it.id == sourceId }?.name?.takeIf { it.isNotBlank() } ?: sourceId

fun formatSourceError(sources: List<OnlineSourceUi>, error: OnlineSourceError): String =
    "${onlineSourceName(sources, error.sourceId)}：${error.message}"

fun onlineTitleText(track: OnlineTrack): String =
    track.title.takeIf { it.isNotBlank() } ?: MISSING_PLACEHOLDER

fun onlineArtistText(track: OnlineTrack): String =
    track.artist.takeIf { it.isNotBlank() } ?: UNKNOWN_ARTIST

fun onlineAlbumText(track: OnlineTrack): String =
    track.album.takeIf { it.isNotBlank() } ?: UNKNOWN_ALBUM

fun onlineDurationText(track: OnlineTrack): String {
    if (track.durationMs <= 0L) return MISSING_PLACEHOLDER
    val totalSeconds = track.durationMs / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(java.util.Locale.ROOT, minutes, seconds)
}

fun onlineFormatText(track: OnlineTrack): String =
    track.format.trim().takeIf { it.isNotEmpty() } ?: MISSING_PLACEHOLDER

fun onlineSizeText(track: OnlineTrack): String =
    formatSizeText(track.sizeBytes).takeIf { it.isNotEmpty() } ?: MISSING_PLACEHOLDER

fun onlineUnplayableLabel(reason: HiddenReason?): String =
    inHiddenLabel(reason)

private fun inHiddenLabel(reason: HiddenReason?): String = when (reason) {
    HiddenReason.TRIAL_CLIP -> "仅试听片段"
    else -> "未找到直链"
}

/** Select/clear the whole visible playable set. */
fun toggleSelectAllVisible(
    selectedKeys: Set<String>,
    visibleTracks: List<OnlineTrack>,
    select: Boolean,
): Set<String> {
    val playableKeys = visibleTracks.filter { it.playable }.map { it.key() }.toSet()
    return if (select) selectedKeys + playableKeys else selectedKeys - playableKeys
}

/** Keep only selections that still exist in the current result set. */
fun pruneSelection(selectedKeys: Set<String>, tracks: List<OnlineTrack>): Set<String> {
    val valid = tracks.map { it.key() }.toSet()
    return selectedKeys.filter { it in valid }.toSet()
}

/** Clamp and validate a limit value coming from the settings UI. */
fun sanitizeLimitInput(value: Int): Int = clampOnlineLimit(value)

/**
 * Whether the search trigger should be ignored because a search is already
 * running (desktop ignores duplicate triggers while searching).
 */
fun canStartSearch(searching: Boolean): Boolean = !searching
