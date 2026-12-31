package com.janeluo.tuneunseal.store

import com.janeluo.tuneunseal.model.EQ_BAND_COUNT
import com.janeluo.tuneunseal.model.FileGrant
import com.janeluo.tuneunseal.model.GrantMode
import com.janeluo.tuneunseal.model.LibraryData
import com.janeluo.tuneunseal.model.ONLINE_LIMIT_DEFAULT
import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.Playlist
import com.janeluo.tuneunseal.model.PluginGrants
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.model.SessionState
import com.janeluo.tuneunseal.model.Settings
import com.janeluo.tuneunseal.model.ThemeMode
import com.janeluo.tuneunseal.model.Track
import com.janeluo.tuneunseal.model.clampLyricOffset
import com.janeluo.tuneunseal.model.normalizeEqGains
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * JSON field-level codecs for every persisted schema.
 *
 * Field names, field order, defaults and failure modes mirror the desktop
 * v0.6.1 serde definitions (`settings.json`, `library.json`, `playlists.json`,
 * `favorites.json`, `history.json`, `session.json`, `lyric_offsets.json`,
 * `plugin-config/<id>.json`, `plugin-permissions/<id>.json`). Encoding emits
 * all struct fields (including `null` for absent options) in declaration
 * order and pretty-prints with two spaces, matching `serde_json`.
 */
internal object ModelJson {

    // -----------------------------------------------------------------------
    // Small builders
    // -----------------------------------------------------------------------

    private fun str(value: String): JsonPrimitive = JsonPrimitive(value)
    private fun bool(value: Boolean): JsonPrimitive = JsonPrimitive(value)
    private fun num(value: Long): JsonPrimitive = JsonPrimitive(value)
    private fun num(value: Int): JsonPrimitive = JsonPrimitive(value)
    private fun dbl(value: Double): JsonPrimitive = JsonPrimitive(value)
    private fun nullable(value: String?): JsonElement = if (value == null) JsonNull else JsonPrimitive(value)
    private fun strings(values: List<String>): JsonArray = JsonArray(values.map { JsonPrimitive(it) })
    private fun obj(vararg pairs: Pair<String, JsonElement>): JsonObject = JsonObject(linkedMapOf(*pairs))

    // -----------------------------------------------------------------------
    // settings.json
    // -----------------------------------------------------------------------

    fun decodeSettings(element: JsonElement): Settings {
        val ctx = "settings.json"
        val o = element.asObject(ctx)
        val theme = ThemeMode.fromJson(o.stringOrDefault("theme", ThemeMode.DARK.jsonValue, ctx))
            ?: throw JsonDecodeException("$ctx.theme: 未知主题")
        val playMode = PlayMode.fromJson(
            o.stringOrDefault("play_mode", PlayMode.REPEAT_ALL.jsonValue, ctx),
        ) ?: throw JsonDecodeException("$ctx.play_mode: 未知播放模式")
        val gains = when (val gainsEl = o["eq_gains_db"]) {
            null -> List(EQ_BAND_COUNT) { 0.0 }
            else -> {
                val array = gainsEl.asArray("$ctx.eq_gains_db")
                if (array.size != EQ_BAND_COUNT) {
                    throw JsonDecodeException("$ctx.eq_gains_db: 需要 $EQ_BAND_COUNT 个数值")
                }
                array.mapIndexed { index, item ->
                    item.asDoubleValue("$ctx.eq_gains_db[$index]")
                }
            }
        }
        return Settings(
            theme = theme,
            volume = o.doubleOrDefault("volume", 0.8, ctx),
            muted = o.booleanOrDefault("muted", false, ctx),
            playMode = playMode,
            eqEnabled = o.booleanOrDefault("eq_enabled", true, ctx),
            eqPreset = o.stringOrDefault("eq_preset", "flat", ctx),
            eqGainsDb = gains,
            loudnessEnabled = o.booleanOrDefault("loudness_enabled", false, ctx),
            autoCheckUpdates = o.booleanOrDefault("auto_check_updates", false, ctx),
            updateUrl = o.stringOrDefault("update_url", "", ctx),
            closeToTray = o.booleanOrDefault("close_to_tray", true, ctx),
            playbackSpeed = o.doubleOrDefault("playback_speed", 1.0, ctx),
            onlineSources = o.stringListOrDefault("online_sources", emptyList(), ctx),
            onlineSourcesSet = o.booleanOrDefault("online_sources_set", false, ctx),
            onlineLimit = o.uint32OrDefault("online_limit", ONLINE_LIMIT_DEFAULT, ctx),
            downloadDir = o.stringOrDefault("download_dir", "", ctx),
            disabledPlugins = o.stringListOrDefault("disabled_plugins", emptyList(), ctx),
            legalNoticeAccepted = o.booleanOrDefault("legal_notice_accepted", false, ctx),
        )
    }

    fun encodeSettings(settings: Settings): JsonObject = obj(
        "theme" to str(settings.theme.jsonValue),
        "volume" to dbl(settings.volume),
        "muted" to bool(settings.muted),
        "play_mode" to str(settings.playMode.jsonValue),
        "eq_enabled" to bool(settings.eqEnabled),
        "eq_preset" to str(settings.eqPreset),
        "eq_gains_db" to JsonArray(normalizeEqGains(settings.eqGainsDb).map { dbl(it) }),
        "loudness_enabled" to bool(settings.loudnessEnabled),
        "auto_check_updates" to bool(settings.autoCheckUpdates),
        "update_url" to str(settings.updateUrl),
        "close_to_tray" to bool(settings.closeToTray),
        "playback_speed" to dbl(settings.playbackSpeed),
        "online_sources" to strings(settings.onlineSources),
        "online_sources_set" to bool(settings.onlineSourcesSet),
        "online_limit" to num(settings.onlineLimit),
        "download_dir" to str(settings.downloadDir),
        "disabled_plugins" to strings(settings.disabledPlugins),
        "legal_notice_accepted" to bool(settings.legalNoticeAccepted),
    )

    // -----------------------------------------------------------------------
    // Track / QueueItem / LibraryData
    // -----------------------------------------------------------------------

    fun decodeTrack(element: JsonElement, ctx: String): Track {
        val o = element.asObject(ctx)
        return Track(
            id = o.requiredString("id", ctx),
            path = o.requiredString("path", ctx),
            title = o.requiredString("title", ctx),
            artist = o.stringOrDefault("artist", "", ctx),
            album = o.stringOrDefault("album", "", ctx),
            durationMs = o.uint64OrDefault("duration_ms", 0L, ctx),
            format = o.stringOrDefault("format", "", ctx),
            coverPath = o.nullableString("cover_path", ctx),
            lyrics = o.nullableString("lyrics", ctx),
            addedAtMs = o.uint64OrDefault("added_at_ms", 0L, ctx),
        )
    }

    fun encodeTrack(track: Track): JsonObject = obj(
        "id" to str(track.id),
        "path" to str(track.path),
        "title" to str(track.title),
        "artist" to str(track.artist),
        "album" to str(track.album),
        "duration_ms" to num(track.durationMs),
        "format" to str(track.format),
        "cover_path" to nullable(track.coverPath),
        "lyrics" to nullable(track.lyrics),
        "added_at_ms" to num(track.addedAtMs),
    )

    fun decodeLibrary(element: JsonElement): LibraryData {
        val ctx = "library.json"
        val o = element.asObject(ctx)
        val roots = o.stringListOrDefault("roots", emptyList(), ctx)
        val tracks = when (val tracksEl = o["tracks"]) {
            null -> emptyList()
            else -> tracksEl.asArray("$ctx.tracks").mapIndexed { index, item ->
                decodeTrack(item, "$ctx.tracks[$index]")
            }
        }
        return LibraryData(roots = roots, tracks = tracks)
    }

    fun encodeLibrary(library: LibraryData): JsonObject = obj(
        "roots" to strings(library.roots),
        "tracks" to JsonArray(library.tracks.map { encodeTrack(it) }),
    )

    private fun decodeQueueItem(element: JsonElement, ctx: String): QueueItem {
        val o = element.asObject(ctx)
        return QueueItem(
            id = o.requiredString("id", ctx),
            title = o.requiredString("title", ctx),
            artist = o.stringOrDefault("artist", "", ctx),
            album = o.stringOrDefault("album", "", ctx),
            path = o.requiredString("path", ctx),
            durationMs = o.uint64OrDefault("duration_ms", 0L, ctx),
            sourceLabel = o.nullableString("source_label", ctx),
        )
    }

    private fun encodeQueueItem(item: QueueItem): JsonObject = obj(
        "id" to str(item.id),
        "title" to str(item.title),
        "artist" to str(item.artist),
        "album" to str(item.album),
        "path" to str(item.path),
        "duration_ms" to num(item.durationMs),
        "source_label" to nullable(item.sourceLabel),
    )

    // -----------------------------------------------------------------------
    // playlists.json / favorites.json / history.json
    // -----------------------------------------------------------------------

    fun decodePlaylists(element: JsonElement): List<Playlist> {
        val ctx = "playlists.json"
        return element.asArray(ctx).mapIndexed { index, item ->
            val itemCtx = "$ctx[$index]"
            val o = item.asObject(itemCtx)
            Playlist(
                id = o.requiredString("id", itemCtx),
                name = o.requiredString("name", itemCtx),
                trackIds = o.stringListOrDefault("track_ids", emptyList(), itemCtx),
                createdAtMs = o.uint64OrDefault("created_at_ms", 0L, itemCtx),
            )
        }
    }

    fun encodePlaylists(playlists: List<Playlist>): JsonArray = JsonArray(
        playlists.map { playlist ->
            obj(
                "id" to str(playlist.id),
                "name" to str(playlist.name),
                "track_ids" to strings(playlist.trackIds),
                "created_at_ms" to num(playlist.createdAtMs),
            )
        },
    )

    fun decodeStringArray(element: JsonElement, ctx: String): List<String> =
        element.asArray(ctx).mapIndexed { index, item -> item.asStringValue("$ctx[$index]") }

    fun encodeStringArray(values: List<String>): JsonArray = strings(values)

    // -----------------------------------------------------------------------
    // session.json
    // -----------------------------------------------------------------------

    fun decodeSession(element: JsonElement): SessionState {
        val ctx = "session.json"
        val o = element.asObject(ctx)
        val queue = when (val queueEl = o["queue"]) {
            null -> emptyList()
            else -> queueEl.asArray("$ctx.queue").mapIndexed { index, item ->
                decodeQueueItem(item, "$ctx.queue[$index]")
            }
        }
        val currentIndex: Int? = when (val indexEl = o["current_index"]) {
            null -> null
            else if (indexEl is JsonNull) -> null
            else -> {
                val raw = indexEl.asUInt64Value("$ctx.current_index")
                if (raw >= Int.MAX_VALUE) Int.MAX_VALUE else raw.toInt()
            }
        }
        return SessionState(
            queue = queue,
            currentIndex = currentIndex,
            positionMs = o.uint64OrDefault("position_ms", 0L, ctx),
        )
    }

    fun encodeSession(session: SessionState): JsonObject = obj(
        "queue" to JsonArray(session.queue.map { encodeQueueItem(it) }),
        "current_index" to (session.currentIndex?.let { num(it) } ?: JsonNull),
        "position_ms" to num(session.positionMs),
    )

    // -----------------------------------------------------------------------
    // lyric_offsets.json (top-level object: track_id -> integer ms)
    // -----------------------------------------------------------------------

    fun decodeLyricOffsets(element: JsonElement): Map<String, Long> {
        val o = element.asObject("lyric_offsets.json")
        val result = sortedMapOf<String, Long>()
        for ((trackId, value) in o) {
            // Non-integer entries are ignored, not treated as corruption.
            val raw = value.asIntegerOrNull() ?: continue
            val clamped = clampLyricOffset(raw)
            if (clamped != 0L) result[trackId] = clamped
        }
        return result
    }

    fun encodeLyricOffsets(offsets: Map<String, Long>): JsonObject {
        val sorted = sortedMapOf<String, Long>()
        for ((trackId, offset) in offsets) {
            val clamped = clampLyricOffset(offset)
            if (clamped != 0L) sorted[trackId] = clamped
        }
        val out = linkedMapOf<String, JsonElement>()
        for ((trackId, offset) in sorted) out[trackId] = num(offset)
        return JsonObject(out)
    }

    // -----------------------------------------------------------------------
    // history_times.json (Android extension: track_id -> last played epoch ms)
    // -----------------------------------------------------------------------

    /** Decode the optional play-time map; non-integer/non-positive entries are ignored. */
    fun decodeHistoryTimes(element: JsonElement): Map<String, Long> {
        val o = element.asObject("history_times.json")
        val result = sortedMapOf<String, Long>()
        for ((trackId, value) in o) {
            val raw = value.asIntegerOrNull() ?: continue
            if (raw > 0L) result[trackId] = raw
        }
        return result
    }

    /** Encode the play-time map with sorted keys, dropping non-positive timestamps. */
    fun encodeHistoryTimes(times: Map<String, Long>): JsonObject {
        val sorted = sortedMapOf<String, Long>()
        for ((trackId, atMs) in times) {
            if (atMs > 0L) sorted[trackId] = atMs
        }
        val out = linkedMapOf<String, JsonElement>()
        for ((trackId, atMs) in sorted) out[trackId] = num(atMs)
        return JsonObject(out)
    }

    // -----------------------------------------------------------------------
    // plugin-config/<id>.json (non-secret config map, schema only in M1-A)
    // -----------------------------------------------------------------------

    fun decodePluginConfig(element: JsonElement): Map<String, JsonElement> {
        val o = element.asObject("plugin-config")
        val out = linkedMapOf<String, JsonElement>()
        for (key in o.keys.sorted()) out[key] = o.getValue(key)
        return out
    }

    fun encodePluginConfig(values: Map<String, JsonElement>): JsonObject {
        val out = linkedMapOf<String, JsonElement>()
        for (key in values.keys.sorted()) out[key] = values.getValue(key)
        return JsonObject(out)
    }

    // -----------------------------------------------------------------------
    // plugin-permissions/<id>.json (PluginGrants, schema only in M1-A)
    // -----------------------------------------------------------------------

    private fun decodeFileGrant(o: JsonObject, ctx: String): FileGrant {
        val mode = GrantMode.fromJson(o.stringOrDefault("mode", GrantMode.ASK.jsonValue, ctx))
            ?: throw JsonDecodeException("$ctx.mode: 未知授权模式")
        val directories = o.stringListOrDefault("directories", emptyList(), ctx)
        return FileGrant(mode = mode, directories = directories)
    }

    private fun encodeFileGrant(grant: FileGrant): JsonObject = obj(
        "mode" to str(grant.mode.jsonValue),
        "directories" to strings(grant.directories),
    )

    fun decodePluginGrants(element: JsonElement): PluginGrants {
        val ctx = "plugin-permissions"
        val o = element.asObject(ctx)
        val network = linkedMapOf<String, GrantMode>()
        when (val networkEl = o["network"]) {
            null -> Unit
            else -> {
                val networkObj = networkEl.asObject("$ctx.network")
                for (key in networkObj.keys.sorted()) {
                    val raw = networkObj.getValue(key).asStringValue("$ctx.network[$key]")
                    val mode = GrantMode.fromJson(raw)
                        ?: throw JsonDecodeException("$ctx.network[$key]: 未知授权模式")
                    network[key] = mode
                }
            }
        }
        val fileRead = when (val el = o["file_read"]) {
            null -> FileGrant()
            else -> decodeFileGrant(el.asObject("$ctx.file_read"), "$ctx.file_read")
        }
        val fileWrite = when (val el = o["file_write"]) {
            null -> FileGrant()
            else -> decodeFileGrant(el.asObject("$ctx.file_write"), "$ctx.file_write")
        }
        return PluginGrants(network = network, fileRead = fileRead, fileWrite = fileWrite)
    }

    fun encodePluginGrants(grants: PluginGrants): JsonObject {
        val network = linkedMapOf<String, JsonElement>()
        for (host in grants.network.keys.sorted()) {
            network[host] = str(grants.network.getValue(host).jsonValue)
        }
        return obj(
            "network" to JsonObject(network),
            "file_read" to encodeFileGrant(grants.fileRead),
            "file_write" to encodeFileGrant(grants.fileWrite),
        )
    }
}
