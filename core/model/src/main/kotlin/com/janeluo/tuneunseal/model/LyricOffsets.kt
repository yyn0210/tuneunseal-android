package com.janeluo.tuneunseal.model

/** Lyric offset step in ms (half a second). */
const val LYRIC_OFFSET_STEP_MS: Long = 500L

/** Minimum lyric offset in ms (-10 s). */
const val LYRIC_OFFSET_MIN_MS: Long = -10_000L

/** Maximum lyric offset in ms (+10 s). */
const val LYRIC_OFFSET_MAX_MS: Long = 10_000L

/**
 * Clamp a lyric offset to [-10_000, +10_000] ms (desktop
 * `lyrics.rs::clamp_lyric_offset`). `lyric_offsets.json` stores non-zero
 * clamped offsets keyed by track ID; LRC parsing itself is M3.
 */
fun clampLyricOffset(offsetMs: Long): Long =
    offsetMs.coerceIn(LYRIC_OFFSET_MIN_MS, LYRIC_OFFSET_MAX_MS)
