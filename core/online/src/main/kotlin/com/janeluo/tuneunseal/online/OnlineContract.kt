package com.janeluo.tuneunseal.online

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

const val DEFAULT_SEARCH_LIMIT: Int = 20
const val MAX_SEARCH_LIMIT: Int = 50
const val MAX_QUERY_CHARS: Int = 200
const val MAX_TRACK_ID_CHARS: Int = 128
const val MAX_TEXT_CHARS: Int = 256
const val MAX_FORMAT_CHARS: Int = 16
const val MAX_URL_CHARS: Int = 2048
const val MAX_REASON_CHARS: Int = 64
const val MAX_PLUGIN_DATA_BYTES: Int = 64 * 1024

/**
 * `online-search` capability v1 JSON contract and host-side validation
 * (desktop `plugins/online_search.rs` parity).
 */
object OnlineContract {

    /** Build validated `search` params for a plugin call. */
    fun buildSearchParams(query: String, limit: Int): JsonObject {
        val trimmed = rustTrim(query)
        val len = codePointCount(trimmed)
        if (len == 0) throw OnlineException("搜索关键词不能为空")
        if (len > MAX_QUERY_CHARS) {
            throw OnlineException("搜索关键词过长（最多 $MAX_QUERY_CHARS 个字符）")
        }
        val normalizedLimit = if (limit == 0) DEFAULT_SEARCH_LIMIT else minOf(limit, MAX_SEARCH_LIMIT)
        return buildJsonObject {
            put("query", trimmed)
            put("limit", normalizedLimit)
        }
    }

    /** Validate `search` params (mirrors the contract documented for plugins). */
    fun parseSearchParams(value: JsonElement): SearchParams {
        val obj = value as? JsonObject
            ?: throw OnlineException("search 参数必须是 JSON 对象")
        val queryElement = obj["query"]
        val query = (queryElement as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw OnlineException("search 参数缺少字符串字段 query")
        val trimmed = rustTrim(query)
        val len = codePointCount(trimmed)
        if (len == 0 || len > MAX_QUERY_CHARS) {
            throw OnlineException("query 长度必须在 1-$MAX_QUERY_CHARS 个字符之间")
        }
        val limitElement = obj["limit"]
        val limit = when {
            limitElement == null || limitElement is JsonNull -> DEFAULT_SEARCH_LIMIT
            else -> {
                val n = (limitElement as? JsonPrimitive)?.takeIf { !it.isString }?.content
                    ?.takeIf { it.matches(Regex("\\d+")) }?.toLongOrNull()
                if (n == null || n < 1L || n > MAX_SEARCH_LIMIT.toLong()) {
                    throw OnlineException("limit 必须是 1-$MAX_SEARCH_LIMIT 之间的整数")
                }
                n.toInt()
            }
        }
        return SearchParams(trimmed, limit)
    }

    /**
     * Validate `{"tracks":[...]}` returned by `search`; fills `source_id` with
     * `pluginId` and rejects oversized track lists, overlong strings and
     * non-http(s) URLs.
     */
    fun parseSearchResponse(
        value: JsonElement,
        pluginId: String,
        limit: Int,
    ): List<PluginTrack> = parseSearchResponseWithPolicy(value, pluginId, limit, false)

    internal fun parseSearchResponseWithPolicy(
        value: JsonElement,
        pluginId: String,
        limit: Int,
        allowPrivateNetwork: Boolean,
    ): List<PluginTrack> {
        val obj = value as? JsonObject
            ?: throw OnlineException("search 响应必须是 JSON 对象")
        val tracksValue = obj["tracks"]
            ?: throw OnlineException("search 响应缺少 tracks 数组")
        val items = tracksValue as? JsonArray
            ?: throw OnlineException("search 响应的 tracks 必须是数组")
        val maxTracks = if (limit == 0) DEFAULT_SEARCH_LIMIT else minOf(limit, MAX_SEARCH_LIMIT)
        if (items.size > maxTracks) {
            throw OnlineException("插件返回的曲目数量 ${items.size} 超过上限 $maxTracks")
        }
        val tracks = ArrayList<PluginTrack>(items.size)
        for ((index, item) in items.withIndex()) {
            val parsed = try {
                parsePluginTrack(item)
            } catch (e: OnlineException) {
                throw OnlineException("第 ${index + 1} 条曲目格式无效：${e.message}")
            }
            val validated = try {
                validateTrack(parsed, pluginId, allowPrivateNetwork)
            } catch (e: OnlineException) {
                throw OnlineException("第 ${index + 1} 条曲目无效：${e.message}")
            }
            tracks.add(validated)
        }
        return tracks
    }

    /** Validate one track and overwrite `source_id` with the host-provided plugin id. */
    fun validateTrack(
        track: PluginTrack,
        pluginId: String,
        allowPrivateNetwork: Boolean = false,
    ): PluginTrack {
        validateTrackId(track.id)
        validateText("title", track.title, allowEmpty = false, maxChars = MAX_TEXT_CHARS)
        validateText("artist", track.artist, allowEmpty = true, maxChars = MAX_TEXT_CHARS)
        validateText("album", track.album, allowEmpty = true, maxChars = MAX_TEXT_CHARS)
        validateText("format", track.format, allowEmpty = false, maxChars = MAX_FORMAT_CHARS)
        if (!track.format.all { isAsciiAlphanumeric(it) || it == '-' || it == '_' }) {
            throw OnlineException("format 只能包含字母、数字、连字符和下划线：${track.format}")
        }
        track.coverUrl?.let { validateUrl("cover_url", it, allowPrivateNetwork) }
        track.streamUrl?.let { validateUrl("stream_url", it, allowPrivateNetwork) }
        track.hiddenReason?.let {
            validateText("hidden_reason", it, allowEmpty = false, maxChars = MAX_REASON_CHARS)
        }
        track.pluginData?.let { data ->
            val encoded = try {
                Json.encodeToString(JsonElement.serializer(), data)
            } catch (e: Exception) {
                throw OnlineException("plugin_data 无法序列化：${e.message ?: e.javaClass.simpleName}")
            }
            val size = encoded.toByteArray(Charsets.UTF_8).size
            if (size > MAX_PLUGIN_DATA_BYTES) {
                throw OnlineException("plugin_data 过大（$size 字节，上限 $MAX_PLUGIN_DATA_BYTES 字节）")
            }
        }
        return track.copy(sourceId = pluginId)
    }

    /** Host-side URL validation: http/https up to 2048 chars, no local/private hosts. */
    fun validateUrl(field: String, url: String, allowPrivateNetwork: Boolean = false) {
        val length = codePointCount(url)
        if (length < 1 || length > MAX_URL_CHARS) {
            throw OnlineException("$field 无效：长度必须为 1-$MAX_URL_CHARS 个字符")
        }
        if (url.any { Character.isISOControl(it) || isUnicodeWhitespace(it) }) {
            throw OnlineException("$field 无效：不能包含空白或控制字符")
        }
        val parsed = url.toHttpUrlOrNull()
        if (parsed == null || parsed.host.isEmpty()) {
            throw OnlineException("$field 无效：仅允许 http 或 https 地址")
        }
        // Keep the bracketed form for IPv6 literals like Rust's `host_str()`.
        val hostText = if (parsed.host.contains(':')) "[${parsed.host}]" else parsed.host
        if (!allowPrivateNetwork && OnlineNetGuard.isBlockedHostName(parsed.host)) {
            throw OnlineException("$field 无效：禁止访问本机、内网或链路本地地址：$hostText")
        }
    }

    /** Build validated `resolve` params from a track. */
    fun buildResolveParams(track: PluginTrack): JsonObject = buildJsonObject {
        put("track", pluginTrackToJson(track))
    }

    /** Parse and validate `{"track":{...}}` passed to `resolve`. */
    fun parseResolveParams(value: JsonElement, pluginId: String): PluginTrack {
        val obj = value as? JsonObject
            ?: throw OnlineException("resolve 参数必须是 JSON 对象")
        val trackValue = obj["track"]
            ?: throw OnlineException("resolve 参数缺少 track 对象")
        if (trackValue !is JsonObject) {
            throw OnlineException("resolve 参数的 track 必须是对象")
        }
        val parsed = try {
            parsePluginTrack(trackValue)
        } catch (e: OnlineException) {
            throw OnlineException("resolve 参数的 track 格式无效：${e.message}")
        }
        return try {
            validateTrack(parsed, pluginId, allowPrivateNetwork = false)
        } catch (e: OnlineException) {
            throw OnlineException("resolve 参数的 track 无效：${e.message}")
        }
    }

    /** Validate `resolve` response `{"stream_url","format","size_bytes","cover_url"}`. */
    fun parseResolveResponse(value: JsonElement): ResolveResult =
        parseResolveResponseWithPolicy(value, false)

    internal fun parseResolveResponseWithPolicy(
        value: JsonElement,
        allowPrivateNetwork: Boolean,
    ): ResolveResult {
        val obj = value as? JsonObject
            ?: throw OnlineException("resolve 响应必须是 JSON 对象")
        val streamUrl = parseOptionalUrl(obj["stream_url"], "stream_url", allowPrivateNetwork)
        val coverUrl = parseOptionalUrl(obj["cover_url"], "cover_url", allowPrivateNetwork)
        val formatElement = obj["format"]
        val format = when {
            formatElement == null || formatElement is JsonNull -> null
            else -> {
                val primitive = formatElement as? JsonPrimitive
                if (primitive == null || !primitive.isString) {
                    throw OnlineException("resolve 响应的 format 必须是字符串")
                }
                val s = primitive.content
                if (rustTrim(s).isEmpty() || codePointCount(s) > MAX_FORMAT_CHARS) {
                    throw OnlineException("resolve 响应的 format 长度必须为 1-$MAX_FORMAT_CHARS 个字符")
                }
                if (!s.all { isAsciiAlphanumeric(it) || it == '-' || it == '_' }) {
                    throw OnlineException("resolve 响应的 format 无效：$s")
                }
                s
            }
        }
        val sizeElement = obj["size_bytes"]
        val sizeBytes = when {
            sizeElement == null || sizeElement is JsonNull -> null
            else -> parseUnsignedLong(sizeElement)
                ?: throw OnlineException("resolve 响应的 size_bytes 必须是非负整数")
        }
        return ResolveResult(streamUrl, format, sizeBytes, coverUrl)
    }

    fun ensureOnlineSearchCapability(pluginId: String, hasCapability: Boolean) {
        if (!hasCapability) {
            throw OnlineException("插件 $pluginId 未声明 online-search 能力")
        }
    }

    // -----------------------------------------------------------------------
    // JSON conversions
    // -----------------------------------------------------------------------

    fun pluginTrackToJson(track: PluginTrack): JsonObject = buildJsonObject {
        put("id", track.id)
        put("title", track.title)
        put("artist", track.artist)
        put("album", track.album)
        put("duration_ms", track.durationMs)
        put("format", track.format)
        put("size_bytes", track.sizeBytes)
        track.coverUrl?.let { put("cover_url", it) }
        track.streamUrl?.let { put("stream_url", it) }
        put("playable", track.playable)
        track.hiddenReason?.let { put("hidden_reason", it) }
        track.pluginData?.let { put("plugin_data", it) }
        put("source_id", track.sourceId)
    }

    fun onlineTrackToPluginTrack(track: OnlineTrack): PluginTrack = PluginTrack(
        id = track.id,
        title = track.title,
        artist = track.artist,
        album = track.album,
        durationMs = track.durationMs,
        format = track.format,
        sizeBytes = track.sizeBytes,
        coverUrl = track.coverUrl,
        streamUrl = track.streamUrl,
        playable = track.playable,
        hiddenReason = when (track.hiddenReason) {
            HiddenReason.TRIAL_CLIP -> "trial_clip"
            HiddenReason.NO_LINK -> "no_link"
            null -> null
        },
        pluginData = track.pluginData,
        sourceId = track.sourceId,
    )

    /** Parse one plugin track object with serde-like defaults and errors. */
    fun parsePluginTrack(element: JsonElement): PluginTrack {
        val obj = element as? JsonObject
            ?: throw OnlineException("invalid type: expected a JSON object")
        val id = requiredString(obj, "id")
        val title = requiredString(obj, "title")
        val artist = optionalString(obj, "artist") ?: ""
        val album = optionalString(obj, "album") ?: ""
        val durationMs = optionalUnsigned(obj, "duration_ms") ?: 0L
        val format = optionalString(obj, "format") ?: ""
        val sizeBytes = optionalUnsigned(obj, "size_bytes") ?: 0L
        val coverUrl = optionalNullableString(obj, "cover_url")
        val streamUrl = optionalNullableString(obj, "stream_url")
        val playable = when (val v = obj["playable"]) {
            null -> true
            is JsonPrimitive -> v.takeIf { !it.isString }?.booleanOrNull
                ?: throw OnlineException("invalid type for field `playable`: expected boolean")
            else -> throw OnlineException("invalid type for field `playable`: expected boolean")
        }
        val hiddenReason = optionalNullableString(obj, "hidden_reason")
        val pluginData = obj["plugin_data"]?.takeIf { it !is JsonNull }
        val sourceId = optionalString(obj, "source_id") ?: ""
        return PluginTrack(
            id = id,
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            format = format,
            sizeBytes = sizeBytes,
            coverUrl = coverUrl,
            streamUrl = streamUrl,
            playable = playable,
            hiddenReason = hiddenReason,
            pluginData = pluginData,
            sourceId = sourceId,
        )
    }

    private fun requiredString(obj: JsonObject, field: String): String {
        val value = obj[field] ?: throw OnlineException("missing field `$field`")
        val primitive = value as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            throw OnlineException("invalid type for field `$field`: expected string")
        }
        return primitive.content
    }

    private fun optionalString(obj: JsonObject, field: String): String? {
        val value = obj[field] ?: return null
        if (value is JsonNull) {
            throw OnlineException("invalid type for field `$field`: expected string")
        }
        val primitive = value as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            throw OnlineException("invalid type for field `$field`: expected string")
        }
        return primitive.content
    }

    private fun optionalNullableString(obj: JsonObject, field: String): String? {
        val value = obj[field] ?: return null
        if (value is JsonNull) return null
        val primitive = value as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            throw OnlineException("invalid type for field `$field`: expected string or null")
        }
        return primitive.content
    }

    private fun optionalUnsigned(obj: JsonObject, field: String): Long? {
        val value = obj[field] ?: return null
        if (value is JsonNull) {
            throw OnlineException("invalid type for field `$field`: expected u64")
        }
        return parseUnsignedLong(value)
            ?: throw OnlineException("invalid type for field `$field`: expected u64")
    }

    private fun parseUnsignedLong(value: JsonElement): Long? {
        val primitive = value as? JsonPrimitive ?: return null
        if (primitive.isString) return null
        val content = primitive.content
        if (!content.matches(Regex("\\d+"))) return null
        return content.toLongOrNull()?.takeIf { it >= 0L }
    }

    private fun parseOptionalUrl(
        value: JsonElement?,
        field: String,
        allowPrivateNetwork: Boolean,
    ): String? {
        if (value == null || value is JsonNull) return null
        val primitive = value as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            throw OnlineException("resolve 响应的 $field 必须是字符串或 null")
        }
        val s = primitive.content
        try {
            validateUrl(field, s, allowPrivateNetwork)
        } catch (e: OnlineException) {
            throw OnlineException("resolve 响应的 ${e.message}")
        }
        return s
    }

    // -----------------------------------------------------------------------
    // Text helpers (Rust semantics)
    // -----------------------------------------------------------------------

    private fun validateTrackId(id: String) {
        if (rustTrim(id).isEmpty()) throw OnlineException("id 不能为空")
        if (codePointCount(id) > MAX_TRACK_ID_CHARS) {
            throw OnlineException("id 过长（最多 $MAX_TRACK_ID_CHARS 个字符）")
        }
        if (id.any { Character.isISOControl(it) }) {
            throw OnlineException("id 不能包含控制字符")
        }
    }

    private fun validateText(field: String, value: String, allowEmpty: Boolean, maxChars: Int) {
        if (!allowEmpty && rustTrim(value).isEmpty()) {
            throw OnlineException("$field 不能为空")
        }
        if (codePointCount(value) > maxChars) {
            throw OnlineException("$field 过长（最多 $maxChars 个字符）")
        }
        if (value.any { Character.isISOControl(it) && it != '\n' && it != '\t' }) {
            throw OnlineException("$field 不能包含控制字符")
        }
    }

    internal fun codePointCount(text: String): Int = text.codePointCount(0, text.length)

    internal fun isAsciiAlphanumeric(ch: Char): Boolean =
        ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9'

    internal fun rustTrim(text: String): String {
        var start = 0
        var end = text.length
        while (start < end && isUnicodeWhitespace(text[start])) start++
        while (end > start && isUnicodeWhitespace(text[end - 1])) end--
        return text.substring(start, end)
    }

    internal fun asciiLowercase(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            sb.append(if (ch in 'A'..'Z') ch + 32 else ch)
        }
        return sb.toString()
    }
}
