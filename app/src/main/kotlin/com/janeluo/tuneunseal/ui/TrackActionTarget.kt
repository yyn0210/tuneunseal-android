package com.janeluo.tuneunseal.ui

import androidx.compose.runtime.saveable.listSaver
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel

/**
 * Single source of truth for the track action sheet: a target always pairs
 * the track id with its optional playlist context in one saver-friendly
 * object, so rotation/recreation restores or drops both together and never
 * leaves a stale playlist id behind.
 */
internal data class TrackActionTarget(
    val trackId: String,
    val playlistId: String? = null,
) {
    companion object {
        val Saver = listSaver<TrackActionTarget?, String>(
            save = { it.toSaved() },
            restore = { trackActionTargetFromSaved(it) },
        )
    }
}

/** Opening the sheet from a non-playlist screen never carries playlist context. */
internal fun trackActionTarget(track: TrackUiModel): TrackActionTarget =
    TrackActionTarget(trackId = track.id, playlistId = null)

/** Opening the sheet from playlist detail scopes removal to that playlist only. */
internal fun playlistTrackActionTarget(playlistId: String, track: TrackUiModel): TrackActionTarget =
    TrackActionTarget(trackId = track.id, playlistId = playlistId)

internal fun TrackActionTarget?.toSaved(): List<String> =
    if (this == null) emptyList() else listOf(trackId, playlistId.orEmpty())

internal fun trackActionTargetFromSaved(saved: List<String>): TrackActionTarget? {
    if (saved.isEmpty()) return null
    val trackId = saved.getOrNull(0)?.takeIf { it.isNotEmpty() } ?: return null
    val playlistId = saved.getOrNull(1)?.takeIf { it.isNotEmpty() }
    return TrackActionTarget(trackId = trackId, playlistId = playlistId)
}
