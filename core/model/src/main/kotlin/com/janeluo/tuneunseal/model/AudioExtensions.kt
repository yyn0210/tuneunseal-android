package com.janeluo.tuneunseal.model

/**
 * Audio extensions that can be decoded locally (desktop v0.6.1
 * `library.rs::PLAIN_AUDIO_EXTENSIONS`).
 */
val PLAIN_AUDIO_EXTENSIONS: List<String> = listOf(
    "mp3", "flac", "wav", "ogg", "oga", "m4a", "mp4", "aac", "aiff", "aif", "alac",
)

/**
 * Extensions of encrypted/proprietary containers that this public build does
 * not support. They are only ever skipped/rejected by extension and must never
 * be decrypted, parsed or cached (compliance red line).
 */
val ENCRYPTED_AUDIO_EXTENSIONS: List<String> = listOf(
    "ncm", "qmc0", "qmc3", "qmc6", "qmcflac", "qmcogg", "mflac", "mflac0", "mflac512",
    "mflac256", "mgg", "mgg0", "mgg1", "mggl", "kgm", "kgma", "vpr", "kwm", "mg3d",
)

private fun normalizedExtension(ext: String): String =
    ext.trim().trimStart('.').lowercase()

fun isPlainAudioExtension(ext: String): Boolean =
    PLAIN_AUDIO_EXTENSIONS.contains(normalizedExtension(ext))

/** True when the extension is a recognized encrypted container. */
fun isEncryptedAudioExtension(ext: String): Boolean {
    val normalized = normalizedExtension(ext)
    if (ENCRYPTED_AUDIO_EXTENSIONS.contains(normalized)) return true
    // Prefix-matched families (e.g. `.mflac<N>`, `.mgg<N>`, `.qmc*`).
    val prefix = normalized.trimEnd { it in '0'..'9' }
    return prefix == "mflac" || prefix == "mgg" || prefix == "qmc"
}

/** Only plain, directly playable audio files are supported. */
fun isSupportedExtension(ext: String): Boolean = isPlainAudioExtension(ext)
