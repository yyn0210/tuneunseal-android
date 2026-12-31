package com.janeluo.tuneunseal.library

/** Bounds-checked primitive readers for tag containers. */
internal fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xFF

internal fun ByteArray.u16le(offset: Int): Int =
    u8(offset) or (u8(offset + 1) shl 8)

internal fun ByteArray.u16be(offset: Int): Int =
    (u8(offset) shl 8) or u8(offset + 1)

internal fun ByteArray.u24be(offset: Int): Int =
    (u8(offset) shl 16) or (u8(offset + 1) shl 8) or u8(offset + 2)

internal fun ByteArray.u32be(offset: Int): Long =
    (u8(offset).toLong() shl 24) or
        (u8(offset + 1).toLong() shl 16) or
        (u8(offset + 2).toLong() shl 8) or
        u8(offset + 3).toLong()

internal fun ByteArray.s32be(offset: Int): Int = u32be(offset).toInt()

internal fun ByteArray.u64be(offset: Int): Long =
    (u32be(offset) shl 32) or u32be(offset + 4)

internal fun ByteArray.u32le(offset: Int): Long =
    u8(offset).toLong() or
        (u8(offset + 1).toLong() shl 8) or
        (u8(offset + 2).toLong() shl 16) or
        (u8(offset + 3).toLong() shl 24)

internal fun ByteArray.u64le(offset: Int): Long =
    u32le(offset) or (u32le(offset + 4) shl 32)

internal fun ByteArray.ascii(offset: Int, length: Int): String {
    val chars = CharArray(length)
    for (i in 0 until length) chars[i] = u8(offset + i).toChar()
    return String(chars)
}

/** Syncsafe 28-bit integer used by ID3v2 tag/frame sizes. */
internal fun ByteArray.syncsafe(offset: Int): Int =
    ((u8(offset) and 0x7F) shl 21) or
        ((u8(offset + 1) and 0x7F) shl 14) or
        ((u8(offset + 2) and 0x7F) shl 7) or
        (u8(offset + 3) and 0x7F)

internal fun ByteArray.percentEncoded(index: Int, length: Int): String =
    String(this, index, length, Charsets.ISO_8859_1)

internal fun ByteArray.decodeUtf8OrNull(start: Int, end: Int): String? {
    if (start < 0 || end > size || start > end) return null
    return try {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        decoder.decode(java.nio.ByteBuffer.wrap(this, start, end - start)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
        null
    }
}
