package com.janeluo.tuneunseal.store

import com.janeluo.tuneunseal.model.FileGrant
import com.janeluo.tuneunseal.model.GrantMode
import com.janeluo.tuneunseal.model.LibraryData
import com.janeluo.tuneunseal.model.Playlist
import com.janeluo.tuneunseal.model.PluginGrants
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.model.SessionState
import com.janeluo.tuneunseal.model.Settings
import com.janeluo.tuneunseal.model.Track
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FixtureInteropTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun newStore(): Store {
        val root = tempFolder.newFolder()
        val store = Store(File(root, "data"), File(root, "cache"))
        store.ensureDirs()
        return store
    }

    private fun readJson(store: Store, name: String) =
        JsonCodec.parse(File(store.dataDir, name).readText(Charsets.UTF_8))

    // -----------------------------------------------------------------------
    // library.json
    // -----------------------------------------------------------------------

    @Test
    fun libraryFixtureDecodesTracksWithDefaultsAndIgnoresUnknownFields() {
        val store = newStore()
        installFixture(store.dataDir, "library.json", "library.json")

        val library = store.loadLibrary()
        assertEquals(listOf("/storage/emulated/0/Music"), library.roots)
        assertEquals(2, library.tracks.size)
        assertEquals(
            Track(
                id = "track-1",
                path = "/storage/emulated/0/Music/hello.mp3",
                title = "Hello World",
                artist = "Example Artist",
                album = "Example Album",
                durationMs = 123456L,
                format = "mp3",
                coverPath = "/storage/emulated/0/Music/cover.jpg",
                lyrics = "[00:01.00]Hello",
                addedAtMs = 1700000000000L,
            ),
            library.tracks[0],
        )
        // Missing optional fields fall back to desktop defaults.
        assertEquals(
            Track(
                id = "track-2",
                path = "/storage/emulated/0/Music/minimal.flac",
                title = "Minimal",
                artist = "",
                album = "",
                durationMs = 0L,
                format = "",
                coverPath = null,
                lyrics = null,
                addedAtMs = 0L,
            ),
            library.tracks[1],
        )
        assertFalse(File(store.dataDir, "library.json.corrupt").exists())

        // Re-encoding emits the desktop field set/order and drops unknown keys.
        store.saveLibrary(library)
        val text = File(store.dataDir, "library.json").readText(Charsets.UTF_8)
        assertFalse(text.contains("unknown_track_field"))
        assertFalse(text.contains("unknown_top_field"))
        val root = readJson(store, "library.json").jsonObject
        assertEquals(listOf("roots", "tracks"), root.keys.toList())
        val firstTrack = root.getValue("tracks").jsonArray[0].jsonObject
        assertEquals(
            listOf(
                "id", "path", "title", "artist", "album", "duration_ms", "format",
                "cover_path", "lyrics", "added_at_ms",
            ),
            firstTrack.keys.toList(),
        )
        val secondTrack = root.getValue("tracks").jsonArray[1].jsonObject
        assertEquals(JsonNull, secondTrack["cover_path"])
        assertEquals(JsonNull, secondTrack["lyrics"])

        // Round-trip through a fresh store instance.
        val reopened = Store(store.dataDir, store.cacheDir)
        assertEquals(library, reopened.loadLibrary())
        assertNoTempFiles(store.dataDir)
    }

    @Test
    fun libraryRequiresIdPathTitleButOptionalFieldsMayBeAbsent() {
        val store = newStore()
        // Track with only required fields loads with defaults.
        File(store.dataDir, "library.json").writeText(
            """{"tracks":[{"id":"t1","path":"/music/a.mp3","title":"A"}]}""",
            Charsets.UTF_8,
        )
        val loaded = store.loadLibrary()
        assertEquals(listOf<String>(), loaded.roots)
        assertEquals(1, loaded.tracks.size)
        assertEquals("A", loaded.tracks[0].title)
        assertEquals("", loaded.tracks[0].artist)

        for (bad in listOf(
            """{"tracks":[{"path":"/music/a.mp3","title":"A"}]}""",
            """{"tracks":[{"id":"t1","title":"A"}]}""",
            """{"tracks":[{"id":"t1","path":"/music/a.mp3"}]}""",
            """{"tracks":[{"id":"t1","path":null,"title":"A"}]}""",
            """{"tracks":[{"id":"t1","path":"/music/a.mp3","title":"A","duration_ms":-5}]}""",
            """{"tracks":[{"id":"t1","path":"/music/a.mp3","title":"A","cover_path":123}]}""",
            """{"tracks":[{"id":"t1","path":"/music/a.mp3","title":"A","duration_ms":18446744073709551616}]}""",
            """{"tracks":{}}""",
            """[]""",
        )) {
            val s = newStore()
            File(s.dataDir, "library.json").writeText(bad, Charsets.UTF_8)
            assertEquals("bad library should reset: $bad", LibraryData(), s.loadLibrary())
            assertTrue("library corrupt backup expected: $bad", File(s.dataDir, "library.json.corrupt").exists())
        }
    }

    // -----------------------------------------------------------------------
    // playlists.json
    // -----------------------------------------------------------------------

    @Test
    fun playlistsFixtureDecodesAndRoundTrips() {
        val store = newStore()
        installFixture(store.dataDir, "playlists.json", "playlists.json")

        val playlists = store.loadPlaylists()
        assertEquals(
            listOf(
                Playlist("pl-1", "Favorites", listOf("track-1", "track-2"), 1700000000001L),
                Playlist("pl-2", "Minimal", emptyList(), 0L),
            ),
            playlists,
        )
        assertFalse(File(store.dataDir, "playlists.json.corrupt").exists())

        store.savePlaylists(playlists)
        val text = File(store.dataDir, "playlists.json").readText(Charsets.UTF_8)
        assertFalse(text.contains("\"future\""))
        val root = readJson(store, "playlists.json").jsonArray
        assertEquals(2, root.size)
        assertEquals(
            listOf("id", "name", "track_ids", "created_at_ms"),
            root[0].jsonObject.keys.toList(),
        )
        assertEquals(listOf("track-1", "track-2"), root[0].jsonObject.getValue("track_ids").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(Store(store.dataDir, store.cacheDir).loadPlaylists(), playlists)
    }

    @Test
    fun playlistsInvalidElementsResetWholeFile() {
        for (bad in listOf(
            """[{"id":"pl-1"}]""",
            """[{"name":"Missing id"}]""",
            """[{"id":"pl-1","name":"x","track_ids":"t1"}]""",
            """[{"id":"pl-1","name":"x","created_at_ms":-1}]""",
            """{"id":"pl-1","name":"not an array"}""",
            """["not an object"]""",
            """null""",
            """[{"id":"pl-1","name":"ok"}] trailing""",
        )) {
            val store = newStore()
            File(store.dataDir, "playlists.json").writeText(bad, Charsets.UTF_8)
            assertEquals("bad playlists should reset: $bad", emptyList<Playlist>(), store.loadPlaylists())
            assertTrue("playlists corrupt backup expected: $bad", File(store.dataDir, "playlists.json.corrupt").exists())
        }
    }

    // -----------------------------------------------------------------------
    // favorites.json / history.json
    // -----------------------------------------------------------------------

    @Test
    fun favoritesAndHistoryFixturesDecodeAndRoundTrip() {
        val store = newStore()
        installFixture(store.dataDir, "favorites.json", "favorites.json")
        installFixture(store.dataDir, "history.json", "history.json")

        val favorites = store.loadFavorites()
        val history = store.loadHistory()
        assertEquals(listOf("track-1", "track-3"), favorites)
        assertEquals(listOf("track-2", "track-1"), history)

        store.saveFavorites(favorites)
        store.saveHistory(history)
        val favoritesText = File(store.dataDir, "favorites.json").readText(Charsets.UTF_8)
        assertEquals("[\n  \"track-1\",\n  \"track-3\"\n]", favoritesText)
        assertEquals(favorites, Store(store.dataDir, store.cacheDir).loadFavorites())
        assertEquals(history, Store(store.dataDir, store.cacheDir).loadHistory())
    }

    @Test
    fun favoritesAndHistoryRejectNonStringArrays() {
        for (name in listOf("favorites.json", "history.json")) {
            for (bad in listOf("""{"a":"b"}""", """[1,2]""", """["a", null]""", """["a",]""", """"a"""")) {
                val store = newStore()
                File(store.dataDir, name).writeText(bad, Charsets.UTF_8)
                val loaded = if (name == "favorites.json") store.loadFavorites() else store.loadHistory()
                assertEquals("bad $name should reset: $bad", emptyList<String>(), loaded)
                assertTrue(File(store.dataDir, "$name.corrupt").exists())
            }
        }
    }

    // -----------------------------------------------------------------------
    // session.json
    // -----------------------------------------------------------------------

    @Test
    fun sessionFixtureDecodesQueueItemsAndDefaults() {
        val store = newStore()
        installFixture(store.dataDir, "session.json", "session.json")

        val session = store.loadSession()
        assertEquals(2, session.queue.size)
        assertEquals(
            QueueItem(
                id = "track-1",
                title = "Hello World",
                artist = "Example Artist",
                album = "Example Album",
                path = "/storage/emulated/0/Music/hello.mp3",
                durationMs = 123456L,
                sourceLabel = null,
            ),
            session.queue[0],
        )
        // Missing artist/album default to empty; unknown key ignored.
        assertEquals(
            QueueItem(
                id = "q-2",
                title = "Remote Track",
                artist = "",
                album = "",
                path = "https://cdn.example.com/audio/remote.m4a",
                durationMs = 5000L,
                sourceLabel = "Example Source",
            ),
            session.queue[1],
        )
        assertEquals(1, session.currentIndex)
        assertEquals(1200L, session.positionMs)
        assertFalse(File(store.dataDir, "session.json.corrupt").exists())

        store.saveSession(session)
        val text = File(store.dataDir, "session.json").readText(Charsets.UTF_8)
        assertFalse(text.contains("unknown"))
        val root = readJson(store, "session.json").jsonObject
        assertEquals(listOf("queue", "current_index", "position_ms"), root.keys.toList())
        val second = root.getValue("queue").jsonArray[1].jsonObject
        assertEquals(
            listOf("id", "title", "artist", "album", "path", "duration_ms", "source_label"),
            second.keys.toList(),
        )
        assertTrue(second.getValue("path").jsonPrimitive.content.startsWith("https://"))
        assertEquals(session, Store(store.dataDir, store.cacheDir).loadSession())
    }

    @Test
    fun sessionOutOfRangeIndexIsResetOnLoadWithoutRewritingFile() {
        val store = newStore()
        installFixture(store.dataDir, "session-out-of-range.json", "session.json")
        val rawBefore = File(store.dataDir, "session.json").readText(Charsets.UTF_8)

        val loaded = store.loadSession()
        assertEquals(1, loaded.queue.size)
        assertNull(loaded.currentIndex)
        assertEquals(0L, loaded.positionMs)
        // load_session sanitizes in memory only; the file is untouched.
        assertEquals(rawBefore, File(store.dataDir, "session.json").readText(Charsets.UTF_8))
        assertFalse(File(store.dataDir, "session.json.corrupt").exists())

        // Index exactly equal to queue length is also out of range.
        File(store.dataDir, "session.json").writeText(
            """{"queue":[{"id":"a","title":"A","path":"/a.mp3"}],"current_index":1,"position_ms":55}""",
            Charsets.UTF_8,
        )
        val boundary = store.loadSession()
        assertNull(boundary.currentIndex)
        assertEquals(0L, boundary.positionMs)
    }

    @Test
    fun sessionWithoutCurrentIndexOrQueueLoadsEmptyDefaults() {
        val store = newStore()
        File(store.dataDir, "session.json").writeText("{}", Charsets.UTF_8)
        assertEquals(SessionState(), store.loadSession())
        assertFalse(File(store.dataDir, "session.json.corrupt").exists())

        // A null current_index is valid and does not reset position_ms.
        File(store.dataDir, "session.json").writeText(
            """{"queue":[{"id":"a","title":"A","path":"/a.mp3"}],"current_index":null,"position_ms":700}""",
            Charsets.UTF_8,
        )
        val loaded = store.loadSession()
        assertEquals(1, loaded.queue.size)
        assertNull(loaded.currentIndex)
        assertEquals(700L, loaded.positionMs)
        assertFalse(File(store.dataDir, "session.json.corrupt").exists())
    }

    @Test
    fun sessionInvalidShapesAreCorrupt() {
        for (bad in listOf(
            """[]""",
            """{"queue":"nope"}""",
            """{"queue":[{"id":"a","title":"A"}]}""",
            """{"current_index":-1}""",
            """{"current_index":"0"}""",
            """{"position_ms":-3}""",
            """{"queue":[{"id":"a","title":"A","path":"/a.mp3","duration_ms":1.5}]}""",
            """{"queue":[{"id":"a","title":"A","path":"/a.mp3","source_label":5}]}""",
        )) {
            val store = newStore()
            File(store.dataDir, "session.json").writeText(bad, Charsets.UTF_8)
            assertEquals("bad session should reset: $bad", SessionState(), store.loadSession())
            assertTrue(File(store.dataDir, "session.json.corrupt").exists())
        }
    }

    @Test
    fun sessionHugeCurrentIndexSanitizesToNull() {
        val store = newStore()
        File(store.dataDir, "session.json").writeText(
            """{"queue":[{"id":"a","title":"A","path":"/a.mp3"}],"current_index":4000000000,"position_ms":10}""",
            Charsets.UTF_8,
        )
        val loaded = store.loadSession()
        assertNull(loaded.currentIndex)
        assertEquals(0L, loaded.positionMs)
        assertFalse(File(store.dataDir, "session.json.corrupt").exists())
    }

    // -----------------------------------------------------------------------
    // lyric_offsets.json
    // -----------------------------------------------------------------------

    @Test
    fun lyricOffsetsFixtureClampsDropsAndSorts() {
        val store = newStore()
        installFixture(store.dataDir, "lyric_offsets.json", "lyric_offsets.json")

        val offsets = store.loadLyricOffsets()
        assertEquals(
            linkedMapOf("clamped" to 10000L, "track-1" to 500L, "track-2" to -10000L),
            offsets,
        )
        assertEquals(listOf("clamped", "track-1", "track-2"), offsets.keys.toList())
        assertFalse(File(store.dataDir, "lyric_offsets.json.corrupt").exists())

        store.saveLyricOffsets(
            mapOf(
                "z" to 0L,
                "b" to -32_000L,
                "a" to 500L,
                "c" to 32_000L,
            ),
        )
        val root = readJson(store, "lyric_offsets.json").jsonObject
        assertEquals(listOf("a", "b", "c"), root.keys.toList())
        assertEquals(JsonPrimitive(500L), root["a"])
        assertEquals(JsonPrimitive(-10_000L), root["b"])
        assertEquals(JsonPrimitive(10_000L), root["c"])
        assertNull(root["z"])
        assertEquals(
            mapOf("a" to 500L, "b" to -10_000L, "c" to 10_000L),
            Store(store.dataDir, store.cacheDir).loadLyricOffsets(),
        )
        assertNoTempFiles(store.dataDir)
    }

    @Test
    fun lyricOffsetsNonObjectOrInvalidJsonIsCorrupt() {
        for (bad in listOf("""[1, 2]""", """"text"""", """123""", """null""", """{ broken""")) {
            val store = newStore()
            File(store.dataDir, "lyric_offsets.json").writeText(bad, Charsets.UTF_8)
            assertTrue("bad offsets should reset: $bad", store.loadLyricOffsets().isEmpty())
            assertTrue("offsets corrupt backup expected: $bad", File(store.dataDir, "lyric_offsets.json.corrupt").exists())
        }
        // Valid object with only illegal entries is NOT corruption.
        val store = newStore()
        File(store.dataDir, "lyric_offsets.json").writeText(
            """{"bad": "oops", "zero": 0, "float": 1.5, "huge": 99999999999999999999999}""",
            Charsets.UTF_8,
        )
        assertTrue(store.loadLyricOffsets().isEmpty())
        assertFalse(File(store.dataDir, "lyric_offsets.json.corrupt").exists())
    }

    // -----------------------------------------------------------------------
    // plugin-config/<id>.json and plugin-permissions/<id>.json
    // -----------------------------------------------------------------------

    @Test
    fun pluginConfigFixtureDecodesSavesAndSortsKeys() {
        val store = newStore()
        store.pluginConfigDir().mkdirs()
        File(store.pluginConfigDir(), "sample.plugin.json").writeBytes(
            fixtureText("plugin-config/sample.plugin.json").toByteArray(Charsets.UTF_8),
        )

        val values = store.loadPluginConfig("sample.plugin")
        assertEquals(
            listOf("enabled", "endpoint", "labels", "limit", "nested"),
            values.keys.toList(),
        )
        assertEquals(JsonPrimitive("https://example.com/api"), values["endpoint"])
        assertEquals(JsonPrimitive(20), values["limit"])
        assertEquals(JsonPrimitive(true), values["enabled"])
        assertEquals(
            JsonArray(listOf(JsonPrimitive("alpha"), JsonPrimitive("beta"))),
            values["labels"],
        )
        val nested = values["nested"] as JsonObject
        assertEquals(JsonNull, nested["value"])

        val saved = store.savePluginConfig(
            "sample.plugin",
            linkedMapOf(
                "zeta" to JsonPrimitive(1),
                "alpha" to JsonPrimitive("x"),
            ),
        )
        assertEquals(Unit, saved)
        val raw = File(store.pluginConfigDir(), "sample.plugin.json").readText(Charsets.UTF_8)
        assertTrue(raw.startsWith("{\n  \"alpha\": \"x\",\n  \"zeta\": 1"))
        assertEquals(
            mapOf("alpha" to JsonPrimitive("x"), "zeta" to JsonPrimitive(1)),
            Store(store.dataDir, store.cacheDir).loadPluginConfig("sample.plugin"),
        )
    }

    @Test
    fun pluginConfigMissingOrCorruptFallsBackToEmptyMap() {
        val store = newStore()
        assertTrue(store.loadPluginConfig("sample.plugin").isEmpty())
        assertFalse(File(store.pluginConfigDir(), "sample.plugin.json.corrupt").exists())

        store.pluginConfigDir().mkdirs()
        for (bad in listOf("""["not","object"]""", """{ bad""", """null""")) {
            val s = newStore()
            s.pluginConfigDir().mkdirs()
            File(s.pluginConfigDir(), "sample.plugin.json").writeText(bad, Charsets.UTF_8)
            assertTrue("bad config should reset: $bad", s.loadPluginConfig("sample.plugin").isEmpty())
            assertTrue(File(s.pluginConfigDir(), "sample.plugin.json.corrupt").exists())
        }
    }

    @Test
    fun pluginConfigSaveEnforcesSizeLimitAndValidPluginId() {
        val store = newStore()
        val huge = "x".repeat(MAX_TEST_CONFIG_BYTES)
        val ex = expectThrows<com.janeluo.tuneunseal.model.CoreError.InvalidInput> {
            store.savePluginConfig("sample.plugin", mapOf("blob" to JsonPrimitive(huge)))
        }
        assertEquals("插件配置过大（上限 512 KB）", ex.message)
        assertFalse(File(store.pluginConfigDir(), "sample.plugin.json").exists())

        expectThrows<com.janeluo.tuneunseal.model.CoreError.InvalidInput> {
            store.savePluginConfig("../escape", mapOf("a" to JsonPrimitive(1)))
        }
        expectThrows<com.janeluo.tuneunseal.model.CoreError.InvalidInput> {
            store.loadPluginConfig("../escape")
        }
        expectThrows<com.janeluo.tuneunseal.model.CoreError.InvalidInput> {
            store.savePluginGrants("bad id", PluginGrants())
        }
        expectThrows<com.janeluo.tuneunseal.model.CoreError.InvalidInput> {
            store.loadPluginGrants("x")
        }
        assertNoTempFiles(store.pluginConfigDir())
    }

    @Test
    fun pluginGrantsFixtureDecodesNormalizesAndRoundTrips() {
        val store = newStore()
        store.pluginPermissionsDir().mkdirs()
        File(store.pluginPermissionsDir(), "sample.plugin.json").writeBytes(
            fixtureText("plugin-permissions/sample.plugin.json").toByteArray(Charsets.UTF_8),
        )

        val grants = store.loadPluginGrants("sample.plugin")
        assertEquals(
            mapOf("api.example.com" to GrantMode.ALLOW, "cdn.example.com" to GrantMode.DENY),
            grants.network,
        )
        assertEquals(FileGrant(GrantMode.ALLOW, listOf("/storage/emulated/0/Music")), grants.fileRead)
        assertEquals(FileGrant(GrantMode.ASK, emptyList()), grants.fileWrite)
        assertEquals(GrantMode.DENY, grants.networkMode("unknown.example.com"))
        assertFalse(File(store.pluginPermissionsDir(), "sample.plugin.json.corrupt").exists())

        val normalized = store.savePluginGrants(
            "sample.plugin",
            PluginGrants(
                network = mapOf(
                    "zeta.example.com" to GrantMode.ASK,
                    "alpha.example.com" to GrantMode.ALLOW,
                ),
                fileRead = FileGrant(GrantMode.ASK, listOf("/mnt/should-drop")),
                fileWrite = FileGrant(
                    GrantMode.ALLOW,
                    listOf("  /storage/emulated/0/Download  ", "/storage/emulated/0/Download", "/mnt/out"),
                ),
            ),
        )
        assertEquals(FileGrant(GrantMode.ASK, emptyList()), normalized.fileRead)
        assertEquals(
            FileGrant(GrantMode.ALLOW, listOf("/storage/emulated/0/Download", "/mnt/out")),
            normalized.fileWrite,
        )

        val raw = File(store.pluginPermissionsDir(), "sample.plugin.json").readText(Charsets.UTF_8)
        assertFalse(raw.contains("should-drop"))
        assertTrue(raw.startsWith("{\n  \"network\": {\n    \"alpha.example.com\": \"allow\","))
        val root = JsonCodec.parse(raw).jsonObject
        assertEquals(listOf("network", "file_read", "file_write"), root.keys.toList())
        val network = root.getValue("network").jsonObject
        assertEquals(listOf("alpha.example.com", "zeta.example.com"), network.keys.toList())
        assertEquals("ask", network.getValue("zeta.example.com").jsonPrimitive.content)
        assertEquals(
            listOf("mode", "directories"),
            root.getValue("file_read").jsonObject.keys.toList(),
        )
        assertEquals(normalized, Store(store.dataDir, store.cacheDir).loadPluginGrants("sample.plugin"))
    }

    @Test
    fun pluginGrantsSaveValidatesFileGrantStructureWithoutAManifest() {
        val store = newStore()
        // Allow needs at least one directory.
        val emptyAllow = expectThrows<com.janeluo.tuneunseal.model.CoreError.InvalidInput> {
            store.savePluginGrants(
                "sample.plugin",
                PluginGrants(fileRead = FileGrant(GrantMode.ALLOW, emptyList())),
            )
        }
        assertEquals("插件 sample.plugin 的 file_read 设为 Allow 时至少需要授权一个目录", emptyAllow.message)
        // Directories must be absolute/URI and traversal-free.
        val relative = expectThrows<com.janeluo.tuneunseal.model.CoreError.InvalidInput> {
            store.savePluginGrants(
                "sample.plugin",
                PluginGrants(fileWrite = FileGrant(GrantMode.ALLOW, listOf("relative/dir"))),
            )
        }
        assertEquals("file_write 授权目录无效（relative/dir）：必须是绝对路径", relative.message)
        // At most 32 directories.
        val tooMany = expectThrows<com.janeluo.tuneunseal.model.CoreError.InvalidInput> {
            store.savePluginGrants(
                "sample.plugin",
                PluginGrants(
                    fileRead = FileGrant(
                        GrantMode.ALLOW,
                        (0 until 33).map { "/storage/emulated/0/d$it" },
                    ),
                ),
            )
        }
        assertEquals("插件 sample.plugin 的 file_read 授权目录过多（最多 32 个）", tooMany.message)
        // Nothing was persisted by the rejected saves.
        assertFalse(File(store.pluginPermissionsDir(), "sample.plugin.json").exists())
        assertNoTempFiles(store.dataDir)
    }

    @Test
    fun pluginGrantsDefaultsAndCorruptRecovery() {
        val missing = newStore()
        assertEquals(PluginGrants(), missing.loadPluginGrants("sample.plugin"))
        assertFalse(File(missing.pluginPermissionsDir(), "sample.plugin.json.corrupt").exists())

        // Missing fields inside a file fall back to per-struct defaults.
        val partial = newStore()
        partial.pluginPermissionsDir().mkdirs()
        File(partial.pluginPermissionsDir(), "sample.plugin.json").writeText(
            """{"file_read":{"mode":"allow","directories":["/mnt/a"]}}""",
            Charsets.UTF_8,
        )
        val loaded = partial.loadPluginGrants("sample.plugin")
        assertEquals(emptyMap<String, GrantMode>(), loaded.network)
        assertEquals(FileGrant(GrantMode.ALLOW, listOf("/mnt/a")), loaded.fileRead)
        assertEquals(FileGrant(GrantMode.ASK, emptyList()), loaded.fileWrite)

        // Unknown mode / wrong shapes are corrupt -> backup + defaults.
        for (bad in listOf(
            """{"network":{"api.example.com":"maybe"}}""",
            """{"file_read":{"mode":"sometimes"}}""",
            """{"file_read":{"mode":"allow","directories":"/mnt"}}""",
            """{"network":[]}""",
            """[]""",
            """{ broken""",
        )) {
            val store = newStore()
            store.pluginPermissionsDir().mkdirs()
            File(store.pluginPermissionsDir(), "sample.plugin.json").writeText(bad, Charsets.UTF_8)
            assertEquals("bad grants should reset: $bad", PluginGrants(), store.loadPluginGrants("sample.plugin"))
            assertTrue(File(store.pluginPermissionsDir(), "sample.plugin.json.corrupt").exists())
        }
    }

    // -----------------------------------------------------------------------
    // Missing files -> defaults, no side effects
    // -----------------------------------------------------------------------

    @Test
    fun missingFilesReturnDefaultsWithoutCreatingCorruptBackups() {
        val root = tempFolder.newFolder()
        val store = Store(File(root, "data"), File(root, "cache"))
        assertEquals(Settings(), store.loadSettings())
        assertEquals(LibraryData(), store.loadLibrary())
        assertEquals(emptyList<Playlist>(), store.loadPlaylists())
        assertEquals(emptyList<String>(), store.loadFavorites())
        assertEquals(emptyList<String>(), store.loadHistory())
        assertEquals(SessionState(), store.loadSession())
        assertTrue(store.loadLyricOffsets().isEmpty())
        assertTrue(store.loadPluginConfig("sample.plugin").isEmpty())
        assertEquals(PluginGrants(), store.loadPluginGrants("sample.plugin"))
        assertFalse(File(root, "data").exists())
        assertFalse(File(root, "cache").exists())
    }

    private companion object {
        const val MAX_TEST_CONFIG_BYTES = 600 * 1024
    }
}
