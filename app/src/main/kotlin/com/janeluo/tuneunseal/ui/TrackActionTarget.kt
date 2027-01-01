package com.janeluo.tuneunseal.ui

import androidx.compose.runtime.saveable.listSaver
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel

/**
 * Single source of truth for the track action sheet: a target always pairs
 * the track id with its optional playlist context in one saver-friendly
 * object, so rotation/recreation restores or drops both together and never
 * leaves a stale playlist id behind.
 *
 * [showPlayActions] is saved too, so the Player "more" sheet (which hides
 * Play / Play next) keeps hiding them after rotation. [sourceTrackIds] is
 * deliberately runtime-only: after recreation the sheet falls back to a
 * single-track queue instead of pushing a potentially large id list through
 * saved instance state.
 */
internal data class TrackActionTarget(
    val trackId: String,
    val playlistId: String? = null,
    val sourceTrackIds: List<String> = emptyList(),
    val showPlayActions: Boolean = true,
) {
    companion object {
        val Saver = listSaver<TrackActionTarget?, String>(
            save = { it.toSaved() },
            restore = { trackActionTargetFromSaved(it) },
        )
    }
}

/** Opening the sheet from a non-playlist screen never carries playlist context. */
internal fun trackActionTarget(
    track: TrackUiModel,
    sourceTrackIds: List<String> = emptyList(),
    showPlayActions: Boolean = true,
): TrackActionTarget = TrackActionTarget(
    trackId = track.id,
    playlistId = null,
    sourceTrackIds = sourceTrackIds,
    showPlayActions = showPlayActions,
)

/** Opening the sheet from playlist detail scopes removal to that playlist only. */
internal fun playlistTrackActionTarget(
    playlistId: String,
    track: TrackUiModel,
    sourceTrackIds: List<String> = emptyList(),
): TrackActionTarget = TrackActionTarget(
    trackId = track.id,
    playlistId = playlistId,
    sourceTrackIds = sourceTrackIds,
)

internal fun TrackActionTarget?.toSaved(): List<String> =
    if (this == null) {
        emptyList()
    } else {
        listOf(trackId, playlistId.orEmpty(), if (showPlayActions) "1" else "0")
    }

internal fun trackActionTargetFromSaved(saved: List<String>): TrackActionTarget? {
    if (saved.isEmpty()) return null
    val trackId = saved.getOrNull(0)?.takeIf { it.isNotEmpty() } ?: return null
    val playlistId = saved.getOrNull(1)?.takeIf { it.isNotEmpty() }
    // Legacy saved state without the third slot defaults to showing Play actions.
    val showPlayActions = saved.getOrNull(2)?.let { it != "0" } ?: true
    return TrackActionTarget(
        trackId = trackId,
        playlistId = playlistId,
        showPlayActions = showPlayActions,
    )
}
