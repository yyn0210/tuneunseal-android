package com.janeluo.tuneunseal.library

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Repair tag text that was decoded as ISO-8859-1 while the original frame
 * bytes were actually UTF-8 or GBK.
 *
 * Direct Kotlin port of desktop v0.6.1 `library.rs::repair_tag_text`:
 * some ID3v2.3 writers (notably Windows media tools) set the ISO-8859-1
 * encoding byte for Chinese text, producing mojibake such as `³å¿ªÒ»ÇÐ`.
 * Only text made entirely of code points <= 0xFF with at least two high bytes
 * is considered; valid UTF-8 with CJK wins, otherwise wide GBK byte pairs are
 * decoded as GBK when CJK appears. Short accented Latin words such as
 * "Ångström" stay unchanged.
 */
fun repairTagText(text: String): String {
    if (text.none { it in '\u0080'..'\u00FF' }) return text
    val bytes = ByteArray(text.length)
    for (i in text.indices) {
        val code = text[i].code
        if (code > 0xFF) return text
        bytes[i] = code.toByte()
    }
    if (bytes.count { (it.toInt() and 0xFF) >= 0x80 } < 2) return text
    decodeStrict(bytes, StandardCharsets.UTF_8)?.let { decoded ->
        if (containsCjk(decoded)) return decoded
    }
    if (isWideGbk(bytes)) {
        val decoded = decodeStrict(bytes, gbkCharset())
        if (decoded != null && containsCjk(decoded)) return decoded
    }
    return text
}

/** CJK unified ideographs and extension A (desktop `contains_cjk`). */
fun containsCjk(text: String): Boolean =
    text.any { it in '\u3400'..'\u4DBF' || it in '\u4E00'..'\u9FFF' }

/**
 * GBK/GB2312 Chinese text uses two bytes that are both >= 0x80 for the common
 * CJK range. Requiring that keeps short Latin-1 words with accents from being
 * reinterpreted as GBK pairs (desktop `is_wide_gbk`).
 */
fun isWideGbk(bytes: ByteArray): Boolean {
    var i = 0
    while (i < bytes.size) {
        val byte = bytes[i].toInt() and 0xFF
        if (byte < 0x80) {
            i += 1
            continue
        }
        if (i + 1 >= bytes.size) return false
        val next = bytes[i + 1].toInt() and 0xFF
        if (byte < 0x81 || next < 0x80) return false
        i += 2
    }
    return true
}

private fun gbkCharset(): Charset = Charset.forName("GBK")

private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = try {
    charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString()
} catch (_: CharacterCodingException) {
    null
} catch (_: UnsupportedOperationException) {
    null
}
