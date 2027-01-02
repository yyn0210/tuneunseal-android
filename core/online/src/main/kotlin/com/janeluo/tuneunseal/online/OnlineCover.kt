package com.janeluo.tuneunseal.online

import com.janeluo.tuneunseal.library.CoverEmbedder
import com.janeluo.tuneunseal.library.CoverEmbedException
import java.io.File
import java.util.Locale

/** Maximum accepted cover image size. */
const val COVER_MAX_BYTES: Long = 8L * 1024L * 1024L

/** Default connect timeout for cover downloads. */
const val COVER_CONNECT_TIMEOUT_MS: Long = 5_000L

/** Default total timeout for cover downloads. */
const val COVER_TOTAL_TIMEOUT_MS: Long = 8_000L

/** Smallest accepted image payload. */
private const val COVER_MIN_BYTES: Int = 12

/** Image formats accepted for embedded cover art. */
enum class CoverFormat(val mime: String) {
    JPEG("image/jpeg"),
    PNG("image/png"),
    GIF("image/gif"),
    WEBP("image/webp");

    companion object {
        /** Detect the image format from magic bytes only; never trust headers. */
        fun fromMagic(bytes: ByteArray): CoverFormat? {
            if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte()
            ) {
                return JPEG
            }
            if (bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
                bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte() &&
                bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
                bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()
            ) {
                return PNG
            }
            if (bytes.size >= 6) {
                val head = String(bytes, 0, 6, Charsets.ISO_8859_1)
                if (head == "GIF87a" || head == "GIF89a") return GIF
            }
            if (bytes.size >= 12 &&
                String(bytes, 0, 4, Charsets.ISO_8859_1) == "RIFF" &&
                String(bytes, 8, 4, Charsets.ISO_8859_1) == "WEBP"
            ) {
                return WEBP
            }
            return null
        }
    }
}

/** A validated cover image ready to embed into audio tags. */
data class CoverImage(val bytes: ByteArray, val format: CoverFormat) {
    val mime: String get() = format.mime

    override fun equals(other: Any?): Boolean =
        other is CoverImage && format == other.format && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = 31 * format.hashCode() + bytes.contentHashCode()

    companion object {
        /** Validate image bytes by size and magic-byte format detection. */
        fun validate(bytes: ByteArray): CoverImage {
            if (bytes.size < COVER_MIN_BYTES) {
                throw OnlineException("封面图片无效：内容过短")
            }
            val format = CoverFormat.fromMagic(bytes)
                ?: throw OnlineException("封面图片无效：不是受支持的图片格式")
            return CoverImage(bytes, format)
        }
    }
}

private fun isAcceptableCoverContentType(contentType: String): Boolean {
    val mime = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
    return mime.isEmpty() ||
        mime == "application/octet-stream" ||
        (mime.startsWith("image/") && mime != "image/svg+xml")
}

/**
 * Fetch and validate a remote cover image with bounded time and size
 * (desktop `cover.rs::fetch_cover_with_options`).
 */
fun fetchCover(
    url: String,
    connectTimeoutMs: Long,
    totalTimeoutMs: Long,
    allowPrivateNetwork: Boolean,
    httpClient: GuardedHttpClient,
): CoverImage {
    val trimmed = url.trim()
    if (!isValidHttpUrl(trimmed)) {
        throw OnlineException("封面地址不是有效的 http/https URL")
    }
    val response = try {
        httpClient.get(
            trimmed,
            emptyMap(),
            GuardedGetOptions(
                connectTimeoutMs = connectTimeoutMs,
                totalTimeoutMs = totalTimeoutMs,
                allowPrivateNetwork = allowPrivateNetwork,
            ),
        )
    } catch (e: OnlineException) {
        if (e.message == "请求超时") throw OnlineException("下载封面超时")
        throw e
    }
    return response.use { resp ->
        if (!resp.isSuccessful) {
            throw OnlineException("下载封面失败：HTTP ${resp.status}")
        }
        val declared = resp.contentLength
        if (declared != null && declared > COVER_MAX_BYTES) {
            throw OnlineException("封面图片超过大小上限（$COVER_MAX_BYTES 字节）")
        }
        resp.contentType?.let { contentType ->
            if (!isAcceptableCoverContentType(contentType)) {
                val mime = contentType.substringBefore(';').trim()
                throw OnlineException("下载封面失败：服务器返回的不是图片（Content-Type: $mime）")
            }
        }
        val bytes = try {
            readLimited(resp, COVER_MAX_BYTES)
        } catch (e: OnlineException) {
            val message = e.message ?: ""
            when {
                message.contains("大小上限") ->
                    throw OnlineException("封面图片超过大小上限（$COVER_MAX_BYTES 字节）")
                message == "请求超时" -> throw OnlineException("下载封面超时")
                message.startsWith("读取响应失败") ->
                    throw OnlineException("下载封面失败：$message")
                else -> throw e
            }
        }
        CoverImage.validate(bytes)
    }
}

/**
 * Embed [cover] as the front cover picture in [path] via the self-contained
 * tag writer (desktop `cover.rs::embed_cover_in_file` parity). Any failure
 * leaves the original file untouched.
 */
fun embedCoverInFile(path: File, ext: String, cover: CoverImage) {
    try {
        CoverEmbedder.embedCoverInFile(path, ext, cover.bytes, cover.mime)
    } catch (e: CoverEmbedException) {
        throw OnlineException(e.message ?: "写入封面失败")
    }
}
