package com.janeluo.tuneunseal.library

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri

/**
 * Platform metadata fallback backed by [MediaMetadataRetriever].
 *
 * Used only when the self-built [TagReader] returns null (unknown container)
 * or yields no usable core fields. Duration, title, artist, album and embedded
 * picture are mapped to [PlatformMetadata]; cover type is detected from the
 * picture bytes' magic. Failures return null so scanning keeps the
 * filename-based fallbacks.
 */
class MediaMetadataRetrieverMetadataReader(
    private val context: Context,
    private val maxCoverBytes: Int = 8 * 1024 * 1024,
) : PlatformMetadataReader {

    override fun read(uri: String): PlatformMetadata? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, Uri.parse(uri))
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() }
            val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() }
            val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                ?.takeIf { it.isNotBlank() }
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.trim()
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L
            val picture = try {
                retriever.embeddedPicture?.takeIf { it.isNotEmpty() && it.size <= maxCoverBytes }
            } catch (_: Exception) {
                null
            }
            if (title == null && artist == null && album == null && durationMs == 0L && picture == null) {
                return null
            }
            PlatformMetadata(
                title = title,
                artist = artist,
                album = album,
                durationMs = durationMs,
                lyrics = null,
                coverBytes = picture,
                coverMime = picture?.let { coverMime(it) },
            )
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }
}
