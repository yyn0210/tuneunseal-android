package com.janeluo.tuneunseal.online

import com.janeluo.tuneunseal.model.isSafTreeUri
import java.net.URI
import java.net.URLDecoder
import java.util.Collections
import java.util.Locale

/** Which storage backend the download directory resolves to. */
enum class DownloadDirMode { MEDIA_STORE_DEFAULT, APP_PRIVATE_FALLBACK, SAF_TREE }

/**
 * Pure download-directory resolution shared by production and JVM tests:
 * - empty (or an unsupported non-SAF custom value) -> default:
 *   MediaStore `Download/TuneUnseal` on API 29+, app-private `filesDir/downloads` on API 28;
 * - persisted SAF tree URI -> custom directory.
 */
data class DownloadDirPlan(
    val mode: DownloadDirMode,
    val treeUri: String? = null,
    val displayPath: String,
    val customRequestedButIgnored: Boolean = false,
)

const val DEFAULT_DOWNLOAD_SUBDIR: String = "TuneUnseal"
const val DEFAULT_DOWNLOAD_RELATIVE_PATH: String = "Download/$DEFAULT_DOWNLOAD_SUBDIR/"

fun planDownloadDir(
    downloadDir: String,
    sdkInt: Int,
    filesDirPath: String,
): DownloadDirPlan {
    val trimmed = downloadDir.trim()
    if (trimmed.isNotEmpty() && isSafTreeUri(trimmed)) {
        return DownloadDirPlan(
            mode = DownloadDirMode.SAF_TREE,
            treeUri = trimmed,
            displayPath = decodeSafTreeDisplay(trimmed),
        )
    }
    val ignored = trimmed.isNotEmpty()
    return if (sdkInt >= 29) {
        DownloadDirPlan(
            mode = DownloadDirMode.MEDIA_STORE_DEFAULT,
            displayPath = "Download/$DEFAULT_DOWNLOAD_SUBDIR",
            customRequestedButIgnored = ignored,
        )
    } else {
        DownloadDirPlan(
            mode = DownloadDirMode.APP_PRIVATE_FALLBACK,
            displayPath = "${filesDirPath.trimEnd('/')}/downloads",
            customRequestedButIgnored = ignored,
        )
    }
}

/** Decode a SAF tree URI into a readable storage path (`primary:Download/X` -> `Download/X`). */
fun decodeSafTreeDisplay(treeUri: String): String {
    val rawPath = runCatching { URI(treeUri).rawPath }.getOrNull().orEmpty()
    val segments = rawPath.split('/').filter { it.isNotEmpty() }
    val treeIndex = segments.indexOf("tree")
    val rawDocId = if (treeIndex >= 0 && treeIndex + 1 < segments.size) segments[treeIndex + 1] else ""
    val decoded = runCatching { URLDecoder.decode(rawDocId, "UTF-8") }.getOrDefault(rawDocId)
    if (decoded.isEmpty()) return treeUri
    val colon = decoded.indexOf(':')
    val path = if (colon >= 0) decoded.substring(colon + 1) else decoded
    return path.trim('/').ifEmpty { decoded }
}

fun audioMimeForExt(ext: String): String = when (ext.trim().trimStart('.').lowercase(Locale.ROOT)) {
    "mp3" -> "audio/mpeg"
    "flac" -> "audio/flac"
    "m4a", "mp4" -> "audio/mp4"
    "ogg", "oga" -> "audio/ogg"
    "wav" -> "audio/wav"
    "aac" -> "audio/aac"
    "aiff", "aif" -> "audio/aiff"
    "ape" -> "audio/ape"
    else -> "application/octet-stream"
}

/**
 * Allocates unique `stem.ext`, `stem (1).ext`, ... names against both existing
 * target names and names reserved by concurrent in-process downloads.
 */
class UniqueDownloadNameAllocator(
    private val existingNames: () -> Set<String>,
) {
    private val reserved: MutableSet<String> = Collections.synchronizedSet(HashSet())

    @Synchronized
    fun allocate(stem: String, ext: String): String {
        val existing = runCatching { existingNames() }.getOrDefault(emptySet())
        for (index in 0 until 10_000) {
            val name = if (index == 0) "$stem.$ext" else "$stem ($index).$ext"
            if (name !in existing && name !in reserved) {
                reserved.add(name)
                return name
            }
        }
        throw OnlineException("无法分配唯一的下载文件名")
    }

    fun release(name: String) {
        reserved.remove(name)
    }
}
