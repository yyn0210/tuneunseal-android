package com.janeluo.tuneunseal.library

import java.io.File
import java.io.IOException

/**
 * Cover cache under `<cacheDir>/covers/`.
 *
 * File name is `<track_id>.<ext>` with the extension chosen from the MIME
 * type / magic bytes exactly like desktop `library.rs::save_cover`. Rules:
 * - empty cover bytes are never cached (`null` returned);
 * - an existing identical file is a cache hit and left untouched;
 * - writing a new extension for the same track removes stale files of that
 *   track with other cover extensions;
 * - [cleanup] removes cover files whose track ID is no longer in the library
 *   (track IDs are 16 hex digits, cover files are `<id>.<png|webp|gif|jpg>`);
 * - clearing application cache (`Store.clearCache`) preserves `covers/`
 *   because it only removes `remote/`, `updates/` and legacy `decrypted/`.
 */
class CoverCache(val dir: File) {

    /**
     * Save [bytes] for [trackId] and return the absolute cache path, or null
     * when there is no cover or the write failed (desktop ignores cover write
     * errors).
     */
    fun save(trackId: String, bytes: ByteArray?, mime: String?): String? {
        if (bytes == null || bytes.isEmpty()) return null
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) return null
        val ext = coverExtension(mime, bytes)
        val target = File(dir, "$trackId.$ext")
        if (target.isFile && sameContent(target, bytes)) return target.absolutePath
        // Remove stale covers for this track that use a different extension.
        val prefix = "$trackId."
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith(prefix) && file.name != target.name) {
                file.delete()
            }
        }
        return try {
            target.writeBytes(bytes)
            if (target.isFile && target.length() > 0) target.absolutePath else null
        } catch (_: IOException) {
            null
        }
    }

    /** Cached cover file for [trackId], if any (first match by extension priority). */
    fun find(trackId: String): File? {
        for (ext in EXTENSIONS) {
            val file = File(dir, "$trackId.$ext")
            if (file.isFile && file.length() > 0) return file
        }
        return null
    }

    /**
     * Remove cover files whose track ID is not in [validTrackIds].
     * Returns the number of removed files.
     */
    fun cleanup(validTrackIds: Set<String>): Int {
        val files = dir.listFiles() ?: return 0
        var removed = 0
        for (file in files) {
            if (!file.isFile) continue
            val stem = file.name.substringBeforeLast('.')
            if (stem !in validTrackIds && file.delete()) removed += 1
        }
        return removed
    }

    /** Remove every cover file in the cache directory; returns removed count. */
    fun clearAll(): Int {
        val files = dir.listFiles() ?: return 0
        var removed = 0
        for (file in files) {
            if (file.isFile && file.delete()) removed += 1
        }
        return removed
    }

    private fun sameContent(file: File, bytes: ByteArray): Boolean {
        if (file.length() != bytes.size.toLong()) return false
        return try {
            file.readBytes().contentEquals(bytes)
        } catch (_: IOException) {
            false
        }
    }

    private companion object {
        val EXTENSIONS = listOf("png", "webp", "gif", "jpg")
    }
}
