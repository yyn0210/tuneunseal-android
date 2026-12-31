package com.janeluo.tuneunseal.library

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

/**
 * Self-contained audio tag reader (no JAudioTagger / no third-party parser).
 *
 * Supported containers (desktop v0.6.1 `library.rs` parity):
 * - MP3: ID3v2.2/2.3/2.4 + ID3v1, MPEG frame duration (CBR/VBR estimate)
 * - FLAC: STREAMINFO duration, Vorbis Comment, PICTURE
 * - MP4/M4A: `moov/mvhd` duration and `moov/udta/meta/ilst` items
 * - Ogg Vorbis / Opus: comment headers, granule duration, `METADATA_BLOCK_PICTURE`
 * - WAV: RIFF `fmt `/`data` duration, embedded ID3 chunk, LIST/INFO fallback
 *
 * Text that was decoded as ISO-8859-1 is passed through [repairTagText] by the
 * scanner (same as desktop `build_track`). Unknown containers return null so
 * the platform `MediaMetadataRetriever` fallback can handle them.
 */
object TagReader {

    fun read(bytes: ByteArray, ext: String): ParsedTags? {
        val normalized = ext.lowercase(Locale.ROOT).trimStart('.')
        return when (normalized) {
            "mp3" -> parseMp3(bytes)
            "flac" -> parseFlac(bytes)
            "m4a", "mp4", "alac" -> parseMp4(bytes)
            "ogg", "oga" -> parseOgg(bytes)
            "wav" -> parseWav(bytes)
            else -> null
        }
    }

    // -----------------------------------------------------------------------
    // MP3
    // -----------------------------------------------------------------------

    private fun parseMp3(bytes: ByteArray): ParsedTags? {
        var tags: Id3Fields? = null
        var audioStart = 0
        val id3Len = Id3.tagLength(bytes)
        if (id3Len > 0) {
            tags = Id3.parseV2(bytes, 0)
            audioStart = minOf(id3Len, bytes.size)
        }
        val v1 = Id3.parseV1(bytes)
        val audioEnd = if (v1 != null) bytes.size - 128 else bytes.size
        val duration = mpegDurationMs(bytes, audioStart, audioEnd)
        if (tags == null && v1 == null && duration == 0L) return null

        // Desktop `primary_tag().or_else(first_tag())`: an ID3v2 tag is
        // authoritative and ID3v1 is only used when no ID3v2 tag exists, so
        // clearing a field in the editor does not resurrect an old ID3v1 value.
        val source = tags ?: v1
        val merged = Id3Fields(
            title = source?.title,
            artist = source?.artist,
            album = source?.album,
            lyrics = tags?.lyrics,
            coverBytes = tags?.coverBytes,
            coverMime = tags?.coverMime,
        )
        return ParsedTags(
            title = merged.title,
            artist = merged.artist,
            album = merged.album,
            durationMs = duration,
            lyrics = merged.lyrics,
            coverBytes = merged.coverBytes,
            coverMime = merged.coverMime,
        )
    }

    private val MPEG1_LAYER1_BITRATES = intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448)
    private val MPEG1_LAYER2_BITRATES = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384)
    private val MPEG1_LAYER3_BITRATES = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    private val MPEG2_LAYER1_BITRATES = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256)
    private val MPEG2_LAYER23_BITRATES = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
    private val MPEG_SAMPLE_RATES = intArrayOf(44100, 48000, 32000)

    private fun mpegDurationMs(bytes: ByteArray, start: Int, end: Int): Long {
        var frameStart = -1
        var version = 0
        var layer = 0
        var bitrate = 0
        var sampleRate = 0
        var frameLength = 0
        var samplesPerFrame = 0
        var i = start
        val limit = minOf(end - 4, bytes.size - 4)
        while (i <= limit) {
            if (bytes.u8(i) == 0xFF && (bytes.u8(i + 1) and 0xE0) == 0xE0) {
                val vBits = (bytes.u8(i + 1) shr 3) and 0x03
                val lBits = (bytes.u8(i + 1) shr 1) and 0x03
                val brIndex = (bytes.u8(i + 2) shr 4) and 0x0F
                val srIndex = (bytes.u8(i + 2) shr 2) and 0x03
                val padding = (bytes.u8(i + 2) shr 1) and 0x01
                if (vBits != 1 && lBits != 0 && brIndex in 1..14 && srIndex != 3) {
                    val mpegVersion = when (vBits) {
                        3 -> 1 // MPEG1
                        2 -> 2 // MPEG2
                        else -> 25 // MPEG2.5
                    }
                    val layerNumber = 4 - lBits // 1, 2, 3
                    val kb = when {
                        layerNumber == 1 && mpegVersion == 1 -> MPEG1_LAYER1_BITRATES[brIndex]
                        layerNumber == 2 && mpegVersion == 1 -> MPEG1_LAYER2_BITRATES[brIndex]
                        layerNumber == 3 && mpegVersion == 1 -> MPEG1_LAYER3_BITRATES[brIndex]
                        layerNumber == 1 -> MPEG2_LAYER1_BITRATES[brIndex]
                        else -> MPEG2_LAYER23_BITRATES[brIndex]
                    }
                    val sr = MPEG_SAMPLE_RATES[srIndex] / if (mpegVersion == 1) 1 else if (mpegVersion == 2) 2 else 4
                    val bitrateBps = kb * 1000
                    val samples = when {
                        layerNumber == 1 -> 384
                        layerNumber == 2 -> 1152
                        mpegVersion == 1 -> 1152
                        else -> 576
                    }
                    val length = when (layerNumber) {
                        1 -> ((12L * bitrateBps / sr + padding) * 4).toInt()
                        2 -> (144L * bitrateBps / sr + padding).toInt()
                        else -> ((if (mpegVersion == 1) 144L else 72L) * bitrateBps / sr + padding).toInt()
                    }
                    if (length > 4) {
                        frameStart = i
                        bitrate = bitrateBps
                        sampleRate = sr
                        version = mpegVersion
                        layer = layerNumber
                        frameLength = length
                        samplesPerFrame = samples
                        break
                    }
                }
            }
            i += 1
        }
        if (frameStart < 0) return 0L
        // VBR header (Xing/Info/VBRI) yields an exact frame count.
        if (layer == 3) {
            val mono = (bytes.u8(frameStart + 3) shr 6) and 0x03 == 3
            val sideInfo = when {
                version == 1 -> if (mono) 17 else 32
                else -> if (mono) 9 else 17
            }
            val xing = frameStart + 4 + sideInfo
            if (xing + 12 <= end) {
                val mark = bytes.ascii(xing, 4)
                if (mark == "Xing" || mark == "Info") {
                    val flags = bytes.u32be(xing + 4)
                    if (flags and 1L != 0L) {
                        val frames = bytes.u32be(xing + 8)
                        if (frames > 0 && sampleRate > 0) {
                            return frames * samplesPerFrame * 1000L / sampleRate
                        }
                    }
                }
            }
            val vbri = frameStart + 4 + 32
            if (vbri + 18 <= end && bytes.ascii(vbri, 4) == "VBRI") {
                val frames = bytes.u32be(vbri + 14)
                if (frames > 0 && sampleRate > 0) {
                    return frames * samplesPerFrame * 1000L / sampleRate
                }
            }
        }
        // CBR: walk consecutive frames and accumulate exact sample counts.
        // Falls back to a byte-rate estimate when the stream has gaps.
        var pos = frameStart
        var totalSamples = 0L
        var frames = 0
        while (pos + 4 <= end) {
            val header = parseMpegFrameHeader(bytes, pos, end)
            if (header == null) break
            totalSamples += header.samplesPerFrame
            frames += 1
            if (header.frameLength <= 0) break
            pos += header.frameLength
        }
        if (frames > 0 && sampleRate > 0 && totalSamples > 0L) {
            return totalSamples * 1000L / sampleRate
        }
        val audioBytes = (end - frameStart).coerceAtLeast(frameLength)
        if (bitrate <= 0) return 0L
        return audioBytes.toLong() * 8L * 1000L / bitrate
    }

    private data class MpegFrameHeader(
        val frameLength: Int,
        val samplesPerFrame: Int,
        val sampleRate: Int,
    )

    private fun parseMpegFrameHeader(bytes: ByteArray, pos: Int, end: Int): MpegFrameHeader? {
        if (pos + 4 > end || pos + 4 > bytes.size) return null
        if (bytes.u8(pos) != 0xFF || (bytes.u8(pos + 1) and 0xE0) != 0xE0) return null
        val vBits = (bytes.u8(pos + 1) shr 3) and 0x03
        val lBits = (bytes.u8(pos + 1) shr 1) and 0x03
        val brIndex = (bytes.u8(pos + 2) shr 4) and 0x0F
        val srIndex = (bytes.u8(pos + 2) shr 2) and 0x03
        val padding = (bytes.u8(pos + 2) shr 1) and 0x01
        if (vBits == 1 || lBits == 0 || brIndex !in 1..14 || srIndex == 3) return null
        val mpegVersion = when (vBits) {
            3 -> 1
            2 -> 2
            else -> 25
        }
        val layerNumber = 4 - lBits
        val kb = when {
            layerNumber == 1 && mpegVersion == 1 -> MPEG1_LAYER1_BITRATES[brIndex]
            layerNumber == 2 && mpegVersion == 1 -> MPEG1_LAYER2_BITRATES[brIndex]
            layerNumber == 3 && mpegVersion == 1 -> MPEG1_LAYER3_BITRATES[brIndex]
            layerNumber == 1 -> MPEG2_LAYER1_BITRATES[brIndex]
            else -> MPEG2_LAYER23_BITRATES[brIndex]
        }
        val sr = MPEG_SAMPLE_RATES[srIndex] / if (mpegVersion == 1) 1 else if (mpegVersion == 2) 2 else 4
        val bitrateBps = kb * 1000L
        val samples = when {
            layerNumber == 1 -> 384
            layerNumber == 2 -> 1152
            mpegVersion == 1 -> 1152
            else -> 576
        }
        val length = when (layerNumber) {
            1 -> ((12L * bitrateBps / sr + padding) * 4).toInt()
            2 -> (144L * bitrateBps / sr + padding).toInt()
            else -> ((if (mpegVersion == 1) 144L else 72L) * bitrateBps / sr + padding).toInt()
        }
        if (length <= 4) return null
        return MpegFrameHeader(length, samples, sr)
    }

    // -----------------------------------------------------------------------
    // FLAC
    // -----------------------------------------------------------------------

    private fun parseFlac(bytes: ByteArray): ParsedTags? {
        var pos = 0
        val id3Len = Id3.tagLength(bytes)
        if (id3Len > 0) pos = minOf(id3Len, bytes.size)
        if (pos + 4 > bytes.size || bytes.ascii(pos, 4) != "fLaC") return null
        pos += 4
        var sampleRate = 0
        var totalSamples = 0L
        val tags = ParsedTagsMutable()
        var sawStreamInfo = false
        while (pos + 4 <= bytes.size) {
            val header = bytes.u8(pos)
            val last = header and 0x80 != 0
            val type = header and 0x7F
            val length = bytes.u24be(pos + 1)
            val bodyStart = pos + 4
            val bodyEnd = bodyStart + length
            if (bodyEnd > bytes.size || length < 0) break
            when (type) {
                0 -> if (length >= 34) {
                    sawStreamInfo = true
                    val hi = bytes.u32be(bodyStart + 10)
                    val lo = bytes.u32be(bodyStart + 14)
                    sampleRate = (hi ushr 12).toInt() and 0xFFFFF
                    totalSamples = ((hi and 0x0FL) shl 32) or lo
                }
                4 -> parseVorbisComments(bytes, bodyStart, bodyEnd, tags)
                6 -> parseFlacPicture(bytes, bodyStart, bodyEnd)?.let { (data, mime) ->
                    if (tags.coverBytes == null) {
                        tags.coverBytes = data
                        tags.coverMime = mime
                    }
                }
            }
            pos = bodyEnd
            if (last) break
        }
        if (!sawStreamInfo) return null
        val duration = if (sampleRate > 0 && totalSamples > 0) totalSamples * 1000L / sampleRate else 0L
        return tags.toParsed(duration)
    }

    private class ParsedTagsMutable {
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var lyrics: String? = null
        var coverBytes: ByteArray? = null
        var coverMime: String? = null

        fun toParsed(durationMs: Long) = ParsedTags(
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            lyrics = lyrics,
            coverBytes = coverBytes,
            coverMime = coverMime,
        )
    }

    private fun parseVorbisComments(
        bytes: ByteArray,
        start: Int,
        end: Int,
        out: ParsedTagsMutable,
    ) {
        var pos = start
        if (pos + 4 > end) return
        val vendorLen = bytes.u32le(pos)
        if (vendorLen < 0 || vendorLen > end - pos - 4) return
        pos += 4 + vendorLen.toInt()
        if (pos + 4 > end) return
        val count = bytes.u32le(pos)
        if (count < 0 || count > 100_000) return
        pos += 4
        for (i in 0 until count.toInt()) {
            if (pos + 4 > end) break
            val len = bytes.u32le(pos)
            pos += 4
            if (len < 0 || len > end - pos) break
            val entry = bytes.decodeUtf8OrNull(pos, pos + len.toInt())
            pos += len.toInt()
            if (entry == null) continue
            val eq = entry.indexOf('=')
            if (eq <= 0) continue
            val key = entry.substring(0, eq).uppercase(Locale.ROOT)
            val value = entry.substring(eq + 1)
            when (key) {
                "TITLE" -> if (out.title == null && value.isNotBlank()) out.title = value
                "ARTIST" -> if (out.artist == null && value.isNotBlank()) out.artist = value
                "ALBUM" -> if (out.album == null && value.isNotBlank()) out.album = value
                "LYRICS", "UNSYNCEDLYRICS" -> if (out.lyrics == null && value.isNotBlank()) out.lyrics = value
                "METADATA_BLOCK_PICTURE" -> if (out.coverBytes == null) {
                    decodeBase64Picture(value)?.let { (data, mime) ->
                        out.coverBytes = data
                        out.coverMime = mime
                    }
                }
            }
        }
    }

    private fun decodeBase64Picture(value: String): Pair<ByteArray, String?>? {
        return try {
            val raw = Base64.getDecoder().decode(value.trim())
            parseFlacPicture(raw, 0, raw.size)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** Parse a FLAC picture block (also used by Ogg METADATA_BLOCK_PICTURE). */
    private fun parseFlacPicture(bytes: ByteArray, start: Int, end: Int): Pair<ByteArray, String?>? {
        var pos = start
        if (pos + 4 > end) return null
        pos += 4 // picture type
        if (pos + 4 > end) return null
        val mimeLen = bytes.u32be(pos)
        pos += 4
        if (mimeLen < 0 || mimeLen > end - pos) return null
        val mime = bytes.percentEncoded(pos, mimeLen.toInt()).ifEmpty { null }
        pos += mimeLen.toInt()
        if (pos + 4 > end) return null
        val descLen = bytes.u32be(pos)
        pos += 4
        if (descLen < 0 || descLen > end - pos) return null
        pos += descLen.toInt()
        if (pos + 20 > end) return null
        pos += 16 // width, height, depth, colors
        val dataLen = bytes.u32be(pos)
        pos += 4
        if (dataLen <= 0 || dataLen > end - pos) return null
        val data = bytes.copyOfRange(pos, pos + dataLen.toInt())
        return data to coverMime(data, mime)
    }

    // -----------------------------------------------------------------------
    // MP4 / M4A
    // -----------------------------------------------------------------------

    internal data class Mp4Box(
        val type: String,
        val start: Int,
        val payloadStart: Int,
        val end: Int,
    )

    internal fun mp4Boxes(bytes: ByteArray, start: Int, end: Int): List<Mp4Box> {
        val out = ArrayList<Mp4Box>()
        var pos = start
        while (pos + 8 <= end) {
            var size = bytes.u32be(pos)
            val type = bytes.percentEncoded(pos + 4, 4)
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
            out.add(Mp4Box(type, pos, pos + header, boxEnd))
            pos = boxEnd
        }
        return out
    }

    private fun parseMp4(bytes: ByteArray): ParsedTags? {
        val top = mp4Boxes(bytes, 0, bytes.size)
        if (top.isEmpty()) return null
        val moov = top.firstOrNull { it.type == "moov" } ?: return null
        var durationMs = 0L
        val tags = ParsedTagsMutable()
        val moovChildren = mp4Boxes(bytes, moov.payloadStart, moov.end)
        for (box in moovChildren) {
            when (box.type) {
                "mvhd" -> durationMs = mp4MvhdDuration(bytes, box)
                "udta" -> parseMp4Udta(bytes, box, tags)
                "meta" -> parseMp4Meta(bytes, box.payloadStart, box.end, tags)
            }
        }
        return tags.toParsed(durationMs)
    }

    private fun mp4MvhdDuration(bytes: ByteArray, box: Mp4Box): Long {
        val p = box.payloadStart
        if (p + 4 > box.end) return 0L
        val version = bytes.u8(p)
        return if (version == 1) {
            if (p + 32 > box.end) return 0L
            val timescale = bytes.u32be(p + 20)
            val duration = bytes.u64be(p + 24)
            if (timescale > 0 && duration > 0) duration * 1000L / timescale else 0L
        } else {
            if (p + 20 > box.end) return 0L
            val timescale = bytes.u32be(p + 12)
            val duration = bytes.u32be(p + 16)
            if (timescale > 0 && duration > 0) duration * 1000L / timescale else 0L
        }
    }

    private fun parseMp4Udta(bytes: ByteArray, udta: Mp4Box, tags: ParsedTagsMutable) {
        for (box in mp4Boxes(bytes, udta.payloadStart, udta.end)) {
            if (box.type == "meta") {
                parseMp4Meta(bytes, box.payloadStart, box.end, tags)
            }
        }
    }

    private fun parseMp4Meta(bytes: ByteArray, start: Int, end: Int, tags: ParsedTagsMutable) {
        // `meta` is a FullBox (4-byte version/flags) followed by children.
        var childrenStart = start + 4
        if (childrenStart > end) return
        val children = mp4Boxes(bytes, childrenStart, end)
        if (children.isEmpty()) {
            // Some writers omit the version/flags field.
            childrenStart = start
        }
        for (box in mp4Boxes(bytes, childrenStart, end)) {
            if (box.type == "ilst") parseMp4Ilst(bytes, box, tags)
        }
    }

    private fun parseMp4Ilst(bytes: ByteArray, ilst: Mp4Box, tags: ParsedTagsMutable) {
        for (item in mp4Boxes(bytes, ilst.payloadStart, ilst.end)) {
            val data = mp4Boxes(bytes, item.payloadStart, item.end).firstOrNull { it.type == "data" } ?: continue
            val p = data.payloadStart
            if (p + 8 > data.end) continue
            val typeIndicator = bytes.u32be(p).toInt()
            val valueStart = p + 8
            val valueEnd = data.end
            when (item.type) {
                "\u00A9nam" -> if (tags.title == null) tags.title = decodeMp4Text(bytes, valueStart, valueEnd, typeIndicator)
                "\u00A9ART" -> if (tags.artist == null) tags.artist = decodeMp4Text(bytes, valueStart, valueEnd, typeIndicator)
                "\u00A9alb" -> if (tags.album == null) tags.album = decodeMp4Text(bytes, valueStart, valueEnd, typeIndicator)
                "\u00A9lyr" -> if (tags.lyrics == null) tags.lyrics = decodeMp4Text(bytes, valueStart, valueEnd, typeIndicator)
                "covr" -> if (tags.coverBytes == null && valueEnd > valueStart) {
                    val data = bytes.copyOfRange(valueStart, valueEnd)
                    tags.coverBytes = data
                    tags.coverMime = when (typeIndicator) {
                        13 -> "image/jpeg"
                        14 -> "image/png"
                        else -> coverMime(data)
                    }
                }
            }
        }
    }

    private fun decodeMp4Text(bytes: ByteArray, start: Int, end: Int, typeIndicator: Int): String? {
        if (start >= end) return null
        val text = when (typeIndicator) {
            2 -> String(bytes, start, end - start, StandardCharsets.UTF_16BE)
            else -> bytes.decodeUtf8OrNull(start, end)
                ?: String(bytes, start, end - start, StandardCharsets.ISO_8859_1)
        }
        return text.trimEnd('\u0000').takeIf { it.isNotEmpty() }
    }

    // -----------------------------------------------------------------------
    // Ogg (Vorbis / Opus)
    // -----------------------------------------------------------------------

    internal data class OggPage(
        val start: Int,
        val end: Int,
        val headerType: Int,
        val granule: Long,
        val serial: Long,
        val sequence: Long,
        val segments: IntArray,
        val payloadStart: Int,
    )

    internal fun oggPages(bytes: ByteArray): List<OggPage> {
        val pages = ArrayList<OggPage>()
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
            for (s in segments) payloadLen += s
            val end = payloadStart + payloadLen
            if (end > bytes.size) break
            pages.add(OggPage(pos, end, headerType, granule, serial, sequence, segments, payloadStart))
            pos = end
        }
        return pages
    }

    private fun parseOgg(bytes: ByteArray): ParsedTags? {
        val pages = oggPages(bytes)
        if (pages.isEmpty()) return null
        val serial = pages.first().serial
        val packets = ArrayList<ByteArray>()
        val current = ByteArrayOutputStream()
        var lastGranule = -1L
        for (page in pages) {
            if (page.serial != serial) continue
            if (page.granule >= 0) lastGranule = page.granule
            var p = page.payloadStart
            for (seg in page.segments) {
                current.write(bytes, p, seg)
                p += seg
                if (seg < 255) {
                    packets.add(current.toByteArray())
                    current.reset()
                }
            }
        }
        if (packets.isEmpty()) return null
        val first = packets[0]
        val isOpus = first.size >= 8 && first.ascii(0, 8) == "OpusHead"
        val isVorbis = first.size >= 7 && first.u8(0) == 1 && first.ascii(1, 6) == "vorbis"
        if (!isOpus && !isVorbis) return null

        var sampleRate = 0
        var preSkip = 0
        if (isVorbis) {
            if (first.size >= 16) sampleRate = first.u32le(12).toInt()
        } else {
            sampleRate = 48000
            if (first.size >= 12) preSkip = first.u16le(10)
        }
        val tags = ParsedTagsMutable()
        if (packets.size >= 2) {
            val comment = packets[1]
            if (isVorbis && comment.size >= 7 && comment.u8(0) == 3 && comment.ascii(1, 6) == "vorbis") {
                parseVorbisComments(comment, 7, comment.size, tags)
            } else if (isOpus && comment.size >= 8 && comment.ascii(0, 8) == "OpusTags") {
                parseVorbisComments(comment, 8, comment.size, tags)
            }
        }
        var duration = 0L
        if (sampleRate > 0 && lastGranule > 0) {
            val granule = if (isOpus) (lastGranule - preSkip).coerceAtLeast(0) else lastGranule
            duration = granule * 1000L / sampleRate
        }
        return tags.toParsed(duration)
    }

    // -----------------------------------------------------------------------
    // WAV
    // -----------------------------------------------------------------------

    private fun parseWav(bytes: ByteArray): ParsedTags? {
        if (bytes.size < 12) return null
        if (bytes.ascii(0, 4) != "RIFF" || bytes.ascii(8, 4) != "WAVE") return null
        var byteRate = 0L
        var dataSize = 0L
        val info = Id3Fields()
        val id3 = Id3Fields()
        var sawId3 = false
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = bytes.ascii(pos, 4)
            val chunkSize = bytes.u32le(pos + 4)
            val dataStart = pos + 8
            if (chunkSize < 0) break
            val dataEnd = minOf(dataStart + chunkSize, bytes.size.toLong()).toInt()
            if (dataEnd < dataStart) break
            when (id) {
                "fmt " -> if (dataEnd - dataStart >= 12) {
                    byteRate = bytes.u32le(dataStart + 8)
                }
                "data" -> dataSize = chunkSize
                "id3 ", "ID3 " -> {
                    if (dataEnd - dataStart >= 3 && bytes.ascii(dataStart, 3) == "ID3") {
                        Id3.parseV2(bytes, dataStart, dataEnd)?.let { parsed ->
                            mergeId3(id3, parsed)
                            sawId3 = true
                        }
                    }
                }
                "LIST" -> if (dataEnd - dataStart >= 4 && bytes.ascii(dataStart, 4) == "INFO") {
                    parseRiffInfo(bytes, dataStart + 4, dataEnd, info)
                }
            }
            val next = dataStart.toLong() + chunkSize + (chunkSize and 1L)
            if (next <= pos || next > bytes.size) break
            pos = next.toInt()
        }
        val duration = if (byteRate > 0 && dataSize > 0) dataSize * 1000L / byteRate else 0L
        val fields = Id3Fields()
        if (sawId3) {
            mergeId3(fields, id3)
        } else {
            mergeId3Missing(fields, info)
        }
        return ParsedTags(
            title = fields.title,
            artist = fields.artist,
            album = fields.album,
            durationMs = duration,
            lyrics = fields.lyrics,
            coverBytes = fields.coverBytes,
            coverMime = fields.coverMime,
        )
    }

    private fun parseRiffInfo(bytes: ByteArray, start: Int, end: Int, out: Id3Fields) {
        var pos = start
        while (pos + 8 <= end) {
            val id = bytes.ascii(pos, 4)
            val size = bytes.u32le(pos + 4).toInt()
            val dataStart = pos + 8
            val dataEnd = minOf(dataStart + size, end)
            if (size < 0 || dataEnd < dataStart) break
            val text = bytes.decodeUtf8OrNull(dataStart, dataEnd)
                ?: String(bytes, dataStart, dataEnd - dataStart, Id3.legacyCharset)
            val trimmed = text.trimEnd('\u0000').trim()
            if (trimmed.isNotEmpty()) {
                when (id) {
                    "INAM" -> if (out.title == null) out.title = trimmed
                    "IART" -> if (out.artist == null) out.artist = trimmed
                    "IPRD" -> if (out.album == null) out.album = trimmed
                }
            }
            val next = dataStart + size + (size and 1)
            if (next <= pos) break
            pos = next
        }
    }

    private fun mergeId3(target: Id3Fields, source: Id3Fields) {
        if (target.title == null) target.title = source.title
        if (target.artist == null) target.artist = source.artist
        if (target.album == null) target.album = source.album
        if (target.lyrics == null) target.lyrics = source.lyrics
        if (target.coverBytes == null) {
            target.coverBytes = source.coverBytes
            target.coverMime = source.coverMime
        }
    }

    private fun mergeId3Missing(target: Id3Fields, source: Id3Fields) {
        if (target.title == null) target.title = source.title
        if (target.artist == null) target.artist = source.artist
        if (target.album == null) target.album = source.album
    }
}
