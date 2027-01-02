package com.janeluo.tuneunseal.online

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

// ---------------------------------------------------------------------------
// Filename sanitising (desktop `download.rs` parity)
// ---------------------------------------------------------------------------

/** Maximum number of characters kept in the sanitized filename stem. */
const val MAX_FILENAME_STEM_CHARS: Int = 120

/** Maximum UTF-8 bytes kept in the sanitized filename stem. */
const val MAX_FILENAME_STEM_BYTES: Int = 200

private const val TEMP_PREFIX = ".tuneunseal-"
private const val TEMP_SUFFIX = ".part"

private fun trimFilenameEdges(text: String): String {
    var start = 0
    var end = text.length
    while (start < end && (text[start] == '.' || isFilenameTrimWhitespace(text[start]))) start++
    while (end > start && (text[end - 1] == '.' || isFilenameTrimWhitespace(text[end - 1]))) end--
    return text.substring(start, end)
}

private fun isFilenameTrimWhitespace(ch: Char): Boolean = ch.isWhitespace() || ch == '\u3000'

private fun isFilenameControl(ch: Char): Boolean =
    Character.isISOControl(ch)

private fun sanitizeComponent(text: String): String {
    val out = StringBuilder(text.length)
    var pendingSpace = false
    for (ch in text) {
        if (isFilenameControl(ch) || ch == '\\' || ch == '/' || ch == ':' || ch == '*' ||
            ch == '?' || ch == '"' || ch == '<' || ch == '>' || ch == '|'
        ) {
            pendingSpace = out.isNotEmpty()
            continue
        }
        if (ch.isWhitespace() || ch == '\u3000') {
            pendingSpace = out.isNotEmpty()
            continue
        }
        if (pendingSpace) {
            out.append(' ')
            pendingSpace = false
        }
        out.append(ch)
    }
    return trimFilenameEdges(out.toString())
}

private fun isWindowsReservedName(stem: String): Boolean {
    val base = OnlineContract.rustTrim(stem.substringBefore('.')).uppercase(Locale.ROOT)
    if (base == "CON" || base == "PRN" || base == "AUX" || base == "NUL") return true
    if (base.length == 4 && base[3] in '1'..'9') {
        val prefix = base.substring(0, 3)
        return prefix == "COM" || prefix == "LPT"
    }
    return false
}

private fun truncateStem(stem: String): String {
    val out = StringBuilder()
    var count = 0
    var byteLength = 0
    var index = 0
    while (index < stem.length) {
        if (count >= MAX_FILENAME_STEM_CHARS) break
        val cp = stem.codePointAt(index)
        val chars = Character.charCount(cp)
        val chunk = stem.substring(index, index + chars)
        val chunkBytes = chunk.toByteArray(Charsets.UTF_8).size
        if (byteLength + chunkBytes > MAX_FILENAME_STEM_BYTES) break
        out.append(chunk)
        byteLength += chunkBytes
        count += 1
        index += chars
    }
    return trimFilenameEdges(out.toString())
}

private fun finalizeStem(raw: String): String {
    var stem = truncateStem(sanitizeComponent(raw))
    if (stem.isEmpty()) return ""
    if (isWindowsReservedName(stem)) {
        stem = truncateStem("_$stem")
    }
    return stem
}

/**
 * Build the sanitized filename stem `<title> - <artist>` (or `<title>` when
 * artist is empty). Falls back to `<source_id>-<id>` when both are empty and
 * guards against illegal characters, control chars, Windows reserved names,
 * leading/trailing spaces and dots, and excessive length.
 */
fun sanitizeFileStem(title: String, artist: String, sourceId: String, id: String): String {
    val safeTitle = finalizeStem(sanitizeComponent(title))
    val safeArtist = finalizeStem(sanitizeComponent(artist))
    val raw = when {
        safeTitle.isNotEmpty() && safeArtist.isNotEmpty() -> "$safeTitle - $safeArtist"
        safeTitle.isNotEmpty() -> safeTitle
        safeArtist.isNotEmpty() -> safeArtist
        else -> "$sourceId-$id"
    }
    val stem = finalizeStem(raw)
    if (stem.isNotEmpty()) return stem
    val fallback = finalizeStem("$sourceId-$id")
    return fallback.ifEmpty { "tuneunseal-track" }
}

/** Full filename for a track given the resolved audio extension. */
fun downloadFileName(track: OnlineTrack, ext: String): String =
    "${sanitizeFileStem(track.title, track.artist, track.sourceId, track.id)}.$ext"

// ---------------------------------------------------------------------------
// Extension inference
// ---------------------------------------------------------------------------

fun normalizeAudioExt(ext: String): String? =
    when (ext.trim().trimStart('.').lowercase(Locale.ROOT)) {
        "mp3" -> "mp3"
        "flac" -> "flac"
        "m4a", "mp4" -> "m4a"
        "ogg", "oga" -> "ogg"
        "wav" -> "wav"
        "ape" -> "ape"
        "aac" -> "aac"
        "aiff", "aif" -> "aiff"
        else -> null
    }

/** Map a `Content-Type` header to a known audio extension, if it describes audio. */
fun extFromContentType(contentType: String): String? {
    val mime = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
    return when (mime) {
        "audio/mpeg", "audio/mp3", "audio/mpeg3", "audio/x-mpeg", "audio/x-mp3" -> "mp3"
        "audio/flac", "audio/x-flac" -> "flac"
        "audio/ogg", "application/ogg", "audio/vorbis" -> "ogg"
        "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave" -> "wav"
        "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
        "audio/aac", "audio/x-aac", "audio/aacp" -> "aac"
        "audio/aiff", "audio/x-aiff" -> "aiff"
        "audio/ape", "audio/x-ape" -> "ape"
        else -> null
    }
}

fun isNonAudioContentType(contentType: String): Boolean {
    val mime = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
    return mime.startsWith("text/") ||
        mime.startsWith("image/") ||
        mime == "application/json" ||
        mime == "application/xml" ||
        mime == "application/javascript"
}

/**
 * Resolve the final extension: content type / actual link first, then
 * `track.format`; returns `null` when nothing usable is known.
 */
fun resolveDownloadExtension(
    finalUrl: String,
    originalUrl: String,
    contentType: String?,
    trackFormat: String,
): String? {
    if (contentType != null) {
        extFromContentType(contentType)?.let { return it }
    }
    extFromUrl(finalUrl)?.let { return it }
    extFromUrl(originalUrl)?.let { return it }
    normalizeAudioExt(trackFormat)?.let { return it }
    return null
}

// ---------------------------------------------------------------------------
// Hash / temp tokens
// ---------------------------------------------------------------------------

/** 64-bit FNV-1a over the UTF-8 bytes of each part with a 0xff separator. */
fun fnv1a64Hex(vararg parts: String): String {
    var hash = 0xcbf29ce484222325UL
    for (part in parts) {
        for (byte in part.toByteArray(Charsets.UTF_8)) {
            hash = hash xor (byte.toUByte().toULong())
            hash *= 0x100000001b3UL
        }
        hash = hash xor 0xffUL
        hash *= 0x100000001b3UL
    }
    return hash.toString(16).padStart(16, '0')
}

private val tempSeq = AtomicLong(0)
private val processTag: String by lazy {
    fnv1a64Hex(System.nanoTime().toString(), java.util.UUID.randomUUID().toString())
}

internal fun nextTempToken(): String = fnv1a64Hex(
    processTag,
    tempSeq.getAndIncrement().toString(),
    System.currentTimeMillis().toString(),
)

// ---------------------------------------------------------------------------
// Download destination abstraction
// ---------------------------------------------------------------------------

/** One published download (display name and destination-specific location). */
data class PublishedDownload(val fileName: String, val location: String)

/**
 * Destination for a downloaded online track. Filesystem and MediaStore/SAF
 * implementations live in the app layer or [FileDownloadDirectory].
 */
interface DownloadDirectory {
    /** Human-readable directory/collection label used in error messages. */
    val displayName: String

    /** Ensure the destination exists; throws an already formatted error. */
    fun ensureReady()

    /** Create a fresh temporary `.part` file for the download. */
    fun createTempFile(): File

    /** Publish [tempFile] under a unique non-overwriting name. */
    fun publish(tempFile: File, stem: String, ext: String): PublishedDownload

    /** Best-effort cleanup of an unpublished temp file. */
    fun cleanupTemp(tempFile: File) {
        try {
            tempFile.delete()
        } catch (_: Exception) {
        }
    }
}

// ---------------------------------------------------------------------------
// Filesystem destination (API 28 fallback / tests / custom absolute path)
// ---------------------------------------------------------------------------

/** Global set of reserved target paths shared across concurrent downloads. */
private val reservedPaths: MutableSet<String> = Collections.synchronizedSet(HashSet())

private class PathReservation(val path: File) {
    fun release() {
        reservedPaths.remove(key(path))
    }

    private fun key(file: File): String = file.absolutePath
}

private fun reserveUniquePath(dir: File, stem: String, ext: String): PathReservation {
    for (index in 0 until 10_000) {
        val name = if (index == 0) "$stem.$ext" else "$stem ($index).$ext"
        val candidate = File(dir, name)
        val key = candidate.absolutePath
        synchronized(reservedPaths) {
            if (candidate.exists() || reservedPaths.contains(key)) {
                // continue with next index
            } else {
                reservedPaths.add(key)
                return PathReservation(candidate)
            }
        }
    }
    throw OnlineException("无法分配唯一的下载文件名")
}

/**
 * Atomically publish [from] under [to] only when [to] does not already exist.
 * A hard link is attempted first; filesystems without hard-link support fall
 * back to exclusive create + copy. Returns whether the temp source was removed.
 */
internal fun publishNoOverwrite(from: File, to: File): Boolean {
    try {
        Files.createLink(to.toPath(), from.toPath())
    } catch (e: FileAlreadyExistsException) {
        throw e
    } catch (e: Exception) {
        return publishViaExclusiveCreate(from, to)
    }
    return try {
        from.delete()
    } catch (_: Exception) {
        false
    }
}

internal fun publishViaExclusiveCreate(from: File, to: File): Boolean {
    val out = try {
        Files.newOutputStream(
            to.toPath(),
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE,
        )
    } catch (e: FileAlreadyExistsException) {
        throw e
    }
    var failed = false
    try {
        from.inputStream().use { input ->
            out.use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
        }
    } catch (e: Exception) {
        failed = true
        throw e
    } finally {
        if (failed) {
            try {
                Files.deleteIfExists(to.toPath())
            } catch (_: Exception) {
            }
        }
    }
    return try {
        from.delete()
    } catch (_: Exception) {
        false
    }
}

/** Filesystem download target (desktop `download_online_track` destination). */
class FileDownloadDirectory(private val dir: File?) : DownloadDirectory {

    constructor(path: String?) : this(
        path?.takeIf { it.isNotEmpty() }?.let { File(it) },
    )

    private val pathText: String = dir?.path ?: ""

    override val displayName: String get() = pathText

    override fun ensureReady() {
        val target = dir
        if (target == null || pathText.isEmpty()) {
            throw OnlineException("下载目录不能为空")
        }
        if (target.exists()) {
            if (!target.isDirectory) {
                throw OnlineException("无法创建下载目录（${target.path}）：目标不是目录")
            }
            return
        }
        val ok = try {
            target.mkdirs() || target.isDirectory
        } catch (e: Exception) {
            throw OnlineException("无法创建下载目录（${target.path}）：${e.message ?: e.javaClass.simpleName}")
        }
        if (!ok) {
            throw OnlineException("无法创建下载目录（${target.path}）：创建目录失败")
        }
    }

    override fun createTempFile(): File {
        val target = dir ?: throw OnlineException("下载目录不能为空")
        for (attempt in 0 until 128) {
            val token = nextTempToken()
            val file = File(target, "$TEMP_PREFIX$token$TEMP_SUFFIX")
            try {
                if (file.createNewFile()) return file
            } catch (e: Exception) {
                throw OnlineException(
                    "无法在下载目录创建临时文件（${target.path}）：${e.message ?: e.javaClass.simpleName}",
                )
            }
        }
        throw OnlineException("无法在下载目录创建临时文件（${target.path}）：无法分配唯一临时文件名")
    }

    override fun publish(tempFile: File, stem: String, ext: String): PublishedDownload {
        val target = dir ?: throw OnlineException("下载目录不能为空")
        var lastErr: String? = null
        var attempt = 0
        while (attempt < 8) {
            val reservation = reserveUniquePath(target, stem, ext)
            val finalFile = reservation.path
            try {
                publishNoOverwrite(tempFile, finalFile)
                return PublishedDownload(finalFile.name, finalFile.path)
            } catch (e: Exception) {
                val targetExists = finalFile.exists()
                lastErr = e.message ?: e.javaClass.simpleName
                reservation.release()
                if (!targetExists || attempt == 7) break
            }
            attempt += 1
        }
        throw OnlineException("保存下载文件失败：${lastErr ?: "目标文件已存在"}")
    }
}
