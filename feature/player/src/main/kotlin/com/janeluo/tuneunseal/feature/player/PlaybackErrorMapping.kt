package com.janeluo.tuneunseal.feature.player

import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.playback.PlaybackError

/** Localized copy for a playback failure (never shows raw CoreError text as primary UI). */
data class PlaybackErrorCopy(val titleRes: Int, val descRes: Int)

fun playbackErrorCopy(error: PlaybackError): PlaybackErrorCopy = when (error) {
    PlaybackError.MISSING_SOURCE -> PlaybackErrorCopy(
        R.string.player_error_missing_title,
        R.string.player_error_missing_desc,
    )
    PlaybackError.UNSUPPORTED_FORMAT -> PlaybackErrorCopy(
        R.string.player_error_unsupported_title,
        R.string.player_error_unsupported_desc,
    )
    PlaybackError.PERMISSION_DENIED -> PlaybackErrorCopy(
        R.string.player_error_permission_title,
        R.string.player_error_permission_desc,
    )
    PlaybackError.LOAD_FAILED -> PlaybackErrorCopy(
        R.string.player_error_load_title,
        R.string.player_error_load_desc,
    )
    PlaybackError.PLAYBACK_FAILED -> PlaybackErrorCopy(
        R.string.player_error_playback_title,
        R.string.player_error_playback_desc,
    )
    PlaybackError.SEEK_FAILED -> PlaybackErrorCopy(
        R.string.player_error_seek_title,
        R.string.player_error_seek_desc,
    )
    PlaybackError.UNKNOWN -> PlaybackErrorCopy(
        R.string.player_error_unknown_title,
        R.string.player_error_unknown_desc,
    )
}
