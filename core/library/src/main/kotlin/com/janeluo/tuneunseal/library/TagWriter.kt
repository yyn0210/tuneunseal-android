package com.janeluo.tuneunseal.library

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/** Internal writer failure carrying a user-facing Chinese message. */
internal class TagWriteException(message: String) : Exception(message)

/**
 * Byte-level tag rewrite for the containers supported by the reader.
 *
 * The writer replaces only the metadata section of a copy of the file bytes;
 * audio payload bytes are preserved. After [apply] the caller re-reads the
 * produced bytes with [TagReader] via [verify] before the SAF swap, matching
 * desktop `tags.rs::apply_to_file`.
 *
 * Supported write containers: MP3 (ID3v2.3), FLAC (Vorbis Comment), WAV
 * (embedded ID3 chunk), MP4/M4A (`ilst`) and Ogg Vorbis/Opus (comment packet).
 * AIFF/AAC/ALAC are read-only in M1-B and rejected with
 * `该音频格式不支持写入标签`.
 */
internal object TagWriter {

    private val WRITABLE_EXTENSIONS = setOf("mp3", "flac", "wav", "m4a", "mp4", "ogg", "oga")

    fun isWritableExtension(ext: String): Boolean =
        ext.lowercase(Locale.ROOT).trimStart('.') in WRITABLE_EXTENSIONS

    /** A validated cover image to embed (desktop `CoverImage`). */
    internal data class CoverData(val bytes: ByteArray, val mime: String)

    fun apply(bytes: ByteArray, ext: String, edit: TrackTagEdit): ByteArray {
        val normalized = ext.lowercase(Locale.ROOT).trimStart('.')
        return when (normalized) {
            "mp3" -> applyMp3(bytes, edit)
            "flac" -> applyFlac(bytes, edit)
            "wav" -> applyWav(bytes, edit)
            "m4a", "mp4" -> applyMp4(bytes, edit)
            "ogg", "oga" -> applyOgg(bytes, edit)
            else -> throw TagWriteException("该音频格式不支持写入标签")
        }
    }

    /**
     * Replace the front-cover picture in [bytes] for M5 online downloads
     * (desktop `cover.rs::embed_cover_in_file` parity). Text tags are preserved.
     */
    fun applyCover(bytes: ByteArray, ext: String, cover: CoverData): ByteArray {
        val normalized = ext.lowercase(Locale.ROOT).trimStart('.')
        if (normalized !in WRITABLE_EXTENSIONS) {
            throw TagWriteException("该音频格式不支持写入封面")
        }
        val parsed = TagReader.read(bytes, normalized)
            ?: throw TagWriteException("读取音频标签失败：无法识别音频容器")
        val edit = TrackTagEdit(
            title = parsed.title ?: "",
            artist = parsed.artist ?: "",
            album = parsed.album ?: "",
            lyrics = parsed.lyrics ?: "",
        )
        return when (normalized) {
            "mp3" -> applyMp3(bytes, edit, cover)
            "flac" -> applyFlac(bytes, edit, cover)
            "wav" -> applyWav(bytes, edit, cover)
            "m4a", "mp4" -> applyMp4(bytes, edit, cover)
            "ogg", "oga" -> applyOgg(bytes, edit, cover)
            else -> throw TagWriteException("该音频格式不支持写入封面")
        }
    }

    /** Re-read written bytes and confirm exactly one matching cover picture. */
    fun verifyCover(bytes: ByteArray, ext: String, cover: CoverData) {
        val parsed = TagReader.read(bytes, ext)
            ?: throw TagWriteException("校验封面失败：未找到音频标签")
        val got = parsed.coverBytes
            ?: throw TagWriteException("校验封面失败：未找到已嵌入的封面")
        if (!got.contentEquals(cover.bytes)) {
            throw TagWriteException("校验封面失败：嵌入的封面数据不一致")
        }
    }

    /** Re-read the written bytes and compare all four editable fields. */
    fun verify(bytes: ByteArray, ext: String, edit: TrackTagEdit) {
        val parsed = TagReader.read(bytes, ext)
            ?: throw TagWriteException("校验音频标签失败：未找到标签")
        if ((parsed.title ?: "") != edit.title) {
            throw TagWriteException("校验音频标签失败：标题未正确写入")
        }
        if ((parsed.artist ?: "") != edit.artist) {
            throw TagWriteException("校验音频标签失败：歌手未正确写入")
        }
        if ((parsed.album ?: "") != edit.album) {
            throw TagWriteException("校验音频标签失败：专辑未正确写入")
        }
        if ((parsed.lyrics ?: "") != edit.lyrics) {
            throw TagWriteException("校验音频标签失败：歌词未正确写入")
        }
    }

    // -----------------------------------------------------------------------
    // MP3
    // -----------------------------------------------------------------------

    private fun applyMp3(bytes: ByteArray, edit: TrackTagEdit, coverOverride: CoverData? = null): ByteArray {
        val oldTagLen = Id3.tagLength(bytes)
        val audioStart = if (oldTagLen > 0) minOf(oldTagLen, bytes.size) else 0
        if (oldTagLen == 0 && !hasMpegFrame(bytes, 0)) {
            throw TagWriteException("读取音频标签失败：无法识别音频容器")
        }
        val oldFields = if (oldTagLen > 0) Id3.parseV2(bytes, 0) else null
        val preserved = if (oldTagLen > 0) {
            Id3.preservedFrames(bytes, 0, minOf(oldTagLen, bytes.size))
        } else {
            emptyList()
        }
        val tag = Id3.buildV23(
            edit,
            coverOverride?.bytes ?: oldFields?.coverBytes,
            coverOverride?.mime ?: oldFields?.coverMime,
            preserved,
        )
        val audio = if (audioStart < bytes.size) bytes.copyOfRange(audioStart, bytes.size) else ByteArray(0)
        val out = ByteArray(tag.size + audio.size)
        System.arraycopy(tag, 0, out, 0, tag.size)
        System.arraycopy(audio, 0, out, tag.size, audio.size)
        return out
    }

    private fun hasMpegFrame(bytes: ByteArray, start: Int): Boolean {
        val limit = minOf(bytes.size - 4, start + 4096)
        var i = start
        while (i <= limit) {
            if (bytes.u8(i) == 0xFF && (bytes.u8(i + 1) and 0xE0) == 0xE0) {
                val vBits = (bytes.u8(i + 1) shr 3) and 0x03
                val lBits = (bytes.u8(i + 1) shr 1) and 0x03
                val brIndex = (bytes.u8(i + 2) shr 4) and 0x0F
                val srIndex = (bytes.u8(i + 2) shr 2) and 0x03
                if (vBits != 1 && lBits != 0 && brIndex in 1..14 && srIndex != 3) return true
            }
            i += 1
        }
        return false
    }

    // -----------------------------------------------------------------------
    // Shared Vorbis Comment helpers (FLAC block + Ogg packet)
    // -----------------------------------------------------------------------

    private val MANAGED_COMMENT_KEYS = setOf("TITLE", "ARTIST", "ALBUM", "LYRICS", "UNSYNCEDLYRICS")

    private data class VorbisComment(
        val vendor: String,
        val entries: List<String>,
    )

    private fun parseVorbisCommentBlock(bytes: ByteArray, start: Int, end: Int): VorbisComment? {
        var pos = start
        if (pos + 4 > end) return null
        val vendorLen = bytes.u32le(pos)
        if (vendorLen < 0 || vendorLen > end - pos - 4) return null
        pos += 4
        val vendor = String(bytes, pos, vendorLen.toInt(), StandardCharsets.UTF_8)
        pos += vendorLen.toInt()
        if (pos + 4 > end) return null
        val count = bytes.u32le(pos)
        if (count < 0 || count > 200_000) return null
        pos += 4
        val entries = ArrayList<String>()
        for (i in 0 until count.toInt()) {
            if (pos + 4 > end) break
            val len = bytes.u32le(pos)
            pos += 4
            if (len < 0 || len > end - pos) break
            entries.add(String(bytes, pos, len.toInt(), StandardCharsets.UTF_8))
            pos += len.toInt()
        }
        return VorbisComment(vendor, entries)
    }

    private fun rebuildCommentEntries(
        existing: List<String>,
        edit: TrackTagEdit,
        cover: CoverData? = null,
    ): List<String> {
        val kept = existing.filter { entry ->
            val eq = entry.indexOf('=')
            if (eq <= 0) return@filter false
            val key = entry.substring(0, eq).uppercase(Locale.ROOT)
            if (key in MANAGED_COMMENT_KEYS) return@filter false
            if (cover != null && key == "METADATA_BLOCK_PICTURE") return@filter false
            true
        }
        val out = ArrayList<String>(kept.size + 5)
        out.addAll(kept)
        out.add("TITLE=${edit.title}")
        if (edit.artist.isNotEmpty()) out.add("ARTIST=${edit.artist}")
        if (edit.album.isNotEmpty()) out.add("ALBUM=${edit.album}")
        if (edit.lyrics.isNotEmpty()) out.add("LYRICS=${edit.lyrics}")
        if (cover != null) {
            val picture = encodeFlacPictureBlock(cover)
            out.add("METADATA_BLOCK_PICTURE=" + java.util.Base64.getEncoder().encodeToString(picture))
        }
        return out
    }

    /** FLAC PICTURE block body (also base64-encoded for Ogg METADATA_BLOCK_PICTURE). */
    private fun encodeFlacPictureBlock(cover: CoverData): ByteArray {
        val out = ByteArrayOutputStream()
        writeU32be(out, 3L) // front cover
        val mime = cover.mime.toByteArray(StandardCharsets.ISO_8859_1)
        writeU32be(out, mime.size.toLong())
        out.write(mime)
        writeU32be(out, 0L) // empty description
        writeU32be(out, 0L) // width
        writeU32be(out, 0L) // height
        writeU32be(out, 0L) // depth
        writeU32be(out, 0L) // colors
        writeU32be(out, cover.bytes.size.toLong())
        out.write(cover.bytes)
        return out.toByteArray()
    }

    private fun writeU32be(out: ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }

    private fun encodeVorbisCommentBlock(vendor: String, entries: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        val vendorBytes = vendor.toByteArray(StandardCharsets.UTF_8)
        writeU32le(out, vendorBytes.size)
        out.write(vendorBytes)
        writeU32le(out, entries.size)
        for (entry in entries) {
            val data = entry.toByteArray(StandardCharsets.UTF_8)
            writeU32le(out, data.size)
            out.write(data)
        }
        return out.toByteArray()
    }

    // -----------------------------------------------------------------------
    // FLAC
    // -----------------------------------------------------------------------

    private fun applyFlac(bytes: ByteArray, edit: TrackTagEdit, coverOverride: CoverData? = null): ByteArray {
        var flacPos = 0
        val id3Len = Id3.tagLength(bytes)
        if (id3Len > 0) flacPos = minOf(id3Len, bytes.size)
        if (flacPos + 4 > bytes.size || bytes.ascii(flacPos, 4) != "fLaC") {
            throw TagWriteException("读取音频标签失败：无法识别音频容器")
        }
        val blocks = ArrayList<Pair<Int, ByteArray>>()
        var pos = flacPos + 4
        var sawStreamInfo = false
        var ended = false
        while (pos + 4 <= bytes.size) {
            val header = bytes.u8(pos)
            val last = header and 0x80 != 0
            val type = header and 0x7F
            val length = bytes.u24be(pos + 1)
            val bodyStart = pos + 4
            val bodyEnd = bodyStart + length
            if (length < 0 || bodyEnd > bytes.size) {
                throw TagWriteException("读取音频标签失败：FLAC 元数据块损坏")
            }
            if (type == 0) sawStreamInfo = true
            if (coverOverride != null && type == 6) {
                // replaced below
            } else if (type != 4) {
                blocks.add(type to bytes.copyOfRange(bodyStart, bodyEnd))
            }
            pos = bodyEnd
            if (last) {
                ended = true
                break
            }
        }
        if (!sawStreamInfo || !ended) {
            throw TagWriteException("读取音频标签失败：FLAC 元数据块损坏")
        }
        val audio = bytes.copyOfRange(pos, bytes.size)
        // Recover the previous comment block's vendor/entries from the raw
        // file so unrelated tags (e.g. DATE/TRACKNUMBER/METADATA_BLOCK_PICTURE)
        // survive the edit.
        var oldComment: VorbisComment? = null
        run {
            var p = flacPos + 4
            while (p + 4 <= bytes.size) {
                val header = bytes.u8(p)
                val type = header and 0x7F
                val length = bytes.u24be(p + 1)
                val bodyStart = p + 4
                val bodyEnd = bodyStart + length
                if (type == 4) oldComment = parseVorbisCommentBlock(bytes, bodyStart, bodyEnd)
                p = bodyEnd
                if (header and 0x80 != 0) break
            }
        }
        val vendor = oldComment?.vendor?.ifEmpty { null } ?: "TuneUnseal"
        val entries = rebuildCommentEntries(oldComment?.entries ?: emptyList(), edit, coverOverride)
        val commentBytes = encodeVorbisCommentBlock(vendor, entries)
        blocks.add(4 to commentBytes)
        if (coverOverride != null) blocks.add(6 to encodeFlacPictureBlock(coverOverride))

        val out = ByteArrayOutputStream()
        if (flacPos > 0) out.write(bytes, 0, flacPos)
        out.write("fLaC".toByteArray(StandardCharsets.ISO_8859_1))
        for ((index, block) in blocks.withIndex()) {
            val (type, body) = block
            val lastFlag = if (index == blocks.lastIndex) 0x80 else 0
            out.write(lastFlag or (type and 0x7F))
            out.write((body.size shr 16) and 0xFF)
            out.write((body.size shr 8) and 0xFF)
            out.write(body.size and 0xFF)
            out.write(body)
        }
        out.write(audio)
        return out.toByteArray()
    }

    // -----------------------------------------------------------------------
    // WAV
    // -----------------------------------------------------------------------

    private fun applyWav(bytes: ByteArray, edit: TrackTagEdit, coverOverride: CoverData? = null): ByteArray {
        if (bytes.size < 12 || bytes.ascii(0, 4) != "RIFF" || bytes.ascii(8, 4) != "WAVE") {
            throw TagWriteException("读取音频标签失败：无法识别音频容器")
        }
        val chunks = ArrayList<Pair<String, ByteArray>>()
        var oldCover: ByteArray? = null
        var oldCoverMime: String? = null
        val preservedFrames = ArrayList<ByteArray>()
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = bytes.ascii(pos, 4)
            val size = bytes.u32le(pos + 4)
            val dataStart = pos + 8
            val dataEnd = dataStart.toLong() + size
            if (size < 0 || dataEnd > bytes.size) {
                throw TagWriteException("读取音频标签失败：WAV 数据块损坏")
            }
            val data = bytes.copyOfRange(dataStart, dataEnd.toInt())
            if (id == "id3 " || id == "ID3 ") {
                if (data.size >= 10 && data.ascii(0, 3) == "ID3") {
                    val parsed = Id3.parseV2(data, 0)
                    if (parsed?.coverBytes != null) {
                        oldCover = parsed.coverBytes
                        oldCoverMime = parsed.coverMime
                    }
                    preservedFrames.addAll(Id3.preservedFrames(data, 0, data.size))
                }
            } else {
                chunks.add(id to data)
            }
            val next = dataEnd + (size and 1L)
            if (next <= pos || next > bytes.size) break
            pos = next.toInt()
        }
        chunks.add(
            "id3 " to Id3.buildV23(
                edit,
                coverOverride?.bytes ?: oldCover,
                coverOverride?.mime ?: oldCoverMime,
                preservedFrames,
            ),
        )

        val body = ByteArrayOutputStream()
        for ((id, data) in chunks) {
            body.write(id.toByteArray(StandardCharsets.ISO_8859_1))
            writeU32le(body, data.size)
            body.write(data)
            if (data.size and 1 == 1) body.write(0)
        }
        val bodyBytes = body.toByteArray()
        val out = ByteArrayOutputStream(12 + bodyBytes.size)
        out.write("RIFF".toByteArray(StandardCharsets.ISO_8859_1))
        writeU32le(out, 4 + bodyBytes.size)
        out.write("WAVE".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(bodyBytes)
        return out.toByteArray()
    }

    // -----------------------------------------------------------------------
    // MP4 / M4A
    // -----------------------------------------------------------------------

    private class RawBox(val type: String, val bytes: ByteArray)

    private fun readRawBoxes(bytes: ByteArray, start: Int, end: Int): List<RawBox> {
        val out = ArrayList<RawBox>()
        var pos = start
        while (pos + 8 <= end) {
            var size = bytes.u32be(pos)
            val type = bytes.ascii(pos + 4, 4)
            var header = 8
            if (size == 1L) {
                if (pos.toLong() + 16L > end.toLong()) break
                size = bytes.u64be(pos + 8)
                header = 16
            } else if (size == 0L) {
                size = end.toLong() - pos.toLong()
            }
            val remaining = end.toLong() - pos.toLong()
            if (size < header || remaining < 0 || size > remaining) break
            val boxEnd = (pos.toLong() + size).toInt()
            out.add(RawBox(type, bytes.copyOfRange(pos, boxEnd)))
            pos = boxEnd
        }
        return out
    }

    private fun makeBox(type: String, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        val total = payload.size + 8
        out[0] = ((total ushr 24) and 0xFF).toByte()
        out[1] = ((total ushr 16) and 0xFF).toByte()
        out[2] = ((total ushr 8) and 0xFF).toByte()
        out[3] = (total and 0xFF).toByte()
        val typeBytes = type.toByteArray(StandardCharsets.ISO_8859_1)
        System.arraycopy(typeBytes, 0, out, 4, 4)
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    private fun concat(parts: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in parts) out.write(part)
        return out.toByteArray()
    }

    private fun boxPayload(box: RawBox): ByteArray {
        val header = if (box.bytes.u32be(0) == 1L) 16 else 8
        return box.bytes.copyOfRange(header, box.bytes.size)
    }

    private fun makeMp4DataBox(typeIndicator: Int, value: ByteArray): ByteArray {
        val payload = ByteArray(8 + value.size)
        payload[0] = ((typeIndicator ushr 24) and 0xFF).toByte()
        payload[1] = ((typeIndicator ushr 16) and 0xFF).toByte()
        payload[2] = ((typeIndicator ushr 8) and 0xFF).toByte()
        payload[3] = (typeIndicator and 0xFF).toByte()
        System.arraycopy(value, 0, payload, 8, value.size)
        return makeBox("data", payload)
    }

    private fun makeMp4TextItem(key: String, text: String): ByteArray =
        makeBox(key, makeMp4DataBox(1, text.toByteArray(StandardCharsets.UTF_8)))

    private val MANAGED_MP4_ITEMS = setOf("\u00A9nam", "\u00A9ART", "\u00A9alb", "\u00A9lyr", "covr")

    private fun rebuildIlst(
        existing: List<RawBox>,
        edit: TrackTagEdit,
        coverOverride: CoverData? = null,
    ): ByteArray {
        val parts = ArrayList<ByteArray>()
        for (item in existing) {
            if (item.type !in MANAGED_MP4_ITEMS) parts.add(item.bytes)
            else if (item.type == "covr" && coverOverride == null) parts.add(item.bytes)
        }
        parts.add(makeMp4TextItem("\u00A9nam", edit.title))
        if (edit.artist.isNotEmpty()) parts.add(makeMp4TextItem("\u00A9ART", edit.artist))
        if (edit.album.isNotEmpty()) parts.add(makeMp4TextItem("\u00A9alb", edit.album))
        if (edit.lyrics.isNotEmpty()) parts.add(makeMp4TextItem("\u00A9lyr", edit.lyrics))
        if (coverOverride != null) {
            val indicator = if (coverOverride.mime.contains("png", ignoreCase = true)) 14 else 13
            parts.add(makeBox("covr", makeMp4DataBox(indicator, coverOverride.bytes)))
        }
        return makeBox("ilst", concat(parts))
    }

    private fun rebuildMeta(
        existing: RawBox?,
        edit: TrackTagEdit,
        coverOverride: CoverData? = null,
    ): ByteArray {
        val payload = if (existing != null) boxPayload(existing) else ByteArray(0)
        val childStart = if (existing != null && payload.size >= 4) 4 else 0
        var children = if (existing != null) readRawBoxes(payload, childStart, payload.size) else emptyList()
        if (existing != null && children.isEmpty() && childStart == 4) {
            children = readRawBoxes(payload, 0, payload.size)
        }
        val parts = ArrayList<ByteArray>()
        parts.add(byteArrayOf(0, 0, 0, 0))
        var sawHdlr = false
        var sawIlst = false
        for (child in children) {
            when (child.type) {
                "ilst" -> {
                    sawIlst = true
                    val ilstPayload = boxPayload(child)
                    val items = readRawBoxes(ilstPayload, 0, ilstPayload.size)
                    parts.add(rebuildIlst(items, edit, coverOverride))
                }
                "hdlr" -> {
                    sawHdlr = true
                    parts.add(child.bytes)
                }
                else -> parts.add(child.bytes)
            }
        }
        if (!sawHdlr) {
            val hdlrPayload = ByteArray(25)
            // version/flags(4)=0, pre_defined(4)=0, handler_type(4)="mdir",
            // reserved(12)=0, name(1)=0.
            val mdir = "mdir".toByteArray(StandardCharsets.ISO_8859_1)
            System.arraycopy(mdir, 0, hdlrPayload, 8, 4)
            parts.add(makeBox("hdlr", hdlrPayload))
        }
        if (!sawIlst) parts.add(rebuildIlst(emptyList(), edit, coverOverride))
        return makeBox("meta", concat(parts))
    }

    private fun rebuildUdta(
        existing: RawBox?,
        edit: TrackTagEdit,
        coverOverride: CoverData? = null,
    ): ByteArray {
        val children = if (existing != null) {
            readRawBoxes(boxPayload(existing), 0, boxPayload(existing).size)
        } else {
            emptyList()
        }
        val parts = ArrayList<ByteArray>()
        var sawMeta = false
        for (child in children) {
            if (child.type == "meta") {
                sawMeta = true
                parts.add(rebuildMeta(child, edit, coverOverride))
            } else {
                parts.add(child.bytes)
            }
        }
        if (!sawMeta) parts.add(rebuildMeta(null, edit, coverOverride))
        return makeBox("udta", concat(parts))
    }

    private fun applyMp4(bytes: ByteArray, edit: TrackTagEdit, coverOverride: CoverData? = null): ByteArray {
        val top = readRawBoxes(bytes, 0, bytes.size)
        if (top.none { it.type == "moov" }) {
            throw TagWriteException("读取音频标签失败：无法识别音频容器")
        }
        // Locate moov byte range in the original file.
        var moovStart = 0
        var moovEnd = 0
        var mdatStart = -1
        var mdatEnd = -1
        var pos = 0
        while (pos + 8 <= bytes.size) {
            var size = bytes.u32be(pos)
            val type = bytes.ascii(pos + 4, 4)
            var header = 8
            if (size == 1L) {
                if (pos.toLong() + 16L > bytes.size.toLong()) break
                size = bytes.u64be(pos + 8)
                header = 16
            } else if (size == 0L) {
                size = bytes.size.toLong() - pos.toLong()
            }
            val remaining = bytes.size.toLong() - pos.toLong()
            if (size < header || remaining < 0 || size > remaining) break
            val boxEnd = (pos.toLong() + size).toInt()
            if (type == "moov") {
                moovStart = pos
                moovEnd = boxEnd
            } else if (type == "mdat" && mdatStart < 0) {
                mdatStart = pos
                mdatEnd = boxEnd
            }
            pos = boxEnd
        }
        if (moovEnd <= moovStart) throw TagWriteException("读取音频标签失败：无法识别音频容器")

        val moovBox = top.first { it.type == "moov" }
        val moovChildren = readRawBoxes(boxPayload(moovBox), 0, boxPayload(moovBox).size)
        val parts = ArrayList<ByteArray>()
        var sawUdta = false
        var sawMeta = false
        for (child in moovChildren) {
            when (child.type) {
                "udta" -> {
                    sawUdta = true
                    parts.add(rebuildUdta(child, edit, coverOverride))
                }
                "meta" -> {
                    sawMeta = true
                    parts.add(rebuildMeta(child, edit, coverOverride))
                }
                else -> parts.add(child.bytes)
            }
        }
        if (!sawUdta && !sawMeta) {
            parts.add(rebuildUdta(null, edit, coverOverride))
        }
        val newMoov = makeBox("moov", concat(parts))

        val delta = newMoov.size - (moovEnd - moovStart)
        val moovBeforeMdat = mdatStart >= moovEnd
        if (delta != 0 && moovBeforeMdat && mdatStart >= 0) {
            patchChunkOffsets(newMoov, delta.toLong())
        }

        val out = ByteArray(bytes.size + delta)
        System.arraycopy(bytes, 0, out, 0, moovStart)
        System.arraycopy(newMoov, 0, out, moovStart, newMoov.size)
        System.arraycopy(bytes, moovEnd, out, moovEnd + delta, bytes.size - moovEnd)
        return out
    }

    private val CONTAINER_BOXES = setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "dinf")

    private fun patchChunkOffsets(box: ByteArray, delta: Long) {
        // box includes its 8-byte header; recurse into known containers and
        // patch stco/co64 payloads in place.
        patchChunkOffsetsRange(box, 8, box.size, delta)
    }

    private fun patchChunkOffsetsRange(bytes: ByteArray, start: Int, end: Int, delta: Long) {
        var pos = start
        while (pos + 8 <= end) {
            var size = bytes.u32be(pos)
            val type = bytes.ascii(pos + 4, 4)
            var header = 8
            if (size == 1L) {
                if (pos.toLong() + 16L > end.toLong()) return
                size = bytes.u64be(pos + 8)
                header = 16
            } else if (size == 0L) {
                size = end.toLong() - pos.toLong()
            }
            val remaining = end.toLong() - pos.toLong()
            if (size < header || remaining < 0 || size > remaining) return
            val boxEnd = (pos.toLong() + size).toInt()
            if (type in CONTAINER_BOXES) {
                patchChunkOffsetsRange(bytes, pos + header, boxEnd, delta)
            } else if (type == "stco") {
                val payload = pos + header
                if (payload + 8 <= boxEnd) {
                    val count = bytes.u32be(payload + 4)
                    if (count in 0..10_000_000) {
                        for (i in 0 until count.toInt()) {
                            val entry = payload + 8 + i * 4
                            if (entry + 4 > boxEnd) break
                            val value = bytes.u32be(entry) + delta
                            bytes[entry] = ((value ushr 24) and 0xFF).toByte()
                            bytes[entry + 1] = ((value ushr 16) and 0xFF).toByte()
                            bytes[entry + 2] = ((value ushr 8) and 0xFF).toByte()
                            bytes[entry + 3] = (value and 0xFF).toByte()
                        }
                    }
                }
            } else if (type == "co64") {
                val payload = pos + header
                if (payload + 8 <= boxEnd) {
                    val count = bytes.u32be(payload + 4)
                    if (count in 0..10_000_000) {
                        for (i in 0 until count.toInt()) {
                            val entry = payload + 8 + i * 8
                            if (entry + 8 > boxEnd) break
                            val value = bytes.u64be(entry) + delta
                            for (b in 0 until 8) {
                                bytes[entry + b] = ((value ushr (56 - b * 8)) and 0xFF).toByte()
                            }
                        }
                    }
                }
            }
            pos = boxEnd
        }
    }

    // -----------------------------------------------------------------------
    // Ogg (Vorbis / Opus)
    // -----------------------------------------------------------------------

    private class OggHeader(
        val start: Int,
        val end: Int,
        val headerType: Int,
        val granule: Long,
        val serial: Long,
        val sequence: Long,
        val segments: IntArray,
        val payloadStart: Int,
    )

    private fun parseOggHeaders(bytes: ByteArray): List<OggHeader> {
        val pages = ArrayList<OggHeader>()
        var pos = 0
        while (pos + 27 <= bytes.size) {
            if (bytes.ascii(pos, 4) != "OggS") break
            val headerType = bytes.u8(pos + 5)
            val granule = bytes.u64le(pos + 6)
            val serial = bytes.u32le(pos + 14)
            val sequence = bytes.u32le(pos + 18)
            val segCount = bytes.u8(pos + 26)
            if (pos + 27 + segCount > bytes.size) break
            val segments = IntArray(segCount) { bytes.u8(pos + 27 + it) }
            val payloadStart = pos + 27 + segCount
            var payloadLen = 0
            for (seg in segments) payloadLen += seg
            val end = payloadStart + payloadLen
            if (end > bytes.size) break
            pages.add(OggHeader(pos, end, headerType, granule, serial, sequence, segments, payloadStart))
            pos = end
        }
        return pages
    }

    private fun applyOgg(bytes: ByteArray, edit: TrackTagEdit, coverOverride: CoverData? = null): ByteArray {
        val pages = parseOggHeaders(bytes)
        if (pages.isEmpty()) throw TagWriteException("读取音频标签失败：无法识别音频容器")
        val serial = pages.first().serial
        // Reassemble only the header packets of the first logical stream
        // (Vorbis: 3, Opus: 2); audio packets stay in their original pages and
        // are copied later without buffering them.
        val packets = ArrayList<ByteArray>()
        val packetEndPage = ArrayList<Int>()
        val current = ByteArrayOutputStream()
        var requiredPackets = 0
        loop@ for ((pageIndex, page) in pages.withIndex()) {
            if (page.serial != serial) continue
            var p = page.payloadStart
            for (seg in page.segments) {
                current.write(bytes, p, seg)
                p += seg
                if (seg < 255) {
                    val packet = current.toByteArray()
                    current.reset()
                    packets.add(packet)
                    packetEndPage.add(pageIndex)
                    if (packets.size == 1) {
                        val first = packet
                        val isOpus = first.size >= 8 && first.ascii(0, 8) == "OpusHead"
                        val isVorbis = first.size >= 7 && first.u8(0) == 1 && first.ascii(1, 6) == "vorbis"
                        if (!isOpus && !isVorbis) {
                            throw TagWriteException("读取音频标签失败：无法识别音频容器")
                        }
                        requiredPackets = if (isVorbis) 3 else 2
                    }
                    if (requiredPackets > 0 && packets.size >= requiredPackets) {
                        var pageEnd = page.payloadStart
                        for (seg in page.segments) pageEnd += seg
                        if (p < pageEnd) {
                            // Audio packets sharing a header page would be
                            // dropped when headers are repaginated; reject
                            // this non-conformant stream instead.
                            throw TagWriteException("读取音频标签失败：Ogg 音频包与头信息同页")
                        }
                        break@loop
                    }
                }
            }
        }
        if (packets.isEmpty()) throw TagWriteException("读取音频标签失败：无法识别音频容器")
        val first = packets[0]
        val isOpus = first.size >= 8 && first.ascii(0, 8) == "OpusHead"
        val isVorbis = first.size >= 7 && first.u8(0) == 1 && first.ascii(1, 6) == "vorbis"
        if (!isOpus && !isVorbis) throw TagWriteException("读取音频标签失败：无法识别音频容器")
        val headerPackets = if (isVorbis) 3 else 2
        if (packets.size < headerPackets) {
            throw TagWriteException("读取音频标签失败：Ogg 头信息不完整")
        }

        val comment = packets[1]
        val prefixLen: Int
        val hasFraming: Boolean
        if (isVorbis) {
            if (comment.size < 7 || comment.u8(0) != 3 || comment.ascii(1, 6) != "vorbis") {
                throw TagWriteException("读取音频标签失败：Ogg 头信息不完整")
            }
            val setup = packets[2]
            if (setup.size < 7 || setup.u8(0) != 5 || setup.ascii(1, 6) != "vorbis") {
                throw TagWriteException("读取音频标签失败：Ogg 头信息不完整")
            }
            prefixLen = 7
            if (comment.size <= prefixLen || comment[comment.size - 1].toInt() != 1) {
                throw TagWriteException("读取音频标签失败：Ogg 头信息不完整")
            }
            hasFraming = true
        } else {
            if (comment.size < 8 || comment.ascii(0, 8) != "OpusTags") {
                throw TagWriteException("读取音频标签失败：Ogg 头信息不完整")
            }
            prefixLen = 8
            hasFraming = false
        }
        val commentEnd = if (hasFraming) comment.size - 1 else comment.size
        val oldComment = parseVorbisCommentBlock(comment, prefixLen, commentEnd)
            ?: throw TagWriteException("读取音频标签失败：Ogg 头信息不完整")
        val vendor = oldComment.vendor.ifEmpty { "TuneUnseal" }
        val entries = rebuildCommentEntries(oldComment.entries, edit, coverOverride)
        val commentBlock = encodeVorbisCommentBlock(vendor, entries)
        val newComment = ByteArrayOutputStream()
        newComment.write(comment, 0, prefixLen)
        newComment.write(commentBlock)
        if (hasFraming) newComment.write(1)
        val newPackets = ArrayList<ByteArray>()
        newPackets.add(first)
        newPackets.add(newComment.toByteArray())
        if (isVorbis) newPackets.add(packets[2])

        val audioStartPage = (packetEndPage[headerPackets - 1] + 1).coerceAtMost(pages.size)
        val out = ByteArrayOutputStream()

        // Page 0: identification packet alone, BOS flag set (granule 0).
        var seq = 0L
        out.write(buildOggPage(newPackets[0], serial, seq, 0L, headerType = 0x02))
        seq += 1

        // Remaining header packets: Vorbis requires comment+setup on the
        // second page when they fit; paginate across continuation pages.
        val remainingHeaders = ArrayList<ByteArray>()
        for (i in 1 until newPackets.size) remainingHeaders.add(newPackets[i])
        val headerPages = paginatePackets(remainingHeaders, serial, seq, finalGranule = 0L)
        for (page in headerPages) {
            out.write(page)
            seq += 1
        }

        // Copy audio pages, renumbering the sequence and refreshing the CRC.
        for (pageIndex in audioStartPage until pages.size) {
            val page = pages[pageIndex]
            if (page.serial != serial) {
                // Keep unrelated multiplexed streams byte-identical.
                out.write(bytes, page.start, page.end - page.start)
                continue
            }
            val raw = bytes.copyOfRange(page.start, page.end)
            patchOggPage(raw, serial, seq)
            out.write(raw)
            seq += 1
        }
        return out.toByteArray()
    }

    /**
     * Paginate the header packets starting at [startSeq]. Pages are split at
     * packet boundaries when possible; only a packet larger than a full page
     * (255 lacing segments) is split across pages. A page's continued flag
     * (bit 0) is set only when its first segment continues an unfinished
     * packet from the previous page (previous page's last lacing value 255).
     * All pages except the last get granule -1.
     */
    private fun paginatePackets(
        packets: List<ByteArray>,
        serial: Long,
        startSeq: Long,
        finalGranule: Long,
    ): List<ByteArray> {
        val lacing = ArrayList<Int>()
        val packetEnds = ArrayList<Int>()
        for (packet in packets) {
            var remaining = packet.size
            while (remaining >= 255) {
                lacing.add(255)
                remaining -= 255
            }
            lacing.add(remaining)
            packetEnds.add(lacing.size)
        }
        val all = concat(packets)
        val pages = ArrayList<ByteArray>()
        var segIndex = 0
        var payloadPos = 0
        var seq = startSeq
        var packetIdx = 0
        while (segIndex < lacing.size) {
            val pageStartSeg = segIndex
            var segmentsOnPage = 0
            while (segIndex < lacing.size && segmentsOnPage < 255) {
                while (packetIdx < packetEnds.size && packetEnds[packetIdx] <= segIndex) packetIdx += 1
                if (packetIdx >= packetEnds.size) break
                val packetEnd = packetEnds[packetIdx]
                val needed = packetEnd - segIndex
                val room = 255 - segmentsOnPage
                if (needed <= room) {
                    segIndex = packetEnd
                    segmentsOnPage += needed
                } else if (segmentsOnPage == 0) {
                    // A single packet larger than one page: fill the page and
                    // continue the packet on the next page.
                    segIndex += room
                    segmentsOnPage += room
                    break
                } else {
                    // Start the next packet on a fresh page at a packet boundary.
                    break
                }
            }
            val count = segIndex - pageStartSeg
            val segments = IntArray(count) { lacing[pageStartSeg + it] }
            var payloadLen = 0
            for (seg in segments) payloadLen += seg
            val payload = all.copyOfRange(payloadPos, payloadPos + payloadLen)
            val lastPage = segIndex >= lacing.size
            val granule = if (lastPage) finalGranule else -1L
            val continued = pageStartSeg > 0 && lacing[pageStartSeg - 1] == 255
            val headerType = if (continued) 1 else 0
            pages.add(buildOggPageRaw(payload, segments, serial, seq, granule, headerType))
            payloadPos += payloadLen
            seq += 1
        }
        return pages
    }

    private fun buildOggPage(
        packet: ByteArray,
        serial: Long,
        sequence: Long,
        granule: Long,
        headerType: Int,
    ): ByteArray {
        val segments = ArrayList<Int>()
        var pos = 0
        while (pos < packet.size) {
            val seg = minOf(packet.size - pos, 255)
            segments.add(seg)
            pos += seg
        }
        if (packet.isEmpty() || packet.size % 255 == 0) segments.add(0)
        return buildOggPageRaw(
            packet,
            segments.toIntArray(),
            serial,
            sequence,
            granule,
            headerType,
        )
    }

    private fun buildOggPageRaw(
        payload: ByteArray,
        segments: IntArray,
        serial: Long,
        sequence: Long,
        granule: Long,
        headerType: Int,
    ): ByteArray {
        val out = ByteArray(27 + segments.size + payload.size)
        out[0] = 'O'.code.toByte()
        out[1] = 'g'.code.toByte()
        out[2] = 'g'.code.toByte()
        out[3] = 'S'.code.toByte()
        out[4] = 0
        out[5] = headerType.toByte()
        writeU64le(out, 6, granule)
        writeU32le(out, 14, serial)
        writeU32le(out, 18, sequence)
        // checksum bytes 22..25 left zero until CRC is computed
        out[26] = segments.size.toByte()
        for (i in segments.indices) out[27 + i] = segments[i].toByte()
        System.arraycopy(payload, 0, out, 27 + segments.size, payload.size)
        writeU32le(out, 22, oggCrc(out, 0, out.size))
        return out
    }

    private fun patchOggPage(page: ByteArray, serial: Long, sequence: Long) {
        writeU32le(page, 14, serial)
        writeU32le(page, 18, sequence)
        for (i in 22..25) page[i] = 0
        writeU32le(page, 22, oggCrc(page, 0, page.size))
    }

    private fun writeU32le(target: ByteArray, offset: Int, value: Long) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        target[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeU64le(target: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 8) {
            target[offset + i] = ((value ushr (i * 8)) and 0xFF).toByte()
        }
    }

    private val OGG_CRC_TABLE = IntArray(256) { i ->
        var r = i shl 24
        for (bit in 0 until 8) {
            r = if (r and 0x80000000.toInt() != 0) (r shl 1) xor 0x04C11DB7 else r shl 1
        }
        r
    }

    private fun oggCrc(bytes: ByteArray, start: Int, end: Int): Long {
        var crc = 0
        for (i in start until end) {
            val index = ((crc ushr 24) xor (bytes.u8(i))) and 0xFF
            crc = (crc shl 8) xor OGG_CRC_TABLE[index]
        }
        return crc.toLong() and 0xFFFFFFFFL
    }

    // -----------------------------------------------------------------------
    // Little-endian output helpers
    // -----------------------------------------------------------------------

    private fun writeU32le(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
