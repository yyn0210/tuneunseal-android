package com.janeluo.tuneunseal.model

import java.util.Locale

/** One timestamped lyric line (desktop `lyrics.rs::LyricLine`). */
data class LyricLine(
    val timestampMs: Long,
    val text: String,
)

/** Parsed synced lyrics. */
data class Lyrics(val lines: List<LyricLine> = emptyList()) {
    fun isEmpty(): Boolean = lines.isEmpty()

    /**
     * Index of the line highlighted at [positionMs]: the last line whose
     * timestamp is `<= positionMs`, or `null` before the first timestamp.
     */
    fun activeLineAt(positionMs: Long): Int? {
        if (lines.isEmpty()) return null
        var lo = 0
        var hi = lines.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timestampMs <= positionMs) lo = mid + 1 else hi = mid
        }
        return if (lo == 0) null else lo - 1
    }

    /**
     * Like [activeLineAt] with a per-track offset. A positive offset delays
     * lyrics: the lookup uses `positionMs - offsetMs` and returns `null` when
     * the effective position is negative.
     */
    fun activeLineAtWithOffset(positionMs: Long, offsetMs: Long): Int? {
        val effective = positionMs - offsetMs
        if (effective < 0) return null
        return activeLineAt(effective)
    }

    companion object {
        fun parse(lrc: String): Lyrics = Lyrics(parseLrc(lrc))
    }
}

/** Parse LRC text into time-sorted lines (desktop `parse_lrc`). */
fun parseLrc(lrc: String): List<LyricLine> {
    val out = ArrayList<Triple<Long, Int, String>>()
    var order = 0
    for (rawLine in lrc.lines()) {
        val line = rawLine.trimStart('\uFEFF').trim()
        if (line.isEmpty()) continue
        var rest = line
        val stamps = ArrayList<Long>()
        while (rest.startsWith("[")) {
            val stripped = rest.substring(1)
            val end = stripped.indexOf(']')
            if (end < 0) break
            val inner = stripped.substring(0, end)
            parseTimestamp(inner)?.let { stamps.add(it) }
            rest = stripped.substring(end + 1)
        }
        val text = rest.trim()
        if (stamps.isEmpty() || text.isEmpty()) continue
        for (ts in stamps) {
            out.add(Triple(ts, order, text))
            order += 1
        }
    }
    out.sortWith(compareBy<Triple<Long, Int, String>>({ it.first }, { it.second }))
    return out.map { LyricLine(it.first, it.third) }
}

/** Parse `mm:ss`, `mm:ss.xx` or `mm:ss.xxx` into milliseconds. */
private fun parseTimestamp(inner: String): Long? {
    val colon = inner.indexOf(':')
    if (colon < 0) return null
    val minutesText = inner.substring(0, colon)
    if (minutesText.isEmpty() || !minutesText.all { it in '0'..'9' }) return null
    val minutes = minutesText.toLongOrNull() ?: return null
    val rest = inner.substring(colon + 1)
    val dot = rest.indexOf('.')
    val secsText = if (dot >= 0) rest.substring(0, dot) else rest
    val fracText = if (dot >= 0) rest.substring(dot + 1) else null
    if (secsText.isEmpty() || secsText.length > 2 || !secsText.all { it in '0'..'9' }) return null
    val secs = secsText.toLongOrNull() ?: return null
    if (secs > 59) return null
    val ms: Long = if (fracText == null) {
        0L
    } else {
        if (fracText.isEmpty() || fracText.length > 3 || !fracText.all { it in '0'..'9' }) return null
        var value = fracText.toLongOrNull() ?: return null
        repeat(3 - fracText.length) { value *= 10 }
        value
    }
    if (minutes > (Long.MAX_VALUE - secs * 1_000L - ms) / 60_000L) return null
    return minutes * 60_000L + secs * 1_000L + ms
}

/**
 * Target line index for auto-scrolling: clamps [activeLine] into
 * `0 until lineCount` and returns `null` when there is nothing to scroll to.
 */
fun lyricScrollTargetIndex(activeLine: Int?, lineCount: Int): Int? {
    if (activeLine == null || lineCount <= 0) return null
    return activeLine.coerceIn(0, lineCount - 1)
}

/** Visual emphasis of a lyric line in the immersive lyrics page. */
enum class LyricLineEmphasis { ACTIVE, ADJACENT, DISTANT }

fun lyricLineEmphasis(index: Int, active: Int?): LyricLineEmphasis = when {
    active == null -> LyricLineEmphasis.DISTANT
    index == active -> LyricLineEmphasis.ACTIVE
    kotlin.math.abs(index - active) == 1 -> LyricLineEmphasis.ADJACENT
    else -> LyricLineEmphasis.DISTANT
}

/**
 * Playback target (ms) that makes the line at [timestampMs] active under
 * [offsetMs]. Positive offsets delay lyrics, so the seek target adds the
 * offset; clamped to non-negative (desktop `lyric_seek_target`).
 */
fun lyricSeekTarget(timestampMs: Long, offsetMs: Long): Long {
    val sum = timestampMs.toDouble() + offsetMs.toDouble()
    if (sum <= 0.0) return 0L
    if (sum >= Long.MAX_VALUE.toDouble()) return Long.MAX_VALUE
    return timestampMs + offsetMs
}

/** Step the per-track offset by [deltaMs] (typically ±500) and clamp. */
fun adjustLyricOffset(currentMs: Long, deltaMs: Long): Long =
    clampLyricOffset(currentMs + deltaMs)

/**
 * Human-readable offset value without the localized "Offset" label:
 * `0.0s`, `+0.5s`, `-1.0s` (desktop `lyric_offset_label` value part).
 */
fun formatLyricOffsetSeconds(offsetMs: Long): String {
    if (offsetMs == 0L) return "0.0s"
    val seconds = offsetMs / 1000.0
    val sign = if (offsetMs > 0) "+" else ""
    return sign + String.format(Locale.ROOT, "%.1fs", seconds)
}
