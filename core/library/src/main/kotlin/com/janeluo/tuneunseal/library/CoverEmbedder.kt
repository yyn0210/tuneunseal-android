package com.janeluo.tuneunseal.library

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** User-facing cover embedding failure (desktop `cover.rs` message parity). */
class CoverEmbedException(message: String) : Exception(message)

/**
 * Album cover embedding into audio files (M5 online downloads).
 *
 * Mirrors desktop `cover.rs::embed_cover_in_file`: the file is edited on a
 * temporary copy in the same directory, re-read for verification, and only
 * then replaced. Any failure removes the temporary file and leaves the
 * original bytes untouched.
 */
object CoverEmbedder {
    private val seq = AtomicLong(0)

    fun embedCoverInFile(path: File, ext: String, coverBytes: ByteArray, coverMime: String) {
        if (!path.isFile) {
            throw CoverEmbedException("音频文件不存在：${path.path}")
        }
        val parent = path.parentFile ?: File(".")
        val normalizedExt = ext.trim().trimStart('.').lowercase(Locale.ROOT).let {
            if (it.isEmpty()) "audio" else it
        }
        val token = seq.getAndIncrement()
        val tmp = File(parent, ".tuneunseal-cover-${System.nanoTime()}-${System.currentTimeMillis()}-$token.$normalizedExt")
        try {
            try {
                Files.copy(path.toPath(), tmp.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (e: Exception) {
                throw CoverEmbedException("准备封面嵌入副本失败：${e.message ?: e.javaClass.simpleName}")
            }
            val original = try {
                tmp.readBytes()
            } catch (e: Exception) {
                throw CoverEmbedException("读取音频标签失败：${e.message ?: e.javaClass.simpleName}")
            }
            val cover = TagWriter.CoverData(coverBytes, coverMime)
            val written = translate {
                TagWriter.applyCover(original, normalizedExt, cover)
            }
            try {
                tmp.writeBytes(written)
            } catch (e: Exception) {
                throw CoverEmbedException("写入封面失败：${e.message ?: e.javaClass.simpleName}")
            }
            // Re-read the written copy from disk to confirm the picture survived.
            val checkBytes = try {
                tmp.readBytes()
            } catch (e: Exception) {
                throw CoverEmbedException("读取音频标签失败：${e.message ?: e.javaClass.simpleName}")
            }
            translate { TagWriter.verifyCover(checkBytes, normalizedExt, cover) }
            try {
                Files.move(tmp.toPath(), path.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (e: Exception) {
                tmp.delete()
                throw CoverEmbedException("替换音频文件失败：${e.message ?: e.javaClass.simpleName}")
            }
        } catch (e: CoverEmbedException) {
            tmp.delete()
            throw e
        } catch (e: Exception) {
            tmp.delete()
            throw CoverEmbedException(e.message ?: "写入封面失败")
        }
    }

    private inline fun <T> translate(block: () -> T): T = try {
        block()
    } catch (e: TagWriteException) {
        throw CoverEmbedException(e.message ?: "写入封面失败")
    }
}
