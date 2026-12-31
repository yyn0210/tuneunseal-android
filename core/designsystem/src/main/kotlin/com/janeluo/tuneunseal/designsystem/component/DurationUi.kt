package com.janeluo.tuneunseal.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.format.Formatters

/** Localized "1 h 32 min" / "32 min" / "0 min" label for totals and durations. */
@Composable
fun totalDurationLabel(durationMs: Long): String {
    val parts = Formatters.totalDurationParts(durationMs)
    return when {
        parts.hours > 0L && parts.minutes > 0L ->
            stringResource(R.string.duration_hours_minutes, parts.hours, parts.minutes)
        parts.hours > 0L -> stringResource(R.string.duration_hours, parts.hours)
        else -> stringResource(R.string.duration_minutes, parts.minutes)
    }
}

/** Localized "N songs · 32 min" subtitle; empty playlists show the empty label. */
@Composable
fun playlistSubtitle(trackCount: Int, totalDurationMs: Long): String {
    val count = stringResource(R.string.playlist_count, trackCount)
    val duration = if (trackCount == 0) {
        stringResource(R.string.playlist_empty_duration)
    } else {
        totalDurationLabel(totalDurationMs)
    }
    return "$count · $duration"
}
