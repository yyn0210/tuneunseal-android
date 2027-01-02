package com.janeluo.tuneunseal.online

import com.janeluo.tuneunseal.model.CAPABILITY_CLI
import com.janeluo.tuneunseal.model.CAPABILITY_ONLINE_SEARCH
import com.janeluo.tuneunseal.model.CAPABILITY_UI
import com.janeluo.tuneunseal.model.PLUGIN_API_VERSION
import com.janeluo.tuneunseal.model.PLUGIN_HOST_APP_VERSION
import com.janeluo.tuneunseal.model.PLUGIN_SCHEMA
import com.janeluo.tuneunseal.model.PluginManifest
import com.janeluo.tuneunseal.plugin.host.InstalledPlugin
import com.janeluo.tuneunseal.plugin.host.PluginManager
import com.janeluo.tuneunseal.plugin.host.PermissionPrompter
import com.janeluo.tuneunseal.plugin.audit.PluginAuditLog
import com.janeluo.tuneunseal.plugin.file.MapDocumentIoProvider
import com.janeluo.tuneunseal.plugin.secret.AesGcmSecretCipher
import com.janeluo.tuneunseal.store.Store
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OnlineSourcesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun manifest(
        id: String,
        name: String = "示例插件",
        version: String = "1.0.0",
        capabilities: List<String> = listOf(CAPABILITY_ONLINE_SEARCH),
    ): PluginManifest = PluginManifest(
        schema = PLUGIN_SCHEMA,
        id = id,
        name = name,
        version = version,
        apiVersion = PLUGIN_API_VERSION,
        minAppVersion = "0.6.0",
        capabilities = capabilities,
    )

    private fun plugin(
        id: String,
        name: String = "示例插件$id",
        capabilities: List<String> = listOf(CAPABILITY_ONLINE_SEARCH),
        enabled: Boolean = true,
        valid: Boolean = true,
    ): InstalledPlugin {
        val m = manifest(id, name, capabilities = capabilities)
        return InstalledPlugin(
            directoryName = id,
            manifest = if (valid) m else null,
            invalidReason = if (valid) null else "清单无效",
            enabled = if (valid) enabled else false,
            name = if (valid) name else id,
            id = id,
            version = if (valid) "1.0.0" else "",
        )
    }

    // ---- source discovery

    @Test
    fun `sort sources is deterministic by id then name`() {
        val sources = listOf(
            OnlinePluginSource("beta", "乙", "1.0"),
            OnlinePluginSource("alpha", "自定义", "1.0"),
            OnlinePluginSource("alpha", "甲", "1.0"),
        )
        assertEquals(
            listOf(
                OnlinePluginSource("alpha", "甲", "1.0"),
                OnlinePluginSource("alpha", "自定义", "1.0"),
                OnlinePluginSource("beta", "乙", "1.0"),
            ),
            sortOnlineSources(sources),
        )
    }

    @Test
    fun `discover sources keeps only valid enabled online search plugins`() {
        val plugins = listOf(
            plugin("gamma", "示例插件丙"),
            plugin("alpha", "自定义插件"),
            plugin("beta", "示例插件甲", enabled = false),
            plugin("delta", "示例插件丁"),
            plugin("tool", "无能力插件", capabilities = listOf(CAPABILITY_UI, CAPABILITY_CLI)),
            plugin("broken", valid = false),
        )
        assertEquals(
            listOf(
                OnlinePluginSource("alpha", "自定义插件", "1.0.0"),
                OnlinePluginSource("delta", "示例插件丁", "1.0.0"),
                OnlinePluginSource("gamma", "示例插件丙", "1.0.0"),
            ),
            discoverOnlineSources(plugins),
        )
        assertTrue(discoverOnlineSources(emptyList()).isEmpty())
    }

    @Test
    fun `discover sources from plugin manager reads installed manifests and enable settings`() {
        val root = tmp.newFolder()
        val data = File(root, "data").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        val store = Store(data, cache).apply { ensureDirs() }
        val provider = MapDocumentIoProvider()
        val manager = PluginManager(
            store = store,
            documentIoProvider = provider,
            directoryChecker = provider,
            cipher = AesGcmSecretCipher(ByteArray(32) { 5 }),
            prompter = PermissionPrompter.NON_INTERACTIVE,
            audit = PluginAuditLog(data),
        )
        val pluginsDir = manager.pluginsDir().apply { mkdirs() }
        val minimalWasm = byteArrayOf(
            0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00,
            0x05, 0x03, 0x01, 0x00, 0x01,
            0x07, 0x0a, 0x01, 0x06, 0x6d, 0x65, 0x6d, 0x6f, 0x72, 0x79, 0x02, 0x00,
        )
        fun writePlugin(dirName: String, id: String, name: String, capabilities: String, enabled: Boolean = true) {
            val dir = File(pluginsDir, dirName).apply { mkdirs() }
            File(dir, "plugin.json").writeText(
                """{"schema":"$PLUGIN_SCHEMA","id":"$id","name":"$name","version":"1.0.0","api_version":2,"min_app_version":"0.6.0","capabilities":$capabilities,"permissions":{"network_hosts":[],"file_read":false,"file_write":false}}""",
            )
            File(dir, "plugin.wasm").writeBytes(minimalWasm)
            if (!enabled) {
                store.saveSettings(store.loadSettings().withPluginEnabled(id, false))
            }
        }
        writePlugin("alpha", "com.example.alpha", "合成甲", """["$CAPABILITY_ONLINE_SEARCH"]""")
        writePlugin("beta", "com.example.beta", "合成乙", """["$CAPABILITY_ONLINE_SEARCH"]""", enabled = false)
        writePlugin("tool", "com.example.tool", "合成工具", """["$CAPABILITY_UI"]""")
        // Broken manifest that still mentions online-search counts as invalid online.
        File(File(pluginsDir, "broken").apply { mkdirs() }, "plugin.json")
            .writeText("""{"capabilities":["$CAPABILITY_ONLINE_SEARCH"]}""")

        assertEquals(
            listOf(OnlinePluginSource("com.example.alpha", "合成甲", "1.0.0")),
            discoverOnlineSources(manager),
        )
        assertEquals(OnlinePluginAvailability.READY, classifyOnlineAvailability(manager))
    }

    @Test
    fun `classify availability distinguishes not installed from disabled or invalid`() {
        val root = tmp.newFolder()
        val data = File(root, "data").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        val store = Store(data, cache).apply { ensureDirs() }
        val provider = MapDocumentIoProvider()
        val manager = PluginManager(
            store = store,
            documentIoProvider = provider,
            directoryChecker = provider,
            cipher = AesGcmSecretCipher(ByteArray(32) { 5 }),
            prompter = PermissionPrompter.NON_INTERACTIVE,
            audit = PluginAuditLog(data),
        )
        manager.pluginsDir().mkdirs()
        assertEquals(OnlinePluginAvailability.NOT_INSTALLED, classifyOnlineAvailability(manager))

        val broken = File(manager.pluginsDir(), "broken").apply { mkdirs() }
        File(broken, "plugin.json").writeText("{oops")
        assertEquals(OnlinePluginAvailability.NOT_INSTALLED, classifyOnlineAvailability(manager))

        File(broken, "plugin.json").writeText(
            """{"schema":"$PLUGIN_SCHEMA","id":"com.example.broken","name":"坏插件","version":"1.0.0","api_version":2,"min_app_version":"0.6.0","capabilities":["$CAPABILITY_ONLINE_SEARCH"],"permissions":{"network_hosts":[],"file_read":false,"file_write":false}}""",
        )
        // Manifest mentions online-search but is invalid (missing wasm entry).
        assertEquals(OnlinePluginAvailability.DISABLED_OR_INVALID, classifyOnlineAvailability(manager))
    }

    @Test
    fun `plugin availability truth table`() {
        assertEquals(OnlinePluginAvailability.READY, onlinePluginAvailability(1, 1, 0))
        assertEquals(OnlinePluginAvailability.READY, onlinePluginAvailability(2, 3, 1))
        assertEquals(OnlinePluginAvailability.NOT_INSTALLED, onlinePluginAvailability(0, 0, 0))
        assertEquals(OnlinePluginAvailability.DISABLED_OR_INVALID, onlinePluginAvailability(0, 1, 0))
        assertEquals(OnlinePluginAvailability.DISABLED_OR_INVALID, onlinePluginAvailability(0, 0, 1))
        assertEquals(OnlinePluginAvailability.DISABLED_OR_INVALID, onlinePluginAvailability(0, 2, 1))
    }

    @Test
    fun `manifest text capability detection is best effort and never throws`() {
        assertTrue(manifestTextMayBeOnlineSearch("""{"capabilities":["online-search"]}"""))
        assertTrue(manifestTextMayBeOnlineSearch("""{"capabilities":["ui","online-search"]}"""))
        assertFalse(manifestTextMayBeOnlineSearch("""{"capabilities":["ui"]}"""))
        assertFalse(manifestTextMayBeOnlineSearch("""{"capabilities":[]}"""))
        assertFalse(manifestTextMayBeOnlineSearch("""{"capabilities":"online-search"}"""))
        // Lenient: any string entry matching the capability is enough for the broken-manifest hint.
        assertTrue(manifestTextMayBeOnlineSearch("""{"capabilities":[1,"online-search"]}"""))
        assertFalse(manifestTextMayBeOnlineSearch("""{}"""))
        assertFalse(manifestTextMayBeOnlineSearch("""[]"""))
        assertFalse(manifestTextMayBeOnlineSearch("{oops"))
        assertFalse(manifestTextMayBeOnlineSearch(""))
    }

    // ---- pure UI helpers

    @Test
    fun `download dir hint shows only leaf directory`() {
        assertEquals("下载到：…/Download", onlineDownloadDirHint("/storage/emulated/0/Download"))
        assertEquals("下载到：…/Music", onlineDownloadDirHint("/storage/emulated/0/Music/"))
        val winPath = "C" + ":\\" + "Users\\tester\\Music\\"
        assertEquals("下载到：…\\Music", onlineDownloadDirHint(winPath))
        assertEquals("下载到：…/Music", onlineDownloadDirHint("Music"))
        assertEquals("下载到：…", onlineDownloadDirHint(""))
        assertEquals("下载到：…", onlineDownloadDirHint("///"))
    }

    @Test
    fun `result state selects searching error filter hidden and result panels`() {
        assertEquals(
            OnlineResultState.Searching,
            onlineResultState(true, true, true, 0, 0, 0, false),
        )
        assertEquals(
            OnlineResultState.AllFailed,
            onlineResultState(false, true, false, 0, 0, 0, false),
        )
        assertEquals(
            OnlineResultState.FilterNoHit,
            onlineResultState(false, false, true, 0, 3, 1, false),
        )
        assertEquals(
            OnlineResultState.AllHidden,
            onlineResultState(false, false, false, 0, 0, 2, false),
        )
        // Toggling hidden rows on turns AllHidden into Results.
        assertEquals(
            OnlineResultState.Results,
            onlineResultState(false, false, false, 2, 0, 2, true),
        )
        assertEquals(
            OnlineResultState.NoResult,
            onlineResultState(false, false, false, 0, 0, 0, false),
        )
        assertEquals(
            OnlineResultState.Results,
            onlineResultState(false, false, false, 1, 1, 0, false),
        )
    }

    @Test
    fun `hidden summary counts and formats no link and trial clip rows`() {
        val tracks = listOf(
            testTrack(id = "1", playable = true, hiddenReason = null),
            testTrack(id = "2", playable = false, hiddenReason = HiddenReason.NO_LINK),
            testTrack(id = "3", playable = false, hiddenReason = HiddenReason.TRIAL_CLIP),
            testTrack(id = "4", playable = false, hiddenReason = HiddenReason.TRIAL_CLIP),
            testTrack(id = "5", playable = false, hiddenReason = null),
        )
        assertEquals(2 to 2, onlineHiddenCounts(tracks))
        assertEquals("已隐藏 4 首（未找到直链 2 / 仅试听 2）", hiddenSummaryText(tracks))
        assertEquals("已隐藏 0 首（未找到直链 0 / 仅试听 0）", hiddenSummaryText(listOf(testTrack())))
    }

    @Test
    fun `visible tracks hide unplayable unless toggled and apply filter`() {
        val playable = testTrack(id = "1", title = "晴天", artist = "周杰伦", album = "叶惠美", playable = true)
        val hidden = testTrack(
            id = "2",
            title = "晴天 试听",
            artist = "周杰伦",
            album = "叶惠美",
            playable = false,
            hiddenReason = HiddenReason.TRIAL_CLIP,
        )
        assertEquals(listOf(playable), visibleOnlineTracks(listOf(playable, hidden), false, ""))
        assertEquals(listOf(playable, hidden), visibleOnlineTracks(listOf(playable, hidden), true, ""))
        assertEquals(listOf(hidden), visibleOnlineTracks(listOf(playable, hidden), true, "试听"))
        assertEquals(
            listOf(playable, hidden),
            visibleOnlineTracks(listOf(playable, hidden), true, "歌手:周杰伦"),
        )
        assertEquals(emptyList<OnlineTrack>(), visibleOnlineTracks(listOf(playable, hidden), false, "专辑:不存在"))
    }

    @Test
    fun `search validation message covers empty query install state and source selection`() {
        assertEquals(
            "请输入关键词",
            onlineSearchValidationMessage("   ", OnlinePluginAvailability.NOT_INSTALLED, 0),
        )
        assertEquals(
            "尚未安装在线搜索插件，请前往「插件管理」安装并启用插件",
            onlineSearchValidationMessage("晴天", OnlinePluginAvailability.NOT_INSTALLED, 0),
        )
        assertEquals(
            "在线搜索插件未启用，请前往「插件管理」启用插件后重试",
            onlineSearchValidationMessage("晴天", OnlinePluginAvailability.DISABLED_OR_INVALID, 0),
        )
        assertEquals(
            "至少勾选一个音源",
            onlineSearchValidationMessage("晴天", OnlinePluginAvailability.READY, 0),
        )
        assertNull(onlineSearchValidationMessage("晴天", OnlinePluginAvailability.READY, 1))
    }
}
