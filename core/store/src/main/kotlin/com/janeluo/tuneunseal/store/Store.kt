package com.janeluo.tuneunseal.store

import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.LibraryData
import com.janeluo.tuneunseal.model.MAX_CONFIG_JSON_BYTES
import com.janeluo.tuneunseal.model.MAX_GRANT_DIRECTORIES
import com.janeluo.tuneunseal.model.Playlist
import com.janeluo.tuneunseal.model.PlaylistLogic
import com.janeluo.tuneunseal.model.PluginGrants
import com.janeluo.tuneunseal.model.SessionState
import com.janeluo.tuneunseal.model.Settings
import com.janeluo.tuneunseal.model.validateFileGrant
import com.janeluo.tuneunseal.model.validatePluginId
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Typed persistence facade over [JsonStore] (desktop v0.6.1 `Store` parity).
 *
 * File layout under [dataDir] (`filesDir` on Android):
 * - `settings.json`, `library.json`, `playlists.json`, `favorites.json`,
 *   `history.json`, `session.json`, `lyric_offsets.json`
 * - `plugin-config/<plugin_id>.json` (M4 uses it; schema only in M1-A)
 * - `plugin-permissions/<plugin_id>.json` (M4 uses it; schema only in M1-A)
 * - `downloads/` (fallback download folder preserved by [clearAllData])
 *
 * Cache layout under [cacheDir] (`cacheDir` on Android): `covers/`,
 * `remote/`, `updates/`.
 */
class Store(val jsonStore: JsonStore) {

    constructor(dataDir: File, cacheDir: File) : this(JsonStore(dataDir, cacheDir))
    constructor(roots: StoreRoots) : this(JsonStore(roots.dataDir, roots.cacheDir))

    val dataDir: File get() = jsonStore.dataDir
    val cacheDir: File get() = jsonStore.cacheDir
    val coversDir: File get() = jsonStore.coversDir
    val remoteDir: File get() = jsonStore.remoteDir
    val updatesDir: File get() = jsonStore.updatesDir
    val legacyDecryptedDir: File get() = jsonStore.legacyDecryptedDir

    fun ensureDirs() = jsonStore.ensureDirs()
    fun clearCache(): Int = jsonStore.clearCache()
    fun clearAllData(): Int = jsonStore.clearAllData()

    // -----------------------------------------------------------------------
    // settings.json
    // -----------------------------------------------------------------------

    /** Load settings, applying desktop sanitize rules (missing file -> defaults). */
    fun loadSettings(): Settings =
        jsonStore.read("settings.json", { ModelJson.decodeSettings(it) }, { Settings() }).sanitized()

    /** Sanitize and atomically persist settings (`settings.json`). */
    fun saveSettings(settings: Settings) {
        jsonStore.write("settings.json", ModelJson.encodeSettings(settings.sanitized()))
    }

    // -----------------------------------------------------------------------
    // library.json
    // -----------------------------------------------------------------------

    fun loadLibrary(): LibraryData =
        jsonStore.read("library.json", { ModelJson.decodeLibrary(it) }, { LibraryData() })

    fun saveLibrary(library: LibraryData) {
        jsonStore.write("library.json", ModelJson.encodeLibrary(library))
    }

    // -----------------------------------------------------------------------
    // playlists.json
    // -----------------------------------------------------------------------

    fun loadPlaylists(): List<Playlist> =
        jsonStore.read("playlists.json", { ModelJson.decodePlaylists(it) }, { emptyList() })

    fun savePlaylists(playlists: List<Playlist>) {
        jsonStore.write("playlists.json", ModelJson.encodePlaylists(playlists))
    }

    /**
     * Create a playlist and persist it. Same validation and ID allocation as
     * [PlaylistLogic.createPlaylistAt]; the read-modify-write cycle is atomic
     * with respect to other [Store] calls on the same data directory.
     */
    fun createPlaylist(name: String, createdAtMs: Long = System.currentTimeMillis()): Playlist =
        jsonStore.locked {
            val playlists = loadPlaylists().toMutableList()
            val created = PlaylistLogic.createPlaylistAt(playlists, name, createdAtMs)
            savePlaylists(playlists)
            created
        }

    /** Rename a playlist and persist it; ID, order, tracks and creation time are preserved. */
    fun renamePlaylist(playlistId: String, newName: String): Playlist = jsonStore.locked {
        val playlists = loadPlaylists().toMutableList()
        val renamed = PlaylistLogic.renamePlaylist(playlists, playlistId, newName)
        savePlaylists(playlists)
        renamed
    }

    /** Delete a playlist and persist it. Returns whether a playlist was removed. */
    fun deletePlaylist(playlistId: String): Boolean = jsonStore.locked {
        val playlists = loadPlaylists().toMutableList()
        val removed = PlaylistLogic.deletePlaylist(playlists, playlistId)
        if (removed) savePlaylists(playlists)
        removed
    }

    /** Add a track to a playlist and persist it (`false` when already present). */
    fun addTrackToPlaylist(playlistId: String, trackId: String): Boolean = jsonStore.locked {
        val playlists = loadPlaylists().toMutableList()
        val added = PlaylistLogic.addTrackToPlaylist(playlists, playlistId, trackId)
        if (added) savePlaylists(playlists)
        added
    }

    /** Remove a track from a playlist and persist it (`false` when not present). */
    fun removeTrackFromPlaylist(playlistId: String, trackId: String): Boolean = jsonStore.locked {
        val playlists = loadPlaylists().toMutableList()
        val removed = PlaylistLogic.removeTrackFromPlaylist(playlists, playlistId, trackId)
        if (removed) savePlaylists(playlists)
        removed
    }

    // -----------------------------------------------------------------------
    // favorites.json / history.json
    // -----------------------------------------------------------------------

    fun loadFavorites(): List<String> =
        jsonStore.read("favorites.json", { ModelJson.decodeStringArray(it, "favorites.json") }, { emptyList() })

    fun saveFavorites(favorites: List<String>) {
        jsonStore.write("favorites.json", ModelJson.encodeStringArray(favorites))
    }

    /** Toggle a favorite and persist it; returns the new state (true = favorite). */
    fun toggleFavorite(trackId: String): Boolean = jsonStore.locked {
        val favorites = loadFavorites().toMutableList()
        val state = PlaylistLogic.toggleFavorite(favorites, trackId)
        saveFavorites(favorites)
        state
    }

    fun loadHistory(): List<String> =
        jsonStore.read("history.json", { ModelJson.decodeStringArray(it, "history.json") }, { emptyList() })

    fun saveHistory(history: List<String>) {
        jsonStore.write("history.json", ModelJson.encodeStringArray(history))
    }

    /**
     * Optional Android extension file `history_times.json`
     * (`track_id -> last played epoch ms`). `history.json` remains the
     * desktop-compatible ordered ID array; entries without a timestamp are
     * grouped as "Earlier" by the UI.
     */
    fun loadHistoryTimes(): Map<String, Long> = jsonStore.read(
        "history_times.json",
        { ModelJson.decodeHistoryTimes(it) },
        { emptyMap() },
    )

    fun saveHistoryTimes(times: Map<String, Long>) {
        jsonStore.write("history_times.json", ModelJson.encodeHistoryTimes(times))
    }

    /**
     * Record a play and persist the newest-first, deduplicated, capped history
     * plus its replay timestamp (pruning timestamps for evicted tracks).
     */
    fun recordHistory(trackId: String, atMs: Long = System.currentTimeMillis()): Unit =
        jsonStore.locked {
            val history = loadHistory().toMutableList()
            PlaylistLogic.recordHistory(history, trackId)
            saveHistory(history)
            val kept = history.toSet()
            val times = loadHistoryTimes().filterKeys { it in kept }.toMutableMap()
            if (atMs > 0L) {
                times[trackId] = atMs
            } else {
                times.remove(trackId)
            }
            saveHistoryTimes(times)
        }

    // -----------------------------------------------------------------------
    // session.json
    // -----------------------------------------------------------------------

    /**
     * Load the saved playback session. When `current_index` is out of range
     * for the saved queue, it resets to `null` and `position_ms` to 0
     * (desktop `load_session` behaviour).
     */
    fun loadSession(): SessionState {
        val session = jsonStore.read("session.json", { ModelJson.decodeSession(it) }, { SessionState() })
        val index = session.currentIndex
        if (index != null && index >= session.queue.size) {
            return session.copy(currentIndex = null, positionMs = 0L)
        }
        return session
    }

    fun saveSession(session: SessionState) {
        jsonStore.write("session.json", ModelJson.encodeSession(session))
    }

    // -----------------------------------------------------------------------
    // lyric_offsets.json
    // -----------------------------------------------------------------------

    /**
     * Load per-track lyric offsets (`track_id -> ms`), clamped to
     * [-10000, +10000], zero offsets and non-integer entries dropped. A
     * non-object JSON value is treated as corrupt (backup + empty map).
     */
    fun loadLyricOffsets(): Map<String, Long> = jsonStore.read(
        "lyric_offsets.json",
        { ModelJson.decodeLyricOffsets(it) },
        { emptyMap() },
    )

    /** Persist offset deltas (clamped, zero values dropped, keys sorted). */
    fun saveLyricOffsets(offsets: Map<String, Long>) {
        jsonStore.write("lyric_offsets.json", ModelJson.encodeLyricOffsets(offsets))
    }

    // -----------------------------------------------------------------------
    // plugin-config/<id>.json (schema/validation only in M1-A; runtime M4)
    // -----------------------------------------------------------------------

    fun pluginConfigDir(): File = File(dataDir, "plugin-config")

    fun pluginConfigPath(pluginId: String): File =
        File(pluginConfigDir(), "${requirePluginId(pluginId)}.json")

    /**
     * Load the non-secret config map for a plugin. Missing or corrupt files
     * (including non-object JSON) return an empty map; corrupt files are moved
     * aside to `.corrupt`.
     */
    fun loadPluginConfig(pluginId: String): Map<String, JsonElement> =
        jsonStore.readFile(pluginConfigPath(pluginId), { ModelJson.decodePluginConfig(it) }, { emptyMap() })

    /**
     * Persist a plugin config map atomically as a JSON object. The pretty JSON
     * size is capped at [MAX_CONFIG_JSON_BYTES] (512 KiB). Per-field schema
     * validation against `ui.config` is M4 scope.
     */
    fun savePluginConfig(pluginId: String, values: Map<String, JsonElement>) {
        val path = pluginConfigPath(pluginId)
        val element = ModelJson.encodePluginConfig(values)
        val bytes = JsonCodec.encode(element).toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > MAX_CONFIG_JSON_BYTES) {
            throw CoreError.InvalidInput("插件配置过大（上限 ${MAX_CONFIG_JSON_BYTES / 1024} KB）")
        }
        jsonStore.writeFile(path, element)
    }

    // -----------------------------------------------------------------------
    // plugin-permissions/<id>.json (schema/validation only in M1-A; runtime M4)
    // -----------------------------------------------------------------------

    fun pluginPermissionsDir(): File = File(dataDir, "plugin-permissions")

    fun pluginGrantsPath(pluginId: String): File =
        File(pluginPermissionsDir(), "${requirePluginId(pluginId)}.json")

    /**
     * Load a plugin's permission grants. Missing or corrupt files return
     * `PluginGrants()` defaults (`ask`/`ask` with empty network map); corrupt
     * files are moved aside to `.corrupt`. Manifest-aware merging is M4 scope.
     */
    fun loadPluginGrants(pluginId: String): PluginGrants =
        jsonStore.readFile(pluginGrantsPath(pluginId), { ModelJson.decodePluginGrants(it) }, { PluginGrants() })

    /**
     * Validate the schema, normalize file grants and persist atomically.
     *
     * File grants are validated with the manifest-independent structural rules
     * (non-`allow` modes drop directories; `allow` needs 1..[MAX_GRANT_DIRECTORIES]
     * absolute/URI directories, trimmed and deduplicated). Manifest-aware
     * merging (dropping hosts/capabilities the plugin did not declare and
     * comparing directories against the manifest) is M4 scope.
     */
    fun savePluginGrants(pluginId: String, grants: PluginGrants): PluginGrants {
        val path = pluginGrantsPath(pluginId)
        val normalized = grants.copy(
            fileRead = validateFileGrant(pluginId, "file_read", declared = true, grant = grants.fileRead),
            fileWrite = validateFileGrant(pluginId, "file_write", declared = true, grant = grants.fileWrite),
        )
        jsonStore.writeFile(path, ModelJson.encodePluginGrants(normalized))
        return normalized
    }

    private fun requirePluginId(pluginId: String): String {
        val reason = validatePluginId(pluginId)
        if (reason != null) throw CoreError.InvalidInput("插件 ID 无效：$reason")
        return pluginId
    }
}
