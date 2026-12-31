package com.janeluo.tuneunseal.store

import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.Settings
import com.janeluo.tuneunseal.model.ThemeMode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsJsonInteropTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun newStore(): Store {
        val root = tempFolder.newFolder()
        val store = Store(File(root, "data"), File(root, "cache"))
        store.ensureDirs()
        return store
    }

    @Test
    fun settingsFixtureDecodesAllDesktopFieldsAndIgnoresUnknownFields() {
        val store = newStore()
        installFixture(store.dataDir, "settings.json", "settings.json")

        val loaded = store.loadSettings()
        assertEquals(ThemeMode.LIGHT, loaded.theme)
        assertEquals(0.35, loaded.volume, 1e-6)
        assertTrue(loaded.muted)
        assertEquals(PlayMode.SHUFFLE, loaded.playMode)
        assertFalse(loaded.eqEnabled)
        assertEquals("rock", loaded.eqPreset)
        assertEquals(4.5, loaded.eqGainsDb[0], 1e-6)
        assertEquals(10, loaded.eqGainsDb.size)
        assertTrue(loaded.loudnessEnabled)
        assertTrue(loaded.autoCheckUpdates)
        assertEquals("https://updates.example.com/latest.json", loaded.updateUrl)
        assertFalse(loaded.closeToTray)
        assertEquals(1.5, loaded.playbackSpeed, 1e-6)
        // Sanitize trims/dedupes sources and disabled plugins.
        assertEquals(listOf("beta", "alpha"), loaded.onlineSources)
        assertTrue(loaded.onlineSourcesSet)
        assertEquals(33, loaded.onlineLimit)
        assertEquals("/storage/emulated/0/Download/TuneUnseal", loaded.downloadDir)
        assertEquals(listOf("alpha.one", "beta.two"), loaded.disabledPlugins)
        assertTrue(loaded.legalNoticeAccepted)
        // Unknown "future_field" was ignored; the file itself was not corrupt.
        assertFalse(File(store.dataDir, "settings.json.corrupt").exists())
    }

    @Test
    fun legacySettingsFixtureUsesDesktopDefaultsForMissingFields() {
        val store = newStore()
        installFixture(store.dataDir, "settings-legacy.json", "settings.json")

        val loaded = store.loadSettings()
        val defaults = Settings()
        assertEquals(0.5, loaded.volume, 1e-6)
        assertEquals(ThemeMode.DARK, loaded.theme)
        assertEquals(PlayMode.REPEAT_ALL, loaded.playMode)
        assertEquals(defaults.copy(volume = 0.5), loaded)
        assertEquals(1.0, loaded.playbackSpeed, 0.0)
        assertEquals(20, loaded.onlineLimit)
        assertFalse(loaded.onlineSourcesSet)
        assertEquals(listOf("alpha", "beta"), loaded.onlineSelectedSourcesFor(listOf("alpha", "beta")))
        assertEquals(emptyList<String>(), loaded.disabledPlugins)
        assertFalse(File(store.dataDir, "settings.json.corrupt").exists())
    }

    @Test
    fun encodedSettingsMatchDesktopFieldNamesTypesAndOrder() {
        val store = newStore()
        val settings = Settings(
            theme = ThemeMode.LIGHT,
            volume = 0.6,
            muted = true,
            playMode = PlayMode.REPEAT_ONE,
            eqEnabled = false,
            eqPreset = "custom",
            eqGainsDb = listOf(1.0, -1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            loudnessEnabled = true,
            autoCheckUpdates = true,
            updateUrl = "https://updates.example.com/latest.json",
            closeToTray = false,
            playbackSpeed = 1.25,
            onlineSources = listOf("alpha", "beta"),
            onlineSourcesSet = true,
            onlineLimit = 30,
            downloadDir = "/storage/emulated/0/Download/TuneUnseal",
            disabledPlugins = listOf("sample.plugin"),
            legalNoticeAccepted = true,
        )
        store.saveSettings(settings)

        val text = File(store.dataDir, "settings.json").readText(Charsets.UTF_8)
        // Pretty JSON with serde_json-compatible 2-space indentation, no BOM.
        assertTrue(text.startsWith("{\n  \"theme\": \"light\","))
        assertFalse(text.startsWith("\uFEFF"))

        val root = JsonCodec.parse(text).jsonObject
        assertEquals(
            listOf(
                "theme", "volume", "muted", "play_mode", "eq_enabled", "eq_preset",
                "eq_gains_db", "loudness_enabled", "auto_check_updates", "update_url",
                "close_to_tray", "playback_speed", "online_sources", "online_sources_set",
                "online_limit", "download_dir", "disabled_plugins", "legal_notice_accepted",
            ),
            root.keys.toList(),
        )
        assertEquals("light", root.getValue("theme").jsonPrimitive.content)
        assertEquals(0.6, root.getValue("volume").jsonPrimitive.double, 1e-9)
        assertTrue(root.getValue("muted").jsonPrimitive.boolean)
        assertEquals("repeat_one", root.getValue("play_mode").jsonPrimitive.content)
        assertFalse(root.getValue("eq_enabled").jsonPrimitive.boolean)
        assertEquals("custom", root.getValue("eq_preset").jsonPrimitive.content)
        val gains = root.getValue("eq_gains_db").jsonArray
        assertEquals(10, gains.size)
        assertEquals(1.0, gains[0].jsonPrimitive.double, 0.0)
        assertTrue(root.getValue("loudness_enabled").jsonPrimitive.boolean)
        assertTrue(root.getValue("auto_check_updates").jsonPrimitive.boolean)
        assertEquals(
            "https://updates.example.com/latest.json",
            root.getValue("update_url").jsonPrimitive.content,
        )
        assertFalse(root.getValue("close_to_tray").jsonPrimitive.boolean)
        assertEquals(1.25, root.getValue("playback_speed").jsonPrimitive.double, 0.0)
        assertEquals(
            listOf("alpha", "beta"),
            root.getValue("online_sources").jsonArray.map { it.jsonPrimitive.content },
        )
        assertTrue(root.getValue("online_sources_set").jsonPrimitive.boolean)
        assertEquals(30, root.getValue("online_limit").jsonPrimitive.content.toInt())
        assertEquals(
            "/storage/emulated/0/Download/TuneUnseal",
            root.getValue("download_dir").jsonPrimitive.content,
        )
        assertEquals(
            listOf("sample.plugin"),
            root.getValue("disabled_plugins").jsonArray.map { it.jsonPrimitive.content },
        )
        assertTrue(root.getValue("legal_notice_accepted").jsonPrimitive.boolean)

        // Round-trip through a fresh Store instance yields the same settings.
        val reloaded = Store(File(store.dataDir.parentFile, "data"), File(store.dataDir.parentFile, "cache"))
        assertEquals(settings.sanitized(), reloaded.loadSettings())
        assertNoTempFiles(store.dataDir)
    }

    @Test
    fun saveSettingsAppliesSanitizeBeforeWriting() {
        val store = newStore()
        store.saveSettings(
            Settings(
                volume = 9.0,
                eqPreset = "bogus",
                eqGainsDb = listOf(99.0),
                autoCheckUpdates = true,
                updateUrl = "http://example.com/manifest.json",
                playbackSpeed = 7.0,
                onlineLimit = 999,
                onlineSources = listOf(" alpha ", "alpha"),
                onlineSourcesSet = true,
                downloadDir = "relative/dir",
                disabledPlugins = listOf(" beta.two ", "alpha.one", "INVALID", "alpha.one"),
            ),
        )
        val root = JsonCodec.parse(File(store.dataDir, "settings.json").readText(Charsets.UTF_8)).jsonObject
        assertEquals(1.0, root.getValue("volume").jsonPrimitive.double, 0.0)
        assertEquals("flat", root.getValue("eq_preset").jsonPrimitive.content)
        val gains = root.getValue("eq_gains_db").jsonArray
        assertEquals(10, gains.size)
        assertEquals(12.0, gains[0].jsonPrimitive.double, 0.0)
        assertEquals("", root.getValue("update_url").jsonPrimitive.content)
        assertFalse(root.getValue("auto_check_updates").jsonPrimitive.boolean)
        assertEquals(1.0, root.getValue("playback_speed").jsonPrimitive.double, 0.0)
        assertEquals(50, root.getValue("online_limit").jsonPrimitive.content.toInt())
        assertEquals(
            listOf("alpha"),
            root.getValue("online_sources").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("", root.getValue("download_dir").jsonPrimitive.content)
        assertEquals(
            listOf("alpha.one", "beta.two"),
            root.getValue("disabled_plugins").jsonArray.map { it.jsonPrimitive.content },
        )
        assertNoTempFiles(store.dataDir)
    }

    @Test
    fun invalidSettingsJsonIsBackedUpAndFallsBackToDefaults() {
        val invalidPayloads = listOf(
            "{ not valid json",
            "",
            "[]",
            "null",
            "{\"theme\": \"blue\"}",
            "{\"play_mode\": \"RepeatAll\"}",
            "{\"theme\": null}",
            "{\"volume\": \"loud\"}",
            "{\"volume\": null}",
            "{\"muted\": 1}",
            "{\"eq_gains_db\": [0.0, 0.0]}",
            "{\"eq_gains_db\": [0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, \"x\"]}",
            "{\"online_limit\": -1}",
            "{\"online_limit\": 1.5}",
            "{\"online_limit\": 4294967296}",
            "{\"online_limit\": 18446744073709551616}",
            "{\"online_sources\": \"alpha\"}",
            "{\"disabled_plugins\": [1]}",
            "{\"playback_speed\": 1e999}",
            "{\"theme\":\"dark\"} trailing",
            // Non-standard bare literals / numbers that kotlinx accepts but serde_json rejects.
            "{\"theme\": dark}",
            "{\"theme\": 'dark'}",
            "{\"online_limit\": 01}",
            "{\"online_limit\": +5}",
            "{\"volume\": .5}",
            "{\"volume\": NaN}",
            "{\"volume\": Infinity}",
            "{\"online_sources\": [alpha]}",
            "{\"eq_gains_db\": [0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,]}",
            "\uFEFF{\"theme\":\"dark\"}",
        )
        for (payload in invalidPayloads) {
            val store = newStore()
            val file = File(store.dataDir, "settings.json")
            file.writeText(payload, Charsets.UTF_8)
            assertEquals("payload should fall back to defaults: $payload", Settings(), store.loadSettings())
            assertFalse("settings.json should be moved aside: $payload", file.exists())
            assertTrue("corrupt backup should exist: $payload", File(store.dataDir, "settings.json.corrupt").exists())
        }
    }

    @Test
    fun standardJsonEscapeSequencesAreAccepted() {
        val store = newStore()
        File(store.dataDir, "settings.json").writeText(
            "{\"theme\": \"\\u0064ark\", \"online_sources\": [\"alpha\\u002d1\"], \"online_sources_set\": true}",
            Charsets.UTF_8,
        )
        val loaded = store.loadSettings()
        assertEquals(ThemeMode.DARK, loaded.theme)
        assertEquals(listOf("alpha-1"), loaded.onlineSources)
        assertFalse(File(store.dataDir, "settings.json.corrupt").exists())
    }

    @Test
    fun emptyObjectDecodesToDefaultSettings() {
        val store = newStore()
        File(store.dataDir, "settings.json").writeText("{}", Charsets.UTF_8)
        assertEquals(Settings(), store.loadSettings())
        assertFalse(File(store.dataDir, "settings.json.corrupt").exists())
    }

    @Test
    fun hugeOnlineLimitIsAcceptedAndClampedLikeU32() {
        val store = newStore()
        File(store.dataDir, "settings.json").writeText("{\"online_limit\": 4000000000}", Charsets.UTF_8)
        assertEquals(50, store.loadSettings().onlineLimit)
        assertFalse(File(store.dataDir, "settings.json.corrupt").exists())
    }

    @Test
    fun canonicalJsonBuildersHandleUnicode() {
        val store = newStore()
        val settings = Settings(eqPreset = "custom", onlineSources = listOf("音源一", "音源二"), onlineSourcesSet = true)
        store.saveSettings(settings)
        assertEquals(settings.sanitized(), Store(store.dataDir, store.cacheDir).loadSettings())
        val root = JsonCodec.parse(File(store.dataDir, "settings.json").readText(Charsets.UTF_8)).jsonObject
        val sources = root.getValue("online_sources") as JsonArray
        assertEquals("音源一", (sources[0] as JsonPrimitive).content)
    }

    @Test
    fun encodedSettingsAlwaysCarryTenGainBandsEvenForOddInput() {
        val store = newStore()
        // saveSettings sanitizes first; even a direct encoder call normalizes the array.
        val encoded = ModelJson.encodeSettings(Settings(eqGainsDb = listOf(2.0)))
        assertEquals(10, (encoded["eq_gains_db"] as JsonArray).size)
        store.saveSettings(Settings(eqGainsDb = List(3) { 1.0 }))
        val root = JsonCodec.parse(File(store.dataDir, "settings.json").readText(Charsets.UTF_8)).jsonObject
        assertEquals(10, (root["eq_gains_db"] as JsonArray).size)
        assertEquals(JsonObject(emptyMap()), JsonObject(emptyMap()))
    }
}
