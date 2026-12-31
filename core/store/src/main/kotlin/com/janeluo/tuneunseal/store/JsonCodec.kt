package com.janeluo.tuneunseal.store

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Raised when persisted JSON does not match the desktop v0.6.1 schema. */
internal class JsonDecodeException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Shared JSON configuration and strict reader helpers.
 *
 * The codecs are written on top of `kotlinx-serialization-json`'s tree API so
 * their semantics match desktop serde exactly:
 * - unknown object fields are ignored;
 * - missing fields that use `#[serde(default)]` fall back to the desktop
 *   default, required fields fail (which triggers `.corrupt` recovery);
 * - wrong types, unknown enum values, negative values for unsigned integers
 *   and wrong fixed-array lengths fail instead of being coerced.
 *
 * `kotlinx-serialization-json` is already used by `core:plugin-host`; no new
 * third-party dependency is introduced.
 */
internal object JsonCodec {

    /** Pretty printer matching serde_json's 2-space indentation. */
    @OptIn(ExperimentalSerializationApi::class)
    val pretty: Json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        allowTrailingComma = false
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    fun parse(text: String): JsonElement {
        // kotlinx's tree parser accepts non-standard bare literals (for example
        // `{"theme": dark}` or `01`) even with `isLenient = false`. Validate the
        // RFC 8259 grammar first so invalid JSON is treated exactly like desktop
        // serde_json: corrupt backup + defaults.
        StrictJson.validate(text)
        return pretty.parseToJsonElement(text)
    }

    fun encode(element: JsonElement): String = pretty.encodeToString(JsonElement.serializer(), element)
}

/**
 * Minimal strict RFC 8259 syntax validator (desktop serde_json equivalent).
 * Only validates; the tree is produced by kotlinx-serialization-json.
 */
private object StrictJson {
    private const val MAX_DEPTH = 128

    fun validate(text: String) {
        val scanner = Scanner(text)
        scanner.skipWhitespace()
        scanner.value(0)
        scanner.skipWhitespace()
        if (!scanner.atEnd()) scanner.fail("JSON 末尾存在多余内容")
    }

    private class Scanner(private val text: String) {
        private var pos = 0
        private val length = text.length

        fun atEnd(): Boolean = pos >= length

        fun fail(message: String): Nothing = throw JsonDecodeException("非法 JSON：$message")

        fun skipWhitespace() {
            while (pos < length) {
                when (text[pos]) {
                    ' ', '\t', '\n', '\r' -> pos += 1
                    else -> return
                }
            }
        }

        private fun peek(): Char = if (pos < length) text[pos] else '\u0000'

        private fun expect(c: Char) {
            if (pos >= length || text[pos] != c) fail("期望 '$c'")
            pos += 1
        }

        private fun expectLiteral(literal: String) {
            if (!text.startsWith(literal, pos)) fail("非法字面量")
            pos += literal.length
        }

        fun value(depth: Int) {
            skipWhitespace()
            if (pos >= length) fail("意外的结尾")
            when (val c = text[pos]) {
                '{' -> {
                    checkDepth(depth)
                    objectBody(depth + 1)
                }
                '[' -> {
                    checkDepth(depth)
                    arrayBody(depth + 1)
                }
                '"' -> string()
                't' -> expectLiteral("true")
                'f' -> expectLiteral("false")
                'n' -> expectLiteral("null")
                '-', in '0'..'9' -> number()
                else -> fail("非法字符 '$c'")
            }
        }

        private fun checkDepth(depth: Int) {
            if (depth > MAX_DEPTH) fail("嵌套层级过深")
        }

        private fun objectBody(depth: Int) {
            pos += 1 // '{'
            skipWhitespace()
            if (peek() == '}') {
                pos += 1
                return
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') fail("对象键必须是字符串")
                string()
                skipWhitespace()
                expect(':')
                value(depth)
                skipWhitespace()
                when (peek()) {
                    ',' -> {
                        pos += 1
                        skipWhitespace()
                        if (peek() == '}') fail("不允许尾随逗号")
                    }
                    '}' -> {
                        pos += 1
                        return
                    }
                    else -> fail("对象中期望 ',' 或 '}'")
                }
            }
        }

        private fun arrayBody(depth: Int) {
            pos += 1 // '['
            skipWhitespace()
            if (peek() == ']') {
                pos += 1
                return
            }
            while (true) {
                value(depth)
                skipWhitespace()
                when (peek()) {
                    ',' -> {
                        pos += 1
                        skipWhitespace()
                        if (peek() == ']') fail("不允许尾随逗号")
                    }
                    ']' -> {
                        pos += 1
                        return
                    }
                    else -> fail("数组中期望 ',' 或 ']'")
                }
            }
        }

        private fun string() {
            pos += 1 // opening quote
            while (pos < length) {
                val c = text[pos]
                if (c == '"') {
                    pos += 1
                    return
                }
                if (c < ' ') fail("字符串中包含未转义控制字符")
                if (c == '\\') {
                    pos += 1
                    if (pos >= length) fail("转义不完整")
                    when (val esc = text[pos]) {
                        '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> pos += 1
                        'u' -> {
                            if (pos + 4 >= length) fail("\\u 转义不完整")
                            for (i in 1..4) {
                                val h = text[pos + i]
                                if (h !in '0'..'9' && h !in 'a'..'f' && h !in 'A'..'F') {
                                    fail("\\u 转义非法")
                                }
                            }
                            pos += 5
                        }
                        else -> fail("非法转义 \\$esc")
                    }
                } else {
                    pos += 1
                }
            }
            fail("字符串未闭合")
        }

        private fun number() {
            if (peek() == '-') pos += 1
            if (pos >= length) fail("数字不完整")
            when (peek()) {
                '0' -> {
                    pos += 1
                    // Leading zeros like 01 are invalid JSON.
                    if (pos < length && text[pos] in '0'..'9') fail("数字不能有前导零")
                }
                in '1'..'9' -> {
                    pos += 1
                    while (pos < length && text[pos] in '0'..'9') pos += 1
                }
                else -> fail("数字非法")
            }
            if (pos < length && text[pos] == '.') {
                pos += 1
                if (pos >= length || text[pos] !in '0'..'9') fail("小数点后缺少数字")
                while (pos < length && text[pos] in '0'..'9') pos += 1
            }
            if (pos < length && (text[pos] == 'e' || text[pos] == 'E')) {
                pos += 1
                if (pos < length && (text[pos] == '+' || text[pos] == '-')) pos += 1
                if (pos >= length || text[pos] !in '0'..'9') fail("指数缺少数字")
                while (pos < length && text[pos] in '0'..'9') pos += 1
            }
        }
    }
}

private val INTEGER_PATTERN = Regex("""^-?(0|[1-9][0-9]*)$""")

internal fun JsonElement.asObject(context: String): JsonObject =
    this as? JsonObject ?: throw JsonDecodeException("$context: 期望 JSON 对象")

internal fun JsonElement.asArray(context: String): JsonArray =
    this as? JsonArray ?: throw JsonDecodeException("$context: 期望 JSON 数组")

internal fun JsonElement.asStringValue(context: String): String {
    if (this is JsonNull || this !is JsonPrimitive || !isString) {
        throw JsonDecodeException("$context: 期望字符串")
    }
    return content
}

internal fun JsonElement.asBooleanValue(context: String): Boolean {
    if (this is JsonNull || this !is JsonPrimitive || isString) {
        throw JsonDecodeException("$context: 期望布尔值")
    }
    return when (content) {
        "true" -> true
        "false" -> false
        else -> throw JsonDecodeException("$context: 期望布尔值")
    }
}

internal fun JsonElement.asDoubleValue(context: String): Double {
    if (this is JsonNull || this !is JsonPrimitive || isString) {
        throw JsonDecodeException("$context: 期望数字")
    }
    val value = content.toDoubleOrNull()
    if (value == null || !value.isFinite()) {
        throw JsonDecodeException("$context: 期望数字")
    }
    return value
}

/** Strict JSON integer (no fraction, no exponent, not a string). */
internal fun JsonElement.asIntegerOrNull(): Long? {
    if (this is JsonNull || this !is JsonPrimitive || isString) return null
    if (!INTEGER_PATTERN.matches(content)) return null
    return content.toLongOrNull()
}

/**
 * Unsigned integer (`u64` in the desktop schema): must be a non-negative JSON
 * integer. Values larger than [Long.MAX_VALUE] are clamped to [Long.MAX_VALUE]
 * so a huge timestamp can never crash decoding.
 */
internal fun JsonElement.asUInt64Value(context: String): Long {
    if (this is JsonNull || this !is JsonPrimitive || isString) {
        throw JsonDecodeException("$context: 期望非负整数")
    }
    if (!INTEGER_PATTERN.matches(content)) {
        throw JsonDecodeException("$context: 期望非负整数")
    }
    if (content.startsWith("-")) {
        throw JsonDecodeException("$context: 期望非负整数")
    }
    // Values above u64::MAX are out of range for serde's unsigned types and
    // must fail (corrupt backup + default) instead of being clamped silently.
    val unsigned = content.toULongOrNull()
        ?: throw JsonDecodeException("$context: 超出 u64 范围")
    return if (unsigned > Long.MAX_VALUE.toULong()) Long.MAX_VALUE else unsigned.toLong()
}

/** Unsigned 32-bit integer; values above [Int.MAX_VALUE] clamp to [Int.MAX_VALUE]. */
internal fun JsonElement.asUInt32Value(context: String): Int {
    val raw = asUInt64Value(context)
    if (raw > 0xFFFF_FFFFL) throw JsonDecodeException("$context: 超出 u32 范围")
    return if (raw > Int.MAX_VALUE) Int.MAX_VALUE else raw.toInt()
}

internal fun JsonElement.asIntValue(context: String): Int {
    val value = asIntegerOrNull() ?: throw JsonDecodeException("$context: 期望整数")
    if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) {
        throw JsonDecodeException("$context: 超出范围")
    }
    return value.toInt()
}

// ---------------------------------------------------------------------------
// JsonObject field readers (missing vs. explicit null vs. wrong type)
// ---------------------------------------------------------------------------

internal fun JsonObject.requiredString(name: String, context: String): String {
    val element = this[name] ?: throw JsonDecodeException("$context.$name: 缺少字段")
    return element.asStringValue("$context.$name")
}

internal fun JsonObject.stringOrDefault(name: String, default: String, context: String): String {
    val element = this[name] ?: return default
    return element.asStringValue("$context.$name")
}

/** Missing or explicit `null` both decode to `null`; other types fail. */
internal fun JsonObject.nullableString(name: String, context: String): String? {
    val element = this[name] ?: return null
    if (element is JsonNull) return null
    return element.asStringValue("$context.$name")
}

internal fun JsonObject.booleanOrDefault(name: String, default: Boolean, context: String): Boolean {
    val element = this[name] ?: return default
    return element.asBooleanValue("$context.$name")
}

internal fun JsonObject.doubleOrDefault(name: String, default: Double, context: String): Double {
    val element = this[name] ?: return default
    return element.asDoubleValue("$context.$name")
}

internal fun JsonObject.uint64OrDefault(name: String, default: Long, context: String): Long {
    val element = this[name] ?: return default
    return element.asUInt64Value("$context.$name")
}

internal fun JsonObject.uint32OrDefault(name: String, default: Int, context: String): Int {
    val element = this[name] ?: return default
    return element.asUInt32Value("$context.$name")
}

internal fun JsonObject.stringListOrDefault(
    name: String,
    default: List<String>,
    context: String,
): List<String> {
    val element = this[name] ?: return default
    val array = element.asArray("$context.$name")
    return array.mapIndexed { index, item -> item.asStringValue("$context.$name[$index]") }
}

internal fun JsonObject.objectOrNull(name: String, context: String): JsonObject? {
    val element = this[name] ?: return null
    if (element is JsonNull) return null
    return element.asObject("$context.$name")
}

internal fun JsonObject.elementOrNull(name: String): JsonElement? = this[name]
