package com.janeluo.tuneunseal.designsystem.format

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure formatting helpers shared by all M1 screens. Localizable text is kept
 * out of this file (screens combine these values with string resources).
 */
object Formatters {

    /** `m:ss` for < 1h, `h:mm:ss` otherwise; unknown (<= 0) renders `--:--`. */
    fun formatDuration(durationMs: Long): String {
        if (durationMs <= 0L) return "--:--"
        val totalSeconds = durationMs / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
        }
    }

    data class TotalDurationParts(val hours: Long, val minutes: Long)

    /** Split a total duration into hours and remaining minutes (rounded down). */
    fun totalDurationParts(durationMs: Long): TotalDurationParts {
        val safe = durationMs.coerceAtLeast(0L)
        val totalMinutes = safe / 60_000L
        return TotalDurationParts(hours = totalMinutes / 60L, minutes = totalMinutes % 60L)
    }

    /** Format epoch milliseconds as `yyyy-MM-dd` in the system time zone. */
    fun formatDate(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        if (epochMs <= 0L) return "—"
        return DateTimeFormatter.ofPattern("yyyy-MM-dd")
            .withZone(zoneId)
            .format(Instant.ofEpochMilli(epochMs))
    }

    /** Group a sorted-descending list of history ids against the current library. */
    fun <T> resolveHistory(historyIds: List<String>, tracksById: Map<String, T>): List<T> =
        historyIds.mapNotNull { tracksById[it] }

    /** Case-insensitive filename extension without the dot ("" when missing). */
    fun extensionOf(name: String): String {
        val base = name.substringBefore('?').substringAfterLast('/')
        val dot = base.lastIndexOf('.')
        return if (dot <= 0 || dot == base.length - 1) "" else base.substring(dot + 1).lowercase(Locale.ROOT)
    }

    /** Human-readable byte size ("8.2 MB", "512 KB"); null renders "—" in the UI. */
    fun formatBytes(bytes: Long?): String? {
        if (bytes == null || bytes < 0L) return null
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.ROOT, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.ROOT, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.ROOT, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    /** Stem of a file name (before the last dot). */
    fun stemOf(name: String): String {
        val base = name.substringAfterLast('/')
        val dot = base.lastIndexOf('.')
        return if (dot <= 0) base else base.substring(0, dot)
    }
}
