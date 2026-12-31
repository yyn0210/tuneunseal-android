package com.janeluo.tuneunseal.library

import java.util.Locale

/**
 * Hard upper bound for reading/writing one audio file's bytes into memory in
 * M1. Metadata scanning and tag rewrite load the whole file (SAF exposes
 * streams, not random access); files above the cap use the platform fallback
 * for reads and fail tag edits with a readable error instead of risking an
 * unbounded allocation. Streaming rewrites are a later optimisation.
 */
const val MAX_TAG_FILE_BYTES: Int = 64 * 1024 * 1024

/**
 * Stable track ID: FNV-1a 64-bit over the normalized path string, formatted as
 * 16 lowercase hex digits (desktop `model.rs::track_id_for_path`).
 *
 * On Android the "path" is a SAF document URI string (or a local cache path
 * for downloaded tracks); canonicalization is the caller's responsibility.
 * Backslashes are normalized to `/` exactly like desktop.
 */
fun trackIdForPath(path: String): String {
    val normalized = path.replace('\\', '/')
    var hash: Long = 0xcbf29ce484222325uL.toLong()
    for (byte in normalized.toByteArray(Charsets.UTF_8)) {
        hash = hash xor (byte.toLong() and 0xFF)
        hash *= 0x100000001b3L
    }
    return String.format(Locale.ROOT, "%016x", hash)
}

/** Lowercase extension without the leading dot (empty when there is none). */
fun extensionOf(nameOrPath: String): String {
    val name = nameOrPath.substringAfterLast('/')
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot == name.length - 1) return ""
    return name.substring(dot + 1).lowercase(Locale.ROOT)
}

/** File stem without directory and last extension (desktop `Path::file_stem`). */
fun stemOf(nameOrPath: String): String {
    val name = nameOrPath.substringAfterLast('/')
    val dot = name.lastIndexOf('.')
    if (dot <= 0) return name
    return name.substring(0, dot)
}

/** MIME type used when creating temporary sibling documents over SAF. */
fun mimeTypeForExtension(ext: String): String = when (ext.lowercase(Locale.ROOT).trimStart('.')) {
    "mp3" -> "audio/mpeg"
    "flac" -> "audio/flac"
    "wav" -> "audio/wav"
    "ogg", "oga" -> "audio/ogg"
    "m4a", "mp4", "alac" -> "audio/mp4"
    "aac" -> "audio/aac"
    "aiff", "aif" -> "audio/aiff"
    "lrc" -> "text/plain"
    "m3u", "m3u8" -> "audio/x-mpegurl"
    else -> "application/octet-stream"
}

/** MIME type for a cover image based on its bytes, matching desktop `cover_extension`. */
fun coverExtension(mime: String?, bytes: ByteArray): String {
    if (!mime.isNullOrBlank()) {
        val lower = mime.lowercase(Locale.ROOT)
        if (lower.contains("png")) return "png"
        if (lower.contains("webp")) return "webp"
        if (lower.contains("gif")) return "gif"
        if (lower.contains("jpeg") || lower.contains("jpg")) return "jpg"
    }
    if (bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
        bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()
    ) {
        return "png"
    }
    if (bytes.size >= 4 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() && bytes[3] == '8'.code.toByte()
    ) {
        return "gif"
    }
    if (bytes.size >= 12 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
        bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
    ) {
        return "webp"
    }
    return "jpg"
}

/** Detect cover MIME type from magic bytes (or fall back to the declared one). */
fun coverMime(bytes: ByteArray, declared: String? = null): String? {
    if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
        bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()
    ) {
        return "image/png"
    }
    if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
        return "image/jpeg"
    }
    if (bytes.size >= 4 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() && bytes[3] == '8'.code.toByte()
    ) {
        return "image/gif"
    }
    if (bytes.size >= 12 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
        bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
    ) {
        return "image/webp"
    }
    return declared
}
