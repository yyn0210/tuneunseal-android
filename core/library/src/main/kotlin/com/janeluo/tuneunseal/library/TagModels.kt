package com.janeluo.tuneunseal.library

import com.janeluo.tuneunseal.model.CoreError

/** Metadata extracted from an audio file's tags (desktop lofty fields). */
data class ParsedTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long = 0L,
    val lyrics: String? = null,
    val coverBytes: ByteArray? = null,
    val coverMime: String? = null,
)

/** Editable metadata fields for an audio file (desktop `TrackTagEdit`). */
data class TrackTagEdit(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val lyrics: String = "",
)

/**
 * Validate and normalize tag edit fields (desktop `tags.rs::normalize_tag_edit`):
 * the title is required after trimming; artist and album are trimmed; lyrics
 * are kept verbatim (multi-line text, may be empty).
 */
fun normalizeTagEdit(edit: TrackTagEdit): TrackTagEdit {
    val title = edit.title.trim()
    if (title.isEmpty()) {
        throw CoreError.InvalidInput("标题不能为空")
    }
    return TrackTagEdit(
        title = title,
        artist = edit.artist.trim(),
        album = edit.album.trim(),
        lyrics = edit.lyrics,
    )
}
