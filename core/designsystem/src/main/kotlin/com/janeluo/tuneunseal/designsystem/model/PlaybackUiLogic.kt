package com.janeluo.tuneunseal.designsystem.model

import kotlin.math.roundToLong
import java.util.Locale

/** Notification permission state shown on the M2 settings page. */
enum class NotificationPermissionUiState {
    /** Android 13+ and the user granted POST_NOTIFICATIONS. */
    GRANTED,

    /** Android 13+ and the permission is not granted. */
    NOT_GRANTED,

    /** Android 12 and lower: there is no runtime notification permission. */
    NOT_REQUIRED,
}

/**
 * Pure mapping for the notification permission row. Android 13 (API 33)
 * introduced the runtime POST_NOTIFICATIONS permission; older versions show
 * notifications by default, so the UI reports "not required".
 */
fun notificationPermissionState(apiLevel: Int, granted: Boolean): NotificationPermissionUiState = when {
    apiLevel < 33 -> NotificationPermissionUiState.NOT_REQUIRED
    granted -> NotificationPermissionUiState.GRANTED
    else -> NotificationPermissionUiState.NOT_GRANTED
}

/** True when the mini player should be shown (current item or non-empty queue). */
fun shouldShowMiniPlayer(hasCurrent: Boolean, queueSize: Int): Boolean =
    hasCurrent || queueSize > 0

/** Playback position as a 0..1 fraction; unknown durations map to 0. */
fun playbackProgressFraction(positionMs: Long, durationMs: Long): Float {
    if (durationMs <= 0L) return 0f
    return (positionMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.0).toFloat()
}

/** Target seek position (ms) for a slider fraction, clamped to `0..durationMs`. */
fun seekTargetMs(fraction: Float, durationMs: Long): Long {
    if (durationMs <= 0L) return 0L
    return (fraction.coerceIn(0f, 1f).toDouble() * durationMs.toDouble()).roundToLong()
}

/**
 * Formats a sleep-timer countdown as `mm:ss`, rounded up to the next whole
 * second so a freshly armed 15:00 timer reads `15:00` and reaches `00:00`
 * exactly at expiry. Negative values clamp to `00:00`.
 */
fun formatSleepRemaining(remainingMs: Long): String {
    val totalSeconds = (remainingMs.coerceAtLeast(0L) + 999L) / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
}
