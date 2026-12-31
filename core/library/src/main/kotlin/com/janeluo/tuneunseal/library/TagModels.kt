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

/** Tag write eligibility for a local track (UI maps each state to a reason). */
enum class TrackEditability {
    EDITABLE,
    UNSUPPORTED_FORMAT,
    ENCRYPTED_FORMAT,
    READ_ONLY_GRANT,
    NOT_IN_TREE,
    MISSING,
}

/** Read-only track details for the tag editor and details dialog. */
data class TrackInspection(
    val trackId: String,
    val fileName: String,
    val format: String,
    val durationMs: Long,
    val sizeBytes: Long? = null,
    val hasSidecarLrc: Boolean = false,
    val editability: TrackEditability = TrackEditability.EDITABLE,
    /** True when the track lives under a registered SAF tree root (vs single-file import). */
    val inTree: Boolean = false,
)
