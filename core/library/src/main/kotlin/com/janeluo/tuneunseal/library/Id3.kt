package com.janeluo.tuneunseal.library

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/** Fields read from an ID3v2 tag (or merged with ID3v1). */
internal data class Id3Fields(
    var title: String? = null,
    var artist: String? = null,
    var album: String? = null,
    var lyrics: String? = null,
    var coverBytes: ByteArray? = null,
    var coverMime: String? = null,
)

internal object Id3 {

    /** Total byte length of an ID3v2 tag at the start of [bytes], or 0. */
    fun tagLength(bytes: ByteArray): Int {
        if (bytes.size < 10) return 0
        if (bytes.u8(0) != 'I'.code || bytes.u8(1) != 'D'.code || bytes.u8(2) != '3'.code) return 0
        val size = bytes.syncsafe(6)
        val footer = if (bytes.u8(3) == 4 && bytes.u8(5) and 0x10 != 0) 10 else 0
        return 10 + size + footer
    }

    /** Parse an ID3v2 tag located at [offset] (must start with "ID3"). */
    fun parseV2(bytes: ByteArray, offset: Int, limit: Int = bytes.size): Id3Fields? {
        if (offset + 10 > limit || offset + 10 > bytes.size) return null
        if (bytes.u8(offset) != 'I'.code || bytes.u8(offset + 1) != 'D'.code || bytes.u8(offset + 2) != '3'.code) {
            return null
        }
        val version = bytes.u8(offset + 3)
        if (version != 2 && version != 3 && version != 4) return null
        val flags = bytes.u8(offset + 5)
        val tagSize = bytes.syncsafe(offset + 6)
        val tagEnd = minOf(offset + 10 + tagSize, limit, bytes.size)
        var bodyStart = offset + 10
        if (bodyStart > tagEnd) return Id3Fields()

        var body = if (flags and 0x80 != 0) {
            deUnsync(bytes, bodyStart, tagEnd)
        } else {
            bytes.copyOfRange(bodyStart, tagEnd)
        }
        var pos = 0

        if (version == 3 && flags and 0x40 != 0) {
            // ID3v2.3 extended header: 4-byte size excluding itself.
            if (pos + 4 > body.size) return Id3Fields()
            val extSize = body.s32be(pos)
            pos += 4 + extSize
        } else if (version == 4 && flags and 0x40 != 0) {
            // ID3v2.4 extended header: syncsafe size including itself.
            if (pos + 4 > body.size) return Id3Fields()
            val extSize = body.syncsafe(pos)
            pos += extSize.coerceAtLeast(0)
        }
        if (pos < 0 || pos > body.size) return Id3Fields()

        val fields = Id3Fields()
        while (pos < body.size) {
            if (body[pos].toInt() == 0) break // padding
            if (version == 2) {
                if (pos + 6 > body.size) break
                val id = body.ascii(pos, 3)
                if (!isFrameId(id)) break
                val frameSize = body.u24be(pos + 3)
                val payloadStart = pos + 6
                val payloadEnd = minOf(payloadStart + frameSize, body.size)
                if (frameSize < 0) break
                parseFrame(id, body, payloadStart, payloadEnd, version, fields)
                pos = payloadEnd
            } else {
                if (pos + 10 > body.size) break
                val id = body.ascii(pos, 4)
                if (!isFrameId(id)) break
                val frameSize = if (version == 4) body.syncsafe(pos + 4) else body.s32be(pos + 4)
                val formatFlags = body.u8(pos + 9)
                var payloadStart = pos + 10
                val payloadEnd = minOf(payloadStart + frameSize, body.size)
                if (frameSize <= 0 || payloadEnd < payloadStart) break
                pos = payloadEnd

                // Frame flags: skip encrypted/compressed frames.
                if (version == 3) {
                    if (formatFlags and 0xC0 != 0) continue // compression / encryption
                    if (formatFlags and 0x20 != 0) payloadStart += 1 // grouping id
                } else {
                    if (formatFlags and 0x0C != 0) continue // compression / encryption
                    if (formatFlags and 0x40 != 0) payloadStart += 1 // grouping id
                    if (formatFlags and 0x01 != 0) payloadStart += 4 // data length indicator
                    if (formatFlags and 0x02 != 0 && payloadStart < payloadEnd) {
                        val raw = deUnsync(body, payloadStart, payloadEnd)
                        val rawEnd = raw.size
                        parseFrame(id, raw, 0, rawEnd, version, fields)
                        continue
                    }
                }
                if (payloadStart > payloadEnd) continue
                parseFrame(id, body, payloadStart, payloadEnd, version, fields)
            }
        }
        return fields
    }

    /** Parse an ID3v1 tag in the last 128 bytes, if present. */
    fun parseV1(bytes: ByteArray): Id3Fields? {
        if (bytes.size < 128) return null
        val start = bytes.size - 128
        if (bytes.ascii(start, 3) != "TAG") return null
        val fields = Id3Fields()
        fields.title = decodeV1(bytes, start + 3, 30)
        fields.artist = decodeV1(bytes, start + 33, 30)
        fields.album = decodeV1(bytes, start + 63, 30)
        return fields
    }

    private val MANAGED_FRAME_IDS = setOf("TIT2", "TPE1", "TALB", "USLT", "APIC")

    /**
     * ID3v2.4-only frame IDs with a direct ID3v2.3 equivalent. Other
     * ID3v2.4-only frames (see [V24_DROPPED_FRAMES]) have no lossless v2.3
     * representation and are dropped when rewriting to v2.3.
     */
    private val V24_TO_V23 = mapOf(
        "TDRC" to "TYER",
        "TDOR" to "TORY",
        "TIPL" to "IPLS",
        "TMCL" to "IPLS",
    )

    private val V24_DROPPED_FRAMES = setOf(
        "TDEN", "TDRL", "TDTG", "TMOO", "TSST", "TPRO", "TSOA", "TSOP", "TSOT",
        "EQU2", "RVA2", "ASPI", "SEEK", "SIGN",
    )

    private val V22_TO_V23 = mapOf(
        "TT2" to "TIT2", "TP1" to "TPE1", "TAL" to "TALB", "ULT" to "USLT", "PIC" to "APIC",
        "TCO" to "TCON", "TRK" to "TRCK", "TP2" to "TPE2", "COM" to "COMM", "TXX" to "TXXX",
        "TYE" to "TYER", "TDA" to "TDAT", "TIM" to "TIME", "TBP" to "TBPM", "TCR" to "TCOP",
        "TEN" to "TENC", "TSS" to "TSSE", "TMT" to "TMED", "TFT" to "TFLT", "TOL" to "TOLY",
        "TOT" to "TOAL", "TOF" to "TOFN", "TLA" to "TLAN", "TKE" to "TKEY", "TLE" to "TLEN",
        "WXX" to "WXXX", "WAR" to "WOAR", "WAS" to "WOAS", "WAF" to "WOAF", "WCM" to "WCOM",
        "WCP" to "WCOP", "WPB" to "WPUB", "UFI" to "UFID", "MCI" to "MCDI", "POP" to "POPM",
        "CNT" to "PCNT", "GEO" to "GEOB", "STC" to "SYTC", "SYK" to "SYLT", "IPL" to "IPLS",
    )

    /**
     * Rewrite existing ID3v2.2/v2.3/v2.4 frames as ID3v2.3 frames, excluding
     * the fields managed by [buildV23] (title/artist/album/lyrics/cover).
     * This preserves unmanaged metadata such as TCON/TRCK/TPE2/COMM across a
     * tag edit, matching desktop lofty's in-place field mutation. Frames that
     * cannot be converted safely (compressed/encrypted/truncated) are skipped.
     */
    fun preservedFrames(bytes: ByteArray, offset: Int = 0, limit: Int = bytes.size): List<ByteArray> {
        if (offset < 0 || offset + 10 > limit || offset + 10 > bytes.size) return emptyList()
        if (bytes.u8(offset) != 'I'.code || bytes.u8(offset + 1) != 'D'.code || bytes.u8(offset + 2) != '3'.code) {
            return emptyList()
        }
        val version = bytes.u8(offset + 3)
        if (version != 2 && version != 3 && version != 4) return emptyList()
        val flags = bytes.u8(offset + 5)
        val tagSize = bytes.syncsafe(offset + 6)
        val tagEnd = minOf(offset.toLong() + 10L + tagSize, limit.toLong(), bytes.size.toLong()).toInt()
        val bodyStart = offset + 10
        if (bodyStart > tagEnd) return emptyList()
        val body = if (flags and 0x80 != 0) {
            deUnsync(bytes, bodyStart, tagEnd)
        } else {
            bytes.copyOfRange(bodyStart, tagEnd)
        }
        var pos = 0
        if (version == 3 && flags and 0x40 != 0) {
            if (pos + 4 > body.size) return emptyList()
            val extSize = body.s32be(pos)
            pos += 4 + extSize
        } else if (version == 4 && flags and 0x40 != 0) {
            if (pos + 4 > body.size) return emptyList()
            pos += body.syncsafe(pos)
        }
        if (pos < 0 || pos > body.size) return emptyList()

        val out = ArrayList<ByteArray>()
        while (pos < body.size) {
            if (body[pos].toInt() == 0) break
            if (version == 2) {
                if (pos + 6 > body.size) break
                val id = body.ascii(pos, 3)
                if (!isFrameId(id)) break
                val frameSize = body.u24be(pos + 3)
                val payloadStart = pos + 6
                val payloadEndLong = payloadStart.toLong() + frameSize.toLong()
                if (payloadEndLong > body.size) break
                val payloadEnd = payloadEndLong.toInt()
                val mapped = V22_TO_V23[id]
                if (mapped != null && mapped !in MANAGED_FRAME_IDS) {
                    out.add(serializeV23Frame(mapped, body.copyOfRange(payloadStart, payloadEnd)))
                }
                pos = payloadEnd
            } else {
                if (pos + 10 > body.size) break
                val id = body.ascii(pos, 4)
                if (!isFrameId(id)) break
                val frameSize = if (version == 4) body.syncsafe(pos + 4) else body.s32be(pos + 4)
                if (frameSize <= 0) {
                    // Malformed/empty frame: skip its header instead of
                    // abandoning the remaining frames.
                    pos += 10
                    continue
                }
                val formatFlags = body.u8(pos + 9)
                var payloadStart = pos + 10
                val payloadEndLong = payloadStart.toLong() + frameSize.toLong()
                if (payloadEndLong > body.size) break
                val payloadEnd = payloadEndLong.toInt()
                pos = payloadEnd
                var unsync = false
                if (version == 3) {
                    if (formatFlags and 0xC0 != 0) continue
                    if (formatFlags and 0x20 != 0) payloadStart += 1
                } else {
                    if (formatFlags and 0x0C != 0) continue
                    if (formatFlags and 0x40 != 0) payloadStart += 1
                    if (formatFlags and 0x01 != 0) payloadStart += 4
                    unsync = formatFlags and 0x02 != 0
                }
                if (payloadStart > payloadEnd) continue
                val targetId = if (version == 4) V24_TO_V23[id] ?: id else id
                if (version == 4 && id in V24_DROPPED_FRAMES) continue
                if (targetId in MANAGED_FRAME_IDS) continue
                val payload = if (unsync) {
                    deUnsync(body, payloadStart, payloadEnd)
                } else {
                    body.copyOfRange(payloadStart, payloadEnd)
                }
                val converted = if (version == 4) convertV24Payload(id, targetId, payload) else payload
                if (converted != null) out.add(serializeV23Frame(targetId, converted))
            }
        }
        return out
    }


    /**
     * Convert an ID3v2.4 frame payload to a legal ID3v2.3 payload. ID3v2.3
     * text frames only allow ISO-8859-1 (0) and UTF-16-with-BOM (1), so v2.4
     * UTF-16BE/UTF-8 text frames are decoded and rewritten as UTF-16 with
     * BOM. Returns null when the frame should be dropped.
     */
    private fun convertV24Payload(originalId: String, targetId: String, payload: ByteArray): ByteArray? {
        if (payload.isEmpty()) return payload
        val encoding = payload.u8(0)
        if (encoding !in 0..3) return payload
        when (targetId) {
            "TXXX" -> {
                if (encoding <= 1) return payload
                val parts = splitEncodedStrings(payload, 1, payload.size, encoding)
                return joinUtf16(parts, byteArrayOf(1))
            }
            "WXXX" -> {
                if (encoding <= 1) return payload
                if (payload.size < 2) return payload
                val descEnd = findTerminator(payload, 1, payload.size, encoding)
                val desc = decodeEncodedText(payload, 1, descEnd, encoding) ?: return payload
                val url = payload.copyOfRange(minOf(descEnd + terminatorWidth(encoding), payload.size), payload.size)
                val out = ByteArrayOutputStream()
                out.write(1)
                out.write(encodeUtf16WithBom(desc))
                out.write(0)
                out.write(0)
                out.write(url)
                return out.toByteArray()
            }
            "COMM" -> {
                if (encoding <= 1) return payload
                if (payload.size < 4) return payload
                val parts = splitEncodedStrings(payload, 4, payload.size, encoding)
                val desc = parts.firstOrNull() ?: ""
                val text = if (parts.size >= 2) parts[1] else ""
                val out = ByteArrayOutputStream()
                out.write(1)
                out.write(payload, 1, 3) // language
                out.write(encodeUtf16WithBom(desc))
                out.write(0)
                out.write(0)
                out.write(encodeUtf16WithBom(text))
                return out.toByteArray()
            }
            "IPLS" -> {
                if (encoding <= 1) return payload
                val parts = splitEncodedStrings(payload, 1, payload.size, encoding)
                return joinUtf16(parts, byteArrayOf(1))
            }
            "TYER", "TORY" -> {
                val raw = decodeEncodedText(payload, 1, payload.size, encoding)?.trimEnd('\u0000') ?: return null
                val year = Regex("^\\d{4}").find(raw)?.value ?: raw
                return byteArrayOf(1) + encodeUtf16WithBom(year)
            }
        }
        if (targetId.startsWith("T")) {
            if (encoding <= 1) return payload
            val text = decodeEncodedText(payload, 1, payload.size, encoding)?.trimEnd('\u0000') ?: return null
            return byteArrayOf(1) + encodeUtf16WithBom(text)
        }
        // Non-text frames (APIC, POPM, UFID, PRIV, GEOB, ...) do not use
        // the text encoding byte; their payload is already valid in v2.3.
        return payload
    }

    private fun terminatorWidth(encoding: Int): Int = if (encoding == 1 || encoding == 2) 2 else 1

    private fun findTerminator(data: ByteArray, start: Int, end: Int, encoding: Int): Int {
        var pos = start
        if (encoding == 1 || encoding == 2) {
            while (pos + 1 < end) {
                if (data.u8(pos) == 0 && data.u8(pos + 1) == 0) return pos
                pos += 2
            }
            return end
        }
        while (pos < end) {
            if (data.u8(pos) == 0) return pos
            pos += 1
        }
        return end
    }

    private fun splitEncodedStrings(payload: ByteArray, start: Int, end: Int, encoding: Int): List<String> {
        val parts = ArrayList<String>()
        val wide = encoding == 1 || encoding == 2
        var pos = start
        var segStart = start
        while (pos < end) {
            if (wide) {
                if (pos + 1 >= end) break
                if (payload.u8(pos) == 0 && payload.u8(pos + 1) == 0) {
                    parts.add(decodeEncodedText(payload, segStart, pos, encoding) ?: "")
                    pos += 2
                    segStart = pos
                } else {
                    pos += 2
                }
            } else {
                if (payload.u8(pos) == 0) {
                    parts.add(decodeEncodedText(payload, segStart, pos, encoding) ?: "")
                    pos += 1
                    segStart = pos
                } else {
                    pos += 1
                }
            }
        }
        parts.add(decodeEncodedText(payload, segStart, end, encoding) ?: "")
        return parts
    }

    private fun joinUtf16(parts: List<String>, prefix: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(prefix)
        for ((index, part) in parts.withIndex()) {
            if (index > 0) {
                out.write(0)
                out.write(0)
            }
            out.write(encodeUtf16WithBom(part))
        }
        return out.toByteArray()
    }

    private fun serializeV23Frame(id: String, payload: ByteArray): ByteArray {
        val out = ByteArray(10 + payload.size)
        val idBytes = id.toByteArray(StandardCharsets.ISO_8859_1)
        System.arraycopy(idBytes, 0, out, 0, 4)
        out[4] = ((payload.size ushr 24) and 0xFF).toByte()
        out[5] = ((payload.size ushr 16) and 0xFF).toByte()
        out[6] = ((payload.size ushr 8) and 0xFF).toByte()
        out[7] = (payload.size and 0xFF).toByte()
        out[8] = 0
        out[9] = 0
        System.arraycopy(payload, 0, out, 10, payload.size)
        return out
    }

    /**
     * Bytes of an ID3v2.3 tag with UTF-16 text frames for the edited fields.
     * [preservedFrames] (see [preservedFrames]) are copied before the managed
     * frames so unmanaged metadata survives a tag edit.
     * When [cover] is non-empty an APIC frame is written so existing album art
     * survives a tag edit (matching desktop lofty in-place tag mutation).
     */
    fun buildV23(
        edit: TrackTagEdit,
        cover: ByteArray? = null,
        coverMime: String? = null,
        preservedFrames: List<ByteArray> = emptyList(),
    ): ByteArray {
        val frames = ByteArrayOutputStream()
        for (frame in preservedFrames) {
            if (frame.size >= 10) {
                val id = String(frame, 0, 4, StandardCharsets.ISO_8859_1)
                if (id !in MANAGED_FRAME_IDS) frames.write(frame)
            }
        }
        writeTextFrame(frames, "TIT2", edit.title)
        if (edit.artist.isNotEmpty()) writeTextFrame(frames, "TPE1", edit.artist)
        if (edit.album.isNotEmpty()) writeTextFrame(frames, "TALB", edit.album)
        if (edit.lyrics.isNotEmpty()) writeLyricsFrame(frames, edit.lyrics)
        if (cover != null && cover.isNotEmpty()) writeApicFrame(frames, cover, coverMime)

        val body = frames.toByteArray()
        val out = ByteArrayOutputStream(10 + body.size)
        out.write("ID3".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(3) // version 2.3
        out.write(0)
        out.write(0) // flags
        val size = body.size
        out.write((size shr 21) and 0x7F)
        out.write((size shr 14) and 0x7F)
        out.write((size shr 7) and 0x7F)
        out.write(size and 0x7F)
        out.write(body)
        return out.toByteArray()
    }

    private fun writeTextFrame(out: ByteArrayOutputStream, id: String, text: String) {
        val textBytes = encodeUtf16WithBom(text)
        val payload = ByteArray(1 + textBytes.size)
        payload[0] = 1 // UTF-16 with BOM
        System.arraycopy(textBytes, 0, payload, 1, textBytes.size)
        out.write(id.toByteArray(StandardCharsets.ISO_8859_1))
        out.write(intToBe4(payload.size))
        out.write(0)
        out.write(0)
        out.write(payload)
    }

    private fun writeApicFrame(out: ByteArrayOutputStream, cover: ByteArray, coverMime: String?) {
        val mime = when {
            coverMime != null && coverMime.contains("png", ignoreCase = true) -> "image/png"
            coverMime != null && coverMime.contains("gif", ignoreCase = true) -> "image/gif"
            coverMime != null && coverMime.contains("webp", ignoreCase = true) -> "image/webp"
            coverMime != null && (coverMime.contains("jpg", ignoreCase = true) ||
                coverMime.contains("jpeg", ignoreCase = true)) -> "image/jpeg"
            else -> coverMime?.takeIf { it.isNotBlank() } ?: "image/jpeg"
        }
        val mimeBytes = mime.toByteArray(StandardCharsets.ISO_8859_1)
        val payload = ByteArrayOutputStream()
        payload.write(0) // ISO-8859-1 description
        payload.write(mimeBytes)
        payload.write(0)
        payload.write(3) // picture type: front cover
        payload.write(0) // empty description
        payload.write(cover)
        val bytes = payload.toByteArray()
        out.write("APIC".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(intToBe4(bytes.size))
        out.write(0)
        out.write(0)
        out.write(bytes)
    }

    private fun writeLyricsFrame(out: ByteArrayOutputStream, lyrics: String) {
        val text = encodeUtf16WithBom(lyrics)
        val payload = ByteArrayOutputStream()
        payload.write(1) // UTF-16 with BOM
        payload.write("eng".toByteArray(StandardCharsets.ISO_8859_1))
        payload.write(0) // empty descriptor terminator (2 bytes for UTF-16)
        payload.write(0)
        payload.write(text)
        val bytes = payload.toByteArray()
        out.write("USLT".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(intToBe4(bytes.size))
        out.write(0)
        out.write(0)
        out.write(bytes)
    }

    private fun encodeUtf16WithBom(text: String): ByteArray {
        val le = text.toByteArray(StandardCharsets.UTF_16LE)
        val out = ByteArray(2 + le.size)
        out[0] = 0xFF.toByte()
        out[1] = 0xFE.toByte()
        System.arraycopy(le, 0, out, 2, le.size)
        return out
    }

    private fun intToBe4(value: Int): ByteArray = byteArrayOf(
        ((value ushr 24) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte(),
    )

    private fun parseFrame(
        id: String,
        data: ByteArray,
        start: Int,
        end: Int,
        version: Int,
        out: Id3Fields,
    ) {
        if (start >= end) return
        when (id) {
            "TIT2", "TT2" -> if (out.title == null) out.title = decodeTextFrame(data, start, end)?.takeIf { it.isNotEmpty() }
            "TPE1", "TP1" -> if (out.artist == null) out.artist = decodeTextFrame(data, start, end)?.takeIf { it.isNotEmpty() }
            "TALB", "TAL" -> if (out.album == null) out.album = decodeTextFrame(data, start, end)?.takeIf { it.isNotEmpty() }
            "USLT", "ULT" -> if (out.lyrics == null) out.lyrics = decodeUnsyncLyrics(data, start, end)?.takeIf { it.isNotBlank() }
            "APIC" -> if (out.coverBytes == null) parseApic(data, start, end, out)
            "PIC" -> if (out.coverBytes == null) parsePic(data, start, end, out)
        }
    }

    private fun decodeTextFrame(data: ByteArray, start: Int, end: Int): String? {
        val encoding = data.u8(start)
        return decodeEncodedText(data, start + 1, end, encoding)?.trimEnd('\u0000')
    }

    private fun decodeUnsyncLyrics(data: ByteArray, start: Int, end: Int): String? {
        if (start + 4 > end) return null
        val encoding = data.u8(start)
        val descriptorStart = start + 4 // encoding + 3-byte language
        val textStart = skipTerminated(data, descriptorStart, end, encoding)
        return decodeEncodedText(data, textStart, end, encoding)?.trimEnd('\u0000')
    }

    private fun parseApic(data: ByteArray, start: Int, end: Int, out: Id3Fields) {
        if (start + 2 > end) return
        val encoding = data.u8(start)
        var pos = start + 1
        val mimeEnd = findByte(data, pos, end, 0)
        if (mimeEnd < 0) return
        val mime = data.percentEncoded(pos, mimeEnd - pos).ifEmpty { null }
        pos = mimeEnd + 1
        if (pos >= end) return
        pos += 1 // picture type
        pos = skipTerminated(data, pos, end, encoding)
        if (pos >= end) return
        val picture = data.copyOfRange(pos, end)
        if (picture.isNotEmpty()) {
            out.coverBytes = picture
            out.coverMime = coverMime(picture, mime)
        }
    }

    private fun parsePic(data: ByteArray, start: Int, end: Int, out: Id3Fields) {
        if (start + 5 > end) return
        val encoding = data.u8(start)
        val format = data.ascii(start + 1, 3)
        var pos = start + 5 // encoding + 3-byte format + picture type
        pos = skipTerminated(data, pos, end, encoding)
        if (pos >= end) return
        val picture = data.copyOfRange(pos, end)
        if (picture.isNotEmpty()) {
            val declared = when (format.uppercase()) {
                "PNG" -> "image/png"
                "JPG", "JPEG" -> "image/jpeg"
                else -> null
            }
            out.coverBytes = picture
            out.coverMime = coverMime(picture, declared)
        }
    }

    private fun skipTerminated(data: ByteArray, start: Int, end: Int, encoding: Int): Int {
        var pos = start
        if (encoding == 1 || encoding == 2) {
            while (pos + 1 < end) {
                if (data.u8(pos) == 0 && data.u8(pos + 1) == 0) return pos + 2
                pos += 2
            }
            return end
        }
        while (pos < end) {
            if (data.u8(pos) == 0) return pos + 1
            pos += 1
        }
        return end
    }

    private fun decodeEncodedText(data: ByteArray, start: Int, end: Int, encoding: Int): String? {
        if (start >= end) return ""
        val length = end - start
        return when (encoding) {
            0 -> String(data, start, length, StandardCharsets.ISO_8859_1)
            1 -> decodeUtf16(data, start, end, withBom = true)
            2 -> String(data, start, length, StandardCharsets.UTF_16BE)
            3 -> String(data, start, length, StandardCharsets.UTF_8)
            else -> null
        }
    }

    private fun decodeUtf16(data: ByteArray, start: Int, end: Int, withBom: Boolean): String {
        if (end - start < 2) return ""
        if (withBom) {
            val b0 = data.u8(start)
            val b1 = data.u8(start + 1)
            return when {
                b0 == 0xFF && b1 == 0xFE ->
                    String(data, start + 2, end - start - 2, StandardCharsets.UTF_16LE)
                b0 == 0xFE && b1 == 0xFF ->
                    String(data, start + 2, end - start - 2, StandardCharsets.UTF_16BE)
                else -> String(data, start, end - start, StandardCharsets.UTF_16LE)
            }
        }
        return String(data, start, end - start, StandardCharsets.UTF_16BE)
    }

    private fun decodeV1(bytes: ByteArray, start: Int, length: Int): String? {
        var end = start + length
        while (end > start && (bytes.u8(end - 1) == 0 || bytes.u8(end - 1) == 0x20)) end -= 1
        if (end <= start) return null
        return String(bytes, start, end - start, StandardCharsets.ISO_8859_1)
    }

    private fun findByte(data: ByteArray, start: Int, end: Int, value: Int): Int {
        for (i in start until end) if (data.u8(i) == value) return i
        return -1
    }

    private fun isFrameId(id: String): Boolean =
        id.isNotEmpty() && id.all { it in 'A'..'Z' || it in '0'..'9' }

    private fun deUnsync(bytes: ByteArray, start: Int, end: Int): ByteArray {
        val out = ByteArrayOutputStream(end - start)
        var i = start
        while (i < end) {
            val b = bytes.u8(i)
            out.write(b)
            if (b == 0xFF && i + 1 < end && bytes.u8(i + 1) == 0x00) {
                i += 2
            } else {
                i += 1
            }
        }
        return out.toByteArray()
    }

    /** Charset used for legacy encodings in WAV LIST/INFO (desktop lofty Latin-1). */
    internal val legacyCharset: Charset = StandardCharsets.ISO_8859_1
}
