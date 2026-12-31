package com.janeluo.tuneunseal.store

import com.janeluo.tuneunseal.model.LibraryData
import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.Playlist
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.model.SessionState
import com.janeluo.tuneunseal.model.Settings
import com.janeluo.tuneunseal.model.ThemeMode
import com.janeluo.tuneunseal.model.Track
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Port of the desktop v0.6.1 `store.rs` test scenarios.
 * Scenario names are kept (snake_case) for the parity table in the docs.
 */
class StoreTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun newStore(): Store {
        val root = tempFolder.newFolder()
        val store = Store(File(root, "data"), File(root, "cache"))
        store.ensureDirs()
        return store
    }

    private fun writeRaw(store: Store, name: String, text: String) {
        store.dataDir.mkdirs()
        File(store.dataDir, name).writeText(text, Charsets.UTF_8)
    }

    @Test
    fun settings_roundtrip_and_sanitize() {
        val store = newStore()
        val defaults = Settings()
        assertEquals(ThemeMode.DARK, defaults.theme)
        assertEquals(PlayMode.REPEAT_ALL, defaults.playMode)
        assertTrue(defaults.eqEnabled)
        assertEquals("flat", defaults.eqPreset)
        assertEquals(List(10) { 0.0 }, defaults.eqGainsDb)
        assertFalse(defaults.loudnessEnabled)
        // Auto-check defaults to off and no built-in update endpoint is shipped.
        assertFalse(defaults.autoCheckUpdates)
        assertEquals("", defaults.updateUrl)
        assertEquals("", com.janeluo.tuneunseal.model.DEFAULT_UPDATE_URL)
        assertFalse(defaults.legalNoticeAccepted)
        assertTrue(defaults.closeToTray)
        assertEquals(1.0, defaults.playbackSpeed, 0.0)

        val edited = defaults.copy(
            theme = ThemeMode.LIGHT,
            volume = 0.35,
            playMode = PlayMode.SHUFFLE,
            eqPreset = "rock",
            eqGainsDb = List(10) { if (it == 0) 4.5 else 0.0 },
            loudnessEnabled = true,
            autoCheckUpdates = true,
            updateUrl = "not a url",
            playbackSpeed = 1.5,
            legalNoticeAccepted = true,
        )
        store.saveSettings(edited)

        val loaded = store.loadSettings()
        assertEquals(ThemeMode.LIGHT, loaded.theme)
        assertEquals(0.35, loaded.volume, 1e-6)
        assertEquals(PlayMode.SHUFFLE, loaded.playMode)
        assertEquals("rock", loaded.eqPreset)
        assertEquals(4.5, loaded.eqGainsDb[0], 1e-6)
        assertTrue(loaded.loudnessEnabled)
        assertEquals(1.5, loaded.playbackSpeed, 1e-6)
        assertTrue(loaded.legalNoticeAccepted)
        // Invalid URL is cleared (fail closed) and automatic checks are disabled.
        assertEquals("", loaded.updateUrl)
        assertFalse(loaded.autoCheckUpdates)

        // Plaintext and the removed legacy host are rejected; explicit HTTPS is kept.
        store.saveSettings(
            edited.copy(autoCheckUpdates = true, updateUrl = "http://updates.example.com/latest.json"),
        )
        var reloaded = store.loadSettings()
        assertEquals("", reloaded.updateUrl)
        assertFalse(reloaded.autoCheckUpdates)
        store.saveSettings(
            edited.copy(autoCheckUpdates = true, updateUrl = "https://updates.tuneunseal.app/latest.json"),
        )
        reloaded = store.loadSettings()
        assertEquals("", reloaded.updateUrl)
        assertFalse(reloaded.autoCheckUpdates)
        store.saveSettings(
            edited.copy(autoCheckUpdates = true, updateUrl = "https://updates.example.com/latest.json"),
        )
        reloaded = store.loadSettings()
        assertEquals("https://updates.example.com/latest.json", reloaded.updateUrl)
        assertTrue(reloaded.autoCheckUpdates)

        // Invalid speed values fall back to 1.0; legacy settings without the field load 1.0.
        store.saveSettings(edited.copy(playbackSpeed = 3.0))
        assertEquals(1.0, store.loadSettings().playbackSpeed, 0.0)
        writeRaw(store, "settings.json", "{\"theme\":\"dark\"}")
        assertEquals(1.0, store.loadSettings().playbackSpeed, 0.0)
    }

    @Test
    fun clear_all_data_removes_app_files_but_not_user_audio() {
        val root = tempFolder.newFolder()
        val store = Store(File(root, "data"), File(root, "cache"))
        store.ensureDirs()
        val sourceAudio = File(root, "music/track.flac")
        sourceAudio.parentFile.mkdirs()
        sourceAudio.writeBytes("audio".toByteArray())

        store.saveSettings(Settings())
        store.savePlaylists(emptyList())
        File(store.dataDir, "plugins").mkdirs()
        File(store.dataDir, "plugins/p.wasm").writeBytes("wasm".toByteArray())
        store.updatesDir.mkdirs()
        File(store.updatesDir, "setup.exe").writeBytes("installer".toByteArray())
        File(store.coversDir, "cover.png").writeBytes("png".toByteArray())
        val downloads = File(store.dataDir, FALLBACK_DOWNLOAD_DIR_NAME)
        File(downloads, "nested").mkdirs()
        val downloadedSong = File(downloads, "song.mp3")
        downloadedSong.writeBytes("downloaded audio".toByteArray())
        File(downloads, "nested/cover.txt").writeBytes("keep".toByteArray())
        assertTrue(File(store.dataDir, "settings.json").exists())

        // The fallback download folder is user data and must survive the reset.
        val removed = store.clearAllData()
        assertEquals("removed $removed", 5, removed)
        assertTrue(store.dataDir.exists())
        assertTrue(store.cacheDir.exists())
        assertEquals(listOf("downloads"), listNames(store.dataDir))
        assertEquals("downloaded audio", downloadedSong.readText())
        assertEquals("keep", File(downloads, "nested/cover.txt").readText())
        assertEquals(0, store.cacheDir.list().orEmpty().size)
        assertEquals(Settings(), store.loadSettings())
        // User-owned audio outside the app data/cache directories is untouched.
        assertEquals("audio", sourceAudio.readText())
    }

    @Test
    fun clear_all_data_keeps_fallback_downloads_while_removing_siblings() {
        val root = tempFolder.newFolder()
        val store = Store(File(root, "data"), File(root, "cache"))
        store.ensureDirs()
        val downloads = File(store.dataDir, FALLBACK_DOWNLOAD_DIR_NAME)
        downloads.mkdirs()
        File(downloads, "track.flac").writeBytes("audio".toByteArray())
        File(store.dataDir, "notes.txt").writeText("remove")
        // A similarly named sibling is not the fallback download folder.
        val downloadsOld = File(store.dataDir, "downloads-old")
        downloadsOld.mkdirs()
        File(downloadsOld, "x.bin").writeBytes("x".toByteArray())
        store.saveSettings(Settings())

        val removed = store.clearAllData()
        assertEquals("removed $removed", 3, removed)
        assertTrue(File(downloads, "track.flac").exists())
        assertFalse(downloadsOld.exists())
        assertFalse(File(store.dataDir, "notes.txt").exists())
        assertFalse(File(store.dataDir, "settings.json").exists())
        assertEquals(Settings(), store.loadSettings())
        assertEquals(File(root, "data/downloads"), downloads)
    }

    @Test
    fun clear_all_data_with_same_data_and_cache_dir_preserves_downloads() {
        val root = tempFolder.newFolder()
        val shared = File(root, "app")
        val store = Store(shared, shared)
        store.ensureDirs()
        val downloads = File(store.dataDir, FALLBACK_DOWNLOAD_DIR_NAME)
        downloads.mkdirs()
        File(downloads, "song.mp3").writeBytes("audio".toByteArray())
        store.saveSettings(Settings())
        File(store.dataDir, "notes.txt").writeText("remove")

        val removed = store.clearAllData()
        assertEquals(2, removed)
        assertTrue(File(downloads, "song.mp3").exists())
        assertFalse(File(store.dataDir, "notes.txt").exists())
        assertFalse(File(store.dataDir, "settings.json").exists())
        assertTrue(store.dataDir.exists())
        assertEquals(Settings(), store.loadSettings())
    }

    @Test
    fun clear_all_data_on_fresh_store_is_noop_and_recreates_dirs() {
        val root = tempFolder.newFolder()
        val store = Store(File(root, "data"), File(root, "cache"))
        // Nothing exists yet: no exception, zero files removed, dirs created.
        assertEquals(0, store.clearAllData())
        assertTrue(store.dataDir.exists())
        assertTrue(store.cacheDir.exists())
    }

    @Test
    fun online_settings_persist_selection_limit_and_legacy_defaults() {
        val store = newStore()
        val available = listOf("alpha", "beta", "gamma", "delta", "epsilon")
        val defaults = Settings()
        assertFalse(defaults.onlineSourcesSet)
        assertTrue(defaults.onlineSources.isEmpty())
        assertEquals(20, defaults.onlineLimit)
        assertEquals(available, defaults.onlineSelectedSourcesFor(available))

        // Legacy settings.json without the new fields loads defaults.
        writeRaw(store, "settings.json", "{\"theme\":\"dark\",\"volume\":0.5}")
        val legacy = store.loadSettings()
        assertEquals(0.5, legacy.volume, 1e-6)
        assertFalse(legacy.onlineSourcesSet)
        assertEquals(20, legacy.onlineLimit)
        assertEquals(5, legacy.onlineSelectedSourcesFor(available).size)

        // Selecting a subset marks it as explicitly set; normalization trims,
        // drops empties and deduplicates while keeping unknown IDs stored.
        var settings = Settings().withOnlineSelectedSources(
            listOf(" delta ", "alpha", "", "unknown", "alpha"),
        )
        assertTrue(settings.onlineSourcesSet)
        assertEquals(listOf("delta", "alpha", "unknown"), settings.onlineSources)
        // Effective selection filters to available plugins in available order.
        assertEquals(listOf("alpha", "delta"), settings.onlineSelectedSourcesFor(available))
        settings = settings.withOnlineLimit(33)
        store.saveSettings(settings)
        val loaded = store.loadSettings()
        assertTrue(loaded.onlineSourcesSet)
        assertEquals(listOf("alpha", "delta"), loaded.onlineSelectedSourcesFor(available))
        assertEquals(settings.onlineSources, loaded.onlineSources)
        assertEquals(33, loaded.onlineLimit)

        // Toggling everything off must persist as an explicit empty selection.
        settings = settings.toggledOnlineSource("alpha", false, available)
        settings = settings.toggledOnlineSource("delta", false, available)
        // Unknown IDs never become selectable and unknown toggles are ignored.
        settings = settings.toggledOnlineSource("unknown", true, available)
        assertTrue(settings.onlineSourcesSet)
        assertTrue(settings.onlineSelectedSourcesFor(available).isEmpty())
        store.saveSettings(settings)
        val loadedEmpty = store.loadSettings()
        assertTrue("all-unchecked must not fall back to defaults", loadedEmpty.onlineSourcesSet)
        assertTrue(loadedEmpty.onlineSelectedSourcesFor(available).isEmpty())

        // Re-checking one source after an explicit empty selection works and
        // keeps deterministic available order.
        var empty = loadedEmpty
        empty = empty.toggledOnlineSource("delta", true, available)
        empty = empty.toggledOnlineSource("beta", true, available)
        assertEquals(listOf("beta", "delta"), empty.onlineSelectedSourcesFor(available))

        // Unavailable/legacy ID stored explicitly still resolves when matching
        // plugin becomes installed.
        val legacySelected = Settings().withOnlineSelectedSources(listOf("epsilon"))
        val withoutLegacy = available.subList(0, 4)
        assertTrue(legacySelected.onlineSelectedSourcesFor(withoutLegacy).isEmpty())
        assertEquals(
            listOf("epsilon"),
            legacySelected.onlineSelectedSourcesFor(listOf("epsilon")),
        )

        // Limit is clamped on save and load.
        val high = Settings().withOnlineLimit(999)
        assertEquals(50, high.onlineLimit)
        store.saveSettings(high)
        assertEquals(50, store.loadSettings().onlineLimit)
        assertEquals(5, Settings().withOnlineLimit(1).onlineLimit)
        writeRaw(
            store,
            "settings.json",
            "{\"online_limit\":1,\"online_sources_set\":true,\"online_sources\":[\"gamma\"]}",
        )
        val clamped = store.loadSettings()
        assertEquals(5, clamped.onlineLimit)
        assertEquals(listOf("gamma"), clamped.onlineSelectedSourcesFor(available))
    }

    @Test
    fun corrupt_settings_are_backed_up_and_reset() {
        val store = newStore()
        writeRaw(store, "settings.json", "{ not valid json")
        val loaded = store.loadSettings()
        assertEquals(Settings(), loaded)
        val corrupt = File(store.dataDir, "settings.json.corrupt")
        assertTrue("corrupt file should be preserved", corrupt.exists())
        assertEquals("{ not valid json", corrupt.readText())
        assertFalse(File(store.dataDir, "settings.json").exists())
        // A second corrupt file gets a numbered backup.
        writeRaw(store, "settings.json", "bad again")
        store.loadSettings()
        assertTrue(File(store.dataDir, "settings.json.corrupt.2").exists())
        assertEquals("bad again", File(store.dataDir, "settings.json.corrupt.2").readText())
    }

    @Test
    fun library_playlists_sources_roundtrip() {
        val store = newStore()
        val library = LibraryData(
            roots = listOf("/storage/emulated/0/Music"),
            tracks = listOf(
                Track(
                    id = "track-1",
                    path = "/storage/emulated/0/Music/track.mp3",
                    title = "Track",
                    artist = "Artist",
                    album = "Album",
                    durationMs = 5000L,
                    format = "mp3",
                    coverPath = null,
                    lyrics = null,
                    addedAtMs = 5L,
                ),
            ),
        )
        store.saveLibrary(library)
        assertEquals(library, store.loadLibrary())

        val playlists = listOf(
            Playlist(id = "pl-1", name = "测试", trackIds = listOf("a"), createdAtMs = 5L),
        )
        store.savePlaylists(playlists)
        assertEquals(playlists, store.loadPlaylists())

        store.saveFavorites(listOf("a"))
        assertEquals(listOf("a"), store.loadFavorites())
        store.saveHistory(listOf("b"))
        assertEquals(listOf("b"), store.loadHistory())
        assertNoTempFiles(store.dataDir)
    }

    @Test
    fun corrupt_playlists_reset() {
        val store = newStore()
        writeRaw(store, "playlists.json", "[{\"bad\": ")
        assertTrue(store.loadPlaylists().isEmpty())
        assertTrue(File(store.dataDir, "playlists.json.corrupt").exists())
    }

    @Test
    fun clear_cache_removes_remote_updates_and_legacy_decrypted_only() {
        val store = newStore()
        val legacyDecrypted = store.legacyDecryptedDir
        val remote = store.remoteDir
        File(legacyDecrypted, "nested").mkdirs()
        File(legacyDecrypted, "nested/a.mp3").writeBytes("x".toByteArray())
        remote.mkdirs()
        File(remote, "b.mp3").writeBytes("x".toByteArray())
        store.updatesDir.mkdirs()
        File(store.updatesDir, "c.exe").writeBytes("x".toByteArray())
        store.coversDir.mkdirs()
        File(store.coversDir, "cover.jpg").writeBytes("x".toByteArray())
        store.saveFavorites(listOf("a"))

        val removed = store.clearCache()
        assertEquals(3, removed)
        assertFalse(legacyDecrypted.exists())
        assertFalse(remote.exists())
        assertFalse(store.updatesDir.exists())
        assertTrue(File(store.coversDir, "cover.jpg").exists())
        assertEquals(listOf("a"), store.loadFavorites())
    }

    @Test
    fun ensure_dirs_cleans_legacy_decrypted_and_keeps_remote_cache() {
        val root = tempFolder.newFolder()
        val store = Store(File(root, "data"), File(root, "cache"))
        val legacyDecrypted = store.legacyDecryptedDir
        val remote = store.remoteDir
        legacyDecrypted.mkdirs()
        File(legacyDecrypted, "old.mp3").writeBytes("x".toByteArray())
        remote.mkdirs()
        File(remote, "cached.mp3").writeBytes("x".toByteArray())

        store.ensureDirs()
        assertFalse(legacyDecrypted.exists())
        assertTrue(File(remote, "cached.mp3").exists())
        assertTrue(store.coversDir.exists())
        assertTrue(store.updatesDir.exists())
        assertTrue(store.dataDir.exists())
        // The active remote cache entry survived ensureDirs and is cleared on demand.
        assertEquals(1, store.clearCache())
    }

    @Test
    fun session_roundtrip_and_corrupt_recovery() {
        val store = newStore()
        assertEquals(SessionState(), store.loadSession())
        val session = SessionState(
            queue = listOf(
                QueueItem(
                    id = "t1",
                    title = "Track",
                    artist = "Artist",
                    album = "Album",
                    path = "/storage/emulated/0/Music/a.mp3",
                    durationMs = 5000L,
                    sourceLabel = null,
                ),
            ),
            currentIndex = 0,
            positionMs = 1200L,
        )
        store.saveSession(session)
        assertEquals(session, store.loadSession())

        writeRaw(store, "session.json", "{ broken")
        assertEquals(SessionState(), store.loadSession())
        assertTrue(File(store.dataDir, "session.json.corrupt").exists())
        // Fallback keeps working after a corrupt backup.
        store.saveSession(session)
        assertEquals(session, store.loadSession())
    }

    @Test
    fun lyric_offsets_roundtrip_clamp_and_ignore_illegal_entries() {
        val store = newStore()
        assertTrue(store.loadLyricOffsets().isEmpty())
        store.saveLyricOffsets(
            mapOf(
                "t1" to 500L,
                "t2" to -32_000L,
                "t3" to 0L,
            ),
        )
        val raw = JsonCodec.parse(
            File(store.dataDir, "lyric_offsets.json").readText(Charsets.UTF_8),
        ).jsonObject
        assertFalse("zero offsets are not saved", raw.containsKey("t3"))
        val loaded = store.loadLyricOffsets()
        assertEquals(500L, loaded["t1"])
        assertEquals(-10_000L, loaded["t2"])

        writeRaw(store, "lyric_offsets.json", "{\"good\": 1000, \"bad\": \"oops\", \"zero\": 0}")
        val loadedPartial = store.loadLyricOffsets()
        assertEquals(1, loadedPartial.size)
        assertEquals(1_000L, loadedPartial["good"])

        writeRaw(store, "lyric_offsets.json", "[1, 2]")
        assertTrue(store.loadLyricOffsets().isEmpty())
        assertTrue(File(store.dataDir, "lyric_offsets.json.corrupt").exists())
    }

    @Test
    fun history_records_optional_timestamps_without_changing_history_json() {
        val store = newStore()
        store.recordHistory("t1", atMs = 1_000L)
        store.recordHistory("t2", atMs = 2_000L)
        store.recordHistory("t1", atMs = 3_000L)

        // history.json stays the desktop-compatible ordered ID array.
        assertEquals(listOf("t1", "t2"), store.loadHistory())
        assertEquals(mapOf("t1" to 3_000L, "t2" to 2_000L), store.loadHistoryTimes())
        val historyJson = File(store.dataDir, "history.json").readText(Charsets.UTF_8)
        assertTrue(historyJson.trim().startsWith("["))
        assertTrue(historyJson.contains("\"t1\""))
        assertTrue(historyJson.contains("\"t2\""))
        val timesJson = File(store.dataDir, "history_times.json").readText(Charsets.UTF_8)
        assertTrue(timesJson.trim().startsWith("{"))
        assertTrue(timesJson.contains("\"t1\""))
        assertTrue(timesJson.contains("3000"))
        assertTrue(timesJson.contains("\"t2\""))
        assertTrue(timesJson.contains("2000"))

        // Non-positive timestamps are dropped from the extension file.
        store.saveHistoryTimes(mapOf("t1" to 0L, "t2" to -5L, "t3" to 4_000L))
        assertEquals(mapOf("t3" to 4_000L), store.loadHistoryTimes())

        // Unknown/corrupt entries in the extension file are ignored on read.
        writeRaw(
            store,
            "history_times.json",
            "{\"t3\":4000,\"bad\":\"yesterday\",\"zero\":0,\"neg\":-1}",
        )
        assertEquals(mapOf("t3" to 4_000L), store.loadHistoryTimes())
    }

    @Test
    fun history_times_are_pruned_when_tracks_age_out_of_history() {
        val store = newStore()
        store.recordHistory("oldest", atMs = 1_000L)
        for (i in 1..com.janeluo.tuneunseal.model.MAX_HISTORY_ITEMS) {
            store.recordHistory("track-$i", atMs = 1_000L + i)
        }
        val history = store.loadHistory()
        assertEquals(com.janeluo.tuneunseal.model.MAX_HISTORY_ITEMS, history.size)
        assertFalse("oldest" in history)
        val times = store.loadHistoryTimes()
        assertEquals(history.toSet(), times.keys)
        assertFalse("oldest" in times)
    }
}
