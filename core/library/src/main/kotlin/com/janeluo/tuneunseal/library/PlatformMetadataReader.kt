package com.janeluo.tuneunseal.library

/** Metadata returned by the platform fallback (`MediaMetadataRetriever`). */
data class PlatformMetadata(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long = 0L,
    val lyrics: String? = null,
    val coverBytes: ByteArray? = null,
    val coverMime: String? = null,
)

/**
 * Platform metadata fallback used when the self-built parser cannot read a
 * container or a field is missing. Production uses `MediaMetadataRetriever`
 * over the SAF URI; JVM tests inject a fake.
 */
fun interface PlatformMetadataReader {
    fun read(uri: String): PlatformMetadata?
}
