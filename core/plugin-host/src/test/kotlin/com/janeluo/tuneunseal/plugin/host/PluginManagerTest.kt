package com.janeluo.tuneunseal.plugin.host

import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.FileGrant
import com.janeluo.tuneunseal.model.GrantMode
import com.janeluo.tuneunseal.model.PLUGIN_SCHEMA
import com.janeluo.tuneunseal.model.PluginGrants
import com.janeluo.tuneunseal.model.parsePluginManifest
import com.janeluo.tuneunseal.plugin.audit.PluginAuditLog
import com.janeluo.tuneunseal.plugin.file.FileDocumentIo
import com.janeluo.tuneunseal.plugin.file.MapDocumentIoProvider
import com.janeluo.tuneunseal.plugin.runtime.PluginInvocation
import com.janeluo.tuneunseal.plugin.secret.AesGcmSecretCipher
import com.janeluo.tuneunseal.plugin.secret.SecretCipherUnavailableException
import com.janeluo.tuneunseal.plugin.secret.UnavailableSecretCipher
import com.janeluo.tuneunseal.store.Store
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** PH-01..PH-14 manager integration: install/overwrite/uninstall, grants, config, secrets, audit, CLI. */
class PluginManagerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fixture(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("wasm/$name.wasm")
            ?.use { it.readBytes() }
            ?: error("missing fixture wasm/$name.wasm")

    private fun manifestJson(
        id: String = "sample.plugin",
        name: String = "Sample Plugin",
        version: String = "1.0.0",
        hosts: String = """["api.example.test"]""",
        fileRead: Boolean = true,
        fileWrite: Boolean = true,
        ui: String? = null,
        capabilities: String = "[]",
        cli: String? = null,
        entry: String = "plugin.wasm",
        extra: String = "",
    ): String {
        val b = StringBuilder()
        b.append("{")
        b.append("\"schema\":\"$PLUGIN_SCHEMA\",\"id\":\"$id\",\"name\":\"$name\",")
        b.append("\"version\":\"$version\",\"api_version\":2,\"min_app_version\":\"0.4.0\",")
        b.append("\"entry\":\"$entry\",\"capabilities\":$capabilities,")
        b.append("\"permissions\":{\"network_hosts\":$hosts,\"file_read\":$fileRead,\"file_write\":$fileWrite}")
        if (ui != null) b.append(",\"ui\":$ui")
        if (cli != null) b.append(",\"cli\":$cli")
        if (extra.isNotEmpty()) b.append(",").append(extra)
        b.append("}")
        return b.toString()
    }

    private fun tupkg(
        manifest: String = manifestJson(),
        wasm: ByteArray = fixture("echo_abi"),
        wasmName: String = "plugin.wasm",
        extra: List<Pair<String, ByteArray>> = emptyList(),
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("plugin.json")); z.write(manifest.toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry(wasmName)); z.write(wasm); z.closeEntry()
            for ((name, data) in extra) {
                z.putNextEntry(ZipEntry(name)); z.write(data); z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private class Env(
        val root: File,
        val store: Store,
        val provider: MapDocumentIoProvider,
        val audit: PluginAuditLog,
        val manager: PluginManager,
    )

    private fun env(
        cipher: com.janeluo.tuneunseal.plugin.secret.PluginSecretCipher = AesGcmSecretCipher(ByteArray(32) { (it + 1).toByte() }),
        prompter: PermissionPrompter = PermissionPrompter.NON_INTERACTIVE,
    ): Env {
        val root = tmp.newFolder()
        val data = File(root, "data").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        val store = Store(data, cache)
        store.ensureDirs()
        val provider = MapDocumentIoProvider()
        val audit = PluginAuditLog(data)
        val manager = PluginManager(
            store = store,
            documentIoProvider = provider,
            directoryChecker = provider,
            cipher = cipher,
            prompter = prompter,
            audit = audit,
            nowMs = { 1234L },
        )
        return Env(root, store, provider, audit, manager)
    }

    private fun expectInvalid(fragment: String, block: () -> Unit) {
        try {
            block()
            fail("expected CoreError.InvalidInput containing: $fragment")
        } catch (e: CoreError.InvalidInput) {
            assertTrue("message=${e.message}", e.message!!.contains(fragment))
        }
    }

    @Test
    fun previewInstallScanAndAudit() {
        val e = env()
        assertTrue(e.manager.scan().isEmpty())
        expectInvalid(".tupkg") { e.manager.previewPackage(tupkg(), "sample.zip") }
        val preview = e.manager.previewPackage(tupkg(), "sample.tupkg")
        assertEquals("sample.plugin", preview.manifest.id)
        assertTrue(e.manager.scan().isEmpty())

        val manifest = e.manager.installPackage(tupkg(), "sample.tupkg")
        assertEquals("sample.plugin", manifest.id)
        assertTrue(File(e.store.dataDir, "plugins/sample.plugin/plugin.json").isFile)
        assertTrue(File(e.store.dataDir, "plugins/sample.plugin/plugin.wasm").isFile)
        val installed = e.manager.scan().single()
        assertTrue(installed.valid)
        assertTrue(installed.enabled)
        assertEquals("Sample Plugin", installed.name)
        assertEquals("1.0.0", installed.version)
        assertTrue(e.manager.isEnabled("sample.plugin"))
        val audit = e.audit.recent(10)
        assertEquals("install", audit.single().event)
        assertEquals("ok", audit.single().decision)
    }

    @Test
    fun duplicateInstallRequiresOverwriteAndReplacesDirectoryAndUndeclaredGrants() {
        val e = env()
        val v1 = tupkg(manifest = manifestJson(version = "1.0.0", hosts = """["api.example.test","old.example.test"]"""))
        e.manager.installPackage(v1, "sample.tupkg")
        expectInvalid("已安装同 ID 插件") { e.manager.installPackage(v1, "sample.tupkg") }

        // Reference-only plugin overwrite also works only with confirmation.
        val other = tupkg(manifest = manifestJson(id = "other.plugin", hosts = """["other.example.test"]"""))
        e.manager.installPackage(other, "sample.tupkg")
        expectInvalid("同 ID") { e.manager.installPackage(other, "sample.tupkg", overwrite = false) }
        e.manager.installPackage(other, "sample.tupkg", overwrite = true)

        // Save a non-default grant on v1, including a host removed in v2.
        val m1 = parsePluginManifest(manifestJson(version = "1.0.0", hosts = """["api.example.test","old.example.test"]"""))
        e.manager.updateGrants(
            m1,
            PluginGrants(
                network = mapOf("api.example.test" to GrantMode.DENY, "old.example.test" to GrantMode.ALLOW),
            ),
        )
        val v2Dir = File(e.store.dataDir, "plugins/sample.plugin")
        File(v2Dir, "stale.txt").writeText("old")
        val v2 = tupkg(
            manifest = manifestJson(version = "2.0.0", hosts = """["api.example.test"]"""),
            wasm = fixture("config_only"),
        )
        e.manager.installPackage(v2, "sample.tupkg", overwrite = true)
        assertEquals("2.0.0", e.manager.scan().first { it.id == "sample.plugin" }.version)
        assertFalse(File(v2Dir, "stale.txt").exists())

        val m2 = parsePluginManifest(manifestJson(version = "2.0.0", hosts = """["api.example.test"]"""))
        val grants = e.manager.loadGrants(m2)
        // Removed host dropped; undeclared remaining host falls back to default allow.
        assertEquals(mapOf("api.example.test" to GrantMode.ALLOW), grants.network)
        // Overwrite audit entries recorded.
        assertTrue(e.audit.recent(20).any { it.event == "install" && it.detail?.contains("overwrite=true") == true })
    }

    @Test
    fun uninstallRemovesPackageConfigSecretsGrantsAndDisabledRecord() {
        val ui = """{"placement":"sidebar","config":{"properties":{"api_key":{"type":"secret"}}}}"""
        val mJson = manifestJson(ui = ui, capabilities = """["ui"]""")
        val e = env()
        val m = e.manager.installPackage(tupkg(manifest = mJson), "sample.tupkg")
        e.manager.setSecret(m, "api_key", "secret-value")
        e.manager.saveConfig(m, emptyMap())
        e.manager.setEnabled(m.id, false)
        assertFalse(e.manager.isEnabled(m.id))
        assertTrue(e.manager.vault.secretsPath(m.id).isFile)
        assertTrue(e.store.pluginGrantsPath(m.id).isFile)

        assertTrue(e.manager.uninstall("sample.plugin"))
        assertFalse(File(e.store.dataDir, "plugins/sample.plugin").exists())
        assertFalse(e.store.pluginConfigPath(m.id).exists())
        assertFalse(e.store.pluginGrantsPath(m.id).exists())
        assertFalse(e.manager.vault.secretsPath(m.id).exists())
        assertTrue(e.manager.isEnabled(m.id))
        assertFalse(e.manager.uninstall("sample.plugin"))
        assertEquals("uninstall", e.audit.recent(1).single().event)
        expectInvalid("目录名无效") { e.manager.uninstall("../escape") }
    }

    @Test
    fun listsInvalidPluginDirectoriesAndAllowsUninstall() {
        val e = env()
        val pluginsDir = File(e.store.dataDir, "plugins").apply { mkdirs() }
        File(pluginsDir, "missing-manifest").mkdirs()
        val badManifest = File(pluginsDir, "bad-manifest").apply { mkdirs() }
        File(badManifest, "plugin.json").writeText("{broken")
        val badWasm = File(pluginsDir, "bad-wasm").apply { mkdirs() }
        File(badWasm, "plugin.json").writeText(manifestJson(id = "bad.wasm"))
        File(badWasm, "plugin.wasm").writeText("not-a-wasm")
        val missingWasm = File(pluginsDir, "missing-wasm").apply { mkdirs() }
        File(missingWasm, "plugin.json").writeText(manifestJson(id = "missing.wasm"))

        val scanned = e.manager.scan().associateBy { it.directoryName }
        assertEquals(4, scanned.size)
        assertFalse(scanned.getValue("missing-manifest").valid)
        assertTrue(scanned.getValue("missing-manifest").invalidReason!!.contains("缺少 plugin.json"))
        assertTrue(scanned.getValue("bad-manifest").invalidReason!!.contains("插件清单不是有效"))
        assertTrue(scanned.getValue("bad-wasm").invalidReason!!.contains("WASM"))
        assertTrue(scanned.getValue("missing-wasm").invalidReason!!.contains("缺少入口文件"))

        assertTrue(e.manager.uninstall("missing-manifest"))
        assertFalse(File(pluginsDir, "missing-manifest").exists())
        // Invalid entries cannot be invoked but can still be listed via visible CLI (none).
        assertTrue(e.manager.visibleCliCommands().isEmpty())
    }

    @Test
    fun enableDisablePersistsAndCallPluginEnforcesState() {
        val e = env()
        e.manager.installPackage(tupkg(), "sample.tupkg")
        val ok = e.manager.callPlugin("sample.plugin", "sample.action", "{}")
        assertTrue(ok.ok)
        assertEquals("""{"echo":"ok"}""", ok.dataJson)

        e.manager.setEnabled("sample.plugin", false)
        assertTrue(e.store.loadSettings().disabledPlugins.contains("sample.plugin"))
        expectInvalid("已停用") { e.manager.callPlugin("sample.plugin", "sample.action", "{}") }
        // Host ports also deny while disabled.
        val deniedPorts = e.manager.portsFor("sample.plugin", PluginInvocation("sample.plugin", "m", "{}"))
        assertTrue(deniedPorts.config.get().contains("permission_denied"))
        assertTrue(deniedPorts.secret.get("""{"key":"api_key"}""").contains("permission_denied"))
        assertTrue(deniedPorts.file.request("""{"op":"list","path":"/grants/0"}""").contains("permission_denied"))

        e.manager.setEnabled("sample.plugin", true)
        assertTrue(e.manager.callPlugin("sample.plugin", "sample.action", "{}").ok)
        try {
            e.manager.callPlugin("unknown.plugin", "m", "{}")
            fail("expected NotFound")
        } catch (e: CoreError.NotFound) {
            assertTrue(e.message!!.contains("未安装插件"))
        }
    }

    @Test
    fun grantsPersistValidateAndRevokeImmediatelyAffectHostPorts() {
        val e = env()
        val ui = """{"placement":"sidebar"}"""
        val m = e.manager.installPackage(
            tupkg(manifest = manifestJson(capabilities = """["ui"]""", ui = ui)),
            "sample.tupkg",
        )
        val dir = tmp.newFolder()
        File(dir, "hello.txt").writeText("world")
        val grantKey = "file://${dir.absolutePath}"
        e.provider.register(grantKey, FileDocumentIo(dir))

        val updated = e.manager.updateGrants(
            m,
            PluginGrants(
                network = mapOf("api.example.test" to GrantMode.DENY),
                fileRead = FileGrant(GrantMode.ALLOW, listOf(grantKey)),
                fileWrite = FileGrant(GrantMode.ALLOW, listOf(grantKey)),
            ),
        )
        assertEquals(GrantMode.DENY, updated.network["api.example.test"])
        assertEquals(listOf(grantKey), updated.fileRead.directories)
        assertEquals(listOf(grantKey), e.manager.loadGrants(m).fileRead.directories)

        val ports = e.manager.portsFor("sample.plugin", PluginInvocation("sample.plugin", "m", "{}"))
        val read = ports.file.request("""{"op":"read","path":"/grants/0/hello.txt"}""")
        assertTrue(read.contains("\"ok\":true"))
        val write = ports.file.request("""{"op":"write","path":"/grants/0/sub/out.txt","content_base64":"YWJj"}""")
        assertTrue(write.contains("\"ok\":true"))
        assertEquals("abc", File(dir, "sub/out.txt").readText())

        // Invalid save rejected before touching persisted grants.
        expectInvalid("至少需要授权一个目录") {
            e.manager.updateGrants(m, PluginGrants(fileRead = FileGrant(GrantMode.ALLOW, emptyList())))
        }
        expectInvalid("未在清单中声明网络主机") {
            e.manager.updateGrants(m, PluginGrants(network = mapOf("evil.example.test" to GrantMode.ALLOW)))
        }
        assertEquals(listOf(grantKey), e.manager.loadGrants(m).fileRead.directories)

        // Revoke-all takes effect on the very next request (grants re-read per call).
        val revoked = e.manager.revokeAllGrants(m)
        assertEquals(GrantMode.DENY, revoked.fileRead.mode)
        assertEquals(GrantMode.DENY, revoked.network["api.example.test"])
        val denied = ports.file.request("""{"op":"read","path":"/grants/0/hello.txt"}""")
        assertTrue(denied.contains("permission_denied"))
        assertEquals(GrantMode.DENY, e.manager.loadGrants(m).network["api.example.test"])
        assertTrue(e.audit.recent(30).any { it.event == "grants" })
    }

    @Test
    fun configAndSecretHostEnvelopesFlowThroughRuntime() {
        val ui = """{"placement":"tools.page","title":"Sample Tools","page":{"actions":[{"id":"run","label":"Run","method":"sample.run"}]},"config":{"properties":{"endpoint":{"type":"string","title":"Endpoint","default":"https://example.test"},"limit":{"type":"number","minimum":1,"maximum":50,"default":10},"api_key":{"type":"secret","title":"Key"}},"required":["endpoint"]}}"""
        val cli = """{"commands":[{"name":"fetch","description":"Fetch sample"},{"name":"secret_cmd","description":"Hidden","hidden":true}]}"""
        val mJson = manifestJson(ui = ui, capabilities = """["ui"]""")
        val e = env()
        val m = e.manager.installPackage(tupkg(manifest = mJson, wasm = fixture("config_only")), "sample.tupkg")

        // Config defaults + save + validation.
        val defaults = e.manager.effectiveConfig(m)
        assertEquals("https://example.test", (defaults["endpoint"] as JsonPrimitive).content)
        assertEquals(10.0, (defaults["limit"] as JsonPrimitive).content.toDouble(), 0.0)
        e.manager.saveConfig(
            m,
            mapOf("endpoint" to JsonPrimitive("https://custom.example.test"), "limit" to JsonPrimitive(5)),
        )
        // Explicit empty required string is rejected rather than persisted.
        expectInvalid("缺少必填配置项：endpoint") {
            e.manager.saveConfig(m, mapOf("endpoint" to JsonPrimitive("")))
        }
        assertEquals("https://custom.example.test", (e.manager.effectiveConfig(m)["endpoint"] as JsonPrimitive).content)
        expectInvalid("不能大于") { e.manager.saveConfig(m, mapOf("limit" to JsonPrimitive(99))) }
        expectInvalid("secret 字段不能写入配置文件") {
            e.manager.saveConfig(m, mapOf("api_key" to JsonPrimitive("x")))
        }

        // Secret: set -> key listed in config_get, plaintext never returned by config_get.
        e.manager.setSecret(m, "api_key", "synthetic-secret-token")
        assertTrue(e.manager.isSecretConfigured(m, "api_key"))
        expectInvalid("未声明 secret") { e.manager.setSecret(m, "endpoint", "x") }
        val configResp = e.manager.callPlugin(m.id, "config.get", "{}")
        assertTrue(configResp.ok)
        val cfg = Json.parseToJsonElement(configResp.dataJson!!) as JsonObject
        val cfgObj = cfg["config"] as JsonObject
        assertEquals("https://custom.example.test", (cfgObj["endpoint"] as JsonPrimitive).content)
        assertFalse(cfgObj.containsKey("api_key"))
        assertEquals("api_key", ((cfg["secret_keys"] as kotlinx.serialization.json.JsonArray)[0] as JsonPrimitive).content)
        assertFalse(configResp.dataJson!!.contains("synthetic-secret-token"))

        // secret_get through runtime returns plaintext only for declared key.
        e.manager.installPackage(
            tupkg(manifest = manifestJson(id = "sample.secret", ui = ui, capabilities = """["ui"]"""), wasm = fixture("secret_key")),
            "sample.tupkg",
        )
        val m2 = e.manager.scan().first { it.id == "sample.secret" }.manifest!!
        e.manager.setSecret(m2, "api_key", "synthetic-secret-token")
        val sec = e.manager.callPlugin("sample.secret", "secret.get", "{}")
        assertTrue("err=${sec.error} raw=${sec.dataJson}", sec.ok)
        assertEquals("synthetic-secret-token", (Json.parseToJsonElement(sec.dataJson!!) as JsonObject)["value"]!!.let { (it as JsonPrimitive).content })

        // Missing secret returns null.
        e.manager.clearSecret(m2, "api_key")
        val miss = e.manager.callPlugin("sample.secret", "secret.get", "{}")
        assertTrue(miss.ok)
        assertEquals(JsonNull, (Json.parseToJsonElement(miss.dataJson!!) as JsonObject)["value"])

        // Undeclared key is denied and audited; audit never contains secret plaintext.
        val ports = e.manager.portsFor("sample.secret", PluginInvocation("sample.secret", "m", "{}"))
        assertTrue(ports.secret.get("""{"key":"unknown"}""").contains("permission_denied"))
        assertTrue(ports.secret.get("not-json").contains("invalid_request"))
        val audit = e.audit.recent(50)
        assertTrue(audit.any { it.event == "config_get" && it.decision == "allow" })
        assertTrue(audit.any { it.event == "secret_get" && it.decision == "allow" })
        assertTrue(audit.none { (it.detail ?: "").contains("synthetic-secret-token") || it.target.contains("synthetic-secret-token") })
        val diskSecret = e.manager.vault.secretsPath("sample.secret")
        assertFalse(diskSecret.exists())
    }

    @Test
    fun unavailableSecretCipherFailsClosedThroughManager() {
        val ui = """{"placement":"sidebar","config":{"properties":{"api_key":{"type":"secret"}}}}"""
        val root = tmp.newFolder()
        val data = File(root, "data").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        val store = Store(data, cache)
        store.ensureDirs()
        val provider = MapDocumentIoProvider()
        val audit = PluginAuditLog(data)
        val good = PluginManager(store, provider, provider, AesGcmSecretCipher(ByteArray(32) { 9 }), audit = audit)
        val m = good.installPackage(
            tupkg(
                manifest = manifestJson(id = "sample.secret", ui = ui, capabilities = """["ui"]"""),
                wasm = fixture("secret_key"),
            ),
            "sample.tupkg",
        )
        good.setSecret(m, "api_key", "value")
        assertTrue(good.vault.secretsPath(m.id).isFile)

        // A manager whose keystore is unavailable must fail closed on both write and read.
        val bad = PluginManager(store, provider, provider, UnavailableSecretCipher, audit = audit)
        try {
            bad.setSecret(m, "api_key", "value2")
            fail("expected SecretCipherUnavailableException")
        } catch (ex: SecretCipherUnavailableException) {
            assertTrue(ex.message!!.contains("密钥库"))
        }
        val resp = bad.callPlugin(m.id, "secret.get", "{}")
        assertFalse(resp.ok)
        assertEquals("secret_unavailable", resp.error?.code)
        assertEquals("deny", audit.recent(1).single().decision)
        // Existing ciphertext remains untouched and never falls back to plaintext.
        assertFalse(String(Files.readAllBytes(bad.vault.secretsPath(m.id).toPath())).contains("value"))
    }

    @Test
    fun cliDeclarationsConflictVisibilityAndDebugRunner() {
        val cliA = """{"commands":[{"name":"fetch","description":"Fetch sample"},{"name":"hidden_cmd","description":"Hidden","hidden":true}]}"""
        val e = env()
        val m = e.manager.installPackage(
            tupkg(manifest = manifestJson(id = "plugin.alpha", capabilities = """["cli"]""", cli = cliA), wasm = fixture("log_config")),
            "a.tupkg",
        )
        assertEquals(listOf("fetch"), e.manager.visibleCliCommands().map { it.second.name })
        val run = e.manager.runCliCommand("FETCH", args = listOf("--query", "sample"), stdin = "in")
        assertNotNull(run.output)
        assertNull(run.error)
        assertEquals(m.id, run.pluginId)
        // log_config returns {"logged":true} which is a valid object CLI output (empty stdout, exit 0).
        assertEquals(0, run.output!!.exitCode)

        val unknown = e.manager.runCliCommand("nope")
        assertNull(unknown.output)
        assertTrue(unknown.error!!.contains("未找到插件命令"))

        // Disabled plugin command is not resolvable / denied in runner.
        e.manager.setEnabled("plugin.alpha", false)
        val disabled = e.manager.runCliCommand("fetch")
        assertTrue(disabled.error!!.contains("不可用"))
        e.manager.setEnabled("plugin.alpha", true)

        // Installing another plugin declaring the same CLI command is rejected.
        val cliB = """{"commands":[{"name":"fetch","description":"Other fetch"}]}"""
        val pkgB = tupkg(manifest = manifestJson(id = "plugin.beta", capabilities = """["cli"]""", cli = cliB), wasm = fixture("echo_abi"))
        expectInvalid("CLI 命令名冲突") { e.manager.installPackage(pkgB, "b.tupkg") }
        // Same plugin overwrite with its own commands is not a conflict.
        e.manager.installPackage(
            tupkg(manifest = manifestJson(id = "plugin.alpha", capabilities = """["cli"]""", cli = cliA, version = "1.1.0"), wasm = fixture("log_config")),
            "a.tupkg",
            overwrite = true,
        )
        // Hidden command can still be invoked by exact name through the debug runner and is never listed.
        assertFalse(e.manager.visibleCliCommands().any { it.second.name == "hidden_cmd" })
        val hiddenRun = e.manager.runCliCommand("hidden_cmd")
        assertNull(hiddenRun.error)
        assertTrue(e.audit.recent(30).any { it.event == "cli" })
    }

    @Test
    fun cliRunnerReturnsPluginErrorEnvelopeAsReadableFailure() {
        val cli = """{"commands":[{"name":"fail","description":"Fails"}]}"""
        val e = env()
        e.manager.installPackage(
            tupkg(manifest = manifestJson(id = "plugin.fail", capabilities = """["cli"]""", cli = cli), wasm = fixture("error_envelope")),
            "fail.tupkg",
        )
        val result = e.manager.runCliCommand("fail")
        assertNull(result.output)
        assertNotNull(result.response)
        assertFalse(result.response!!.ok)
        assertTrue(result.error!!.contains("sample_error"))
        // Invalid args are rejected before invocation.
        val tooMany = e.manager.runCliCommand("fail", args = List(65) { "x" })
        assertTrue(tooMany.error!!.contains("参数过多"))
    }

    @Test
    fun cliAskPermissionStaysNonInteractive() {
        val cli = """{"commands":[{"name":"fetch","description":"Fetch"}]}"""
        val e = env()
        // host_echo requests example.invalid (not declared -> host_not_allowed); declare it to test ask offline.
        e.manager.installPackage(
            tupkg(
                manifest = manifestJson(id = "plugin.net", hosts = """["example.invalid"]""", capabilities = """["cli"]""", cli = cli),
                wasm = fixture("host_echo"),
            ),
            "net.tupkg",
        )
        val m = e.manager.scan().first { it.id == "plugin.net" }.manifest!!
        e.manager.updateGrants(m, PluginGrants(network = mapOf("example.invalid" to GrantMode.ASK)))
        val run = e.manager.runCliCommand("fetch")
        assertNull(run.output)
        assertTrue(run.error!!.contains("请在“设置 → 插件管理”中授权"))
        assertTrue(e.audit.recent(10).any { it.event == "http" && it.detail == "permission_required" })
    }

    @Test
    fun cliRunnerForcesNonInteractiveEvenWhenForegroundPrompterIsAvailable() {
        val cli = """{"commands":[{"name":"fetch","description":"Fetch"}]}"""
        var confirmCalls = 0
        val prompter = object : PermissionPrompter {
            override fun isAvailable(): Boolean = true
            override fun confirm(request: PermissionRequest): Boolean {
                confirmCalls++
                return true
            }
        }
        val e = env(prompter = prompter)
        e.manager.installPackage(
            tupkg(
                manifest = manifestJson(id = "plugin.net", hosts = """["example.invalid"]""", capabilities = """["cli"]""", cli = cli),
                wasm = fixture("host_echo"),
            ),
            "net.tupkg",
        )
        val m = e.manager.scan().first { it.id == "plugin.net" }.manifest!!
        e.manager.updateGrants(m, PluginGrants(network = mapOf("example.invalid" to GrantMode.ASK)))
        val run = e.manager.runCliCommand("fetch")
        assertNull(run.output)
        assertTrue(run.response?.error?.code == "permission_required")
        assertEquals(0, confirmCalls)
        // Interactive calls still reach the foreground prompter (the offline
        // network result itself is irrelevant here).
        runCatching { e.manager.callPlugin(m.id, "search", "{}", interactive = true) }
        assertEquals(1, confirmCalls)
    }

    @Test
    fun configTooLargeReturnsErrorEnvelopeAndAudit() {
        val big = "x".repeat(5000)
        val ui = """{"placement":"sidebar","config":{"properties":{"a":{"type":"string","default":"$big"},"b":{"type":"string","default":"$big"},"c":{"type":"string","default":"$big"},"d":{"type":"string","default":"$big"}}}}"""
        val e = env()
        val m = e.manager.installPackage(
            tupkg(
                manifest = manifestJson(id = "sample.cfg", ui = ui, capabilities = """["ui"]"""),
                wasm = fixture("config_only"),
            ),
            "cfg.tupkg",
        )
        val ports = e.manager.portsFor(m.id, PluginInvocation(m.id, "m", "{}"))
        val envelope = ports.config.get()
        assertTrue(envelope, envelope.contains("config_too_large"))
        assertFalse(envelope.contains(big))
        val audit = e.audit.recent(10)
        assertTrue(
            "audit=$audit",
            audit.any { it.event == "config_get" && it.decision == "deny" && it.detail == "config_too_large" },
        )
    }

    @Test
    fun scanCachesValidatedEntriesAndInvalidatesOnDirectoryChange() {
        val e = env()
        e.manager.installPackage(tupkg(), "sample.tupkg")
        assertEquals("1.0.0", e.manager.scan().single().version)
        // Repeated scans reuse the cached validated entry.
        assertEquals("1.0.0", e.manager.scan().single().version)

        val dir = File(e.store.dataDir, "plugins/sample.plugin")
        val manifestFile = File(dir, "plugin.json")
        manifestFile.writeText(manifestJson(version = "2.0.0"))
        manifestFile.setLastModified(manifestFile.lastModified() + 2_000)
        assertEquals("2.0.0", e.manager.scan().single().version)

        val wasmFile = File(dir, "plugin.wasm")
        wasmFile.writeText("not-a-wasm")
        wasmFile.setLastModified(wasmFile.lastModified() + 2_000)
        val broken = e.manager.scan().single()
        assertFalse(broken.valid)
        assertTrue(broken.invalidReason!!.contains("WASM"))
    }

    @Test
    fun overwriteInstallFailureRestoresOldPluginAndDoesNotDeleteBackup() {
        val e = env()
        e.manager.installPackage(tupkg(manifest = manifestJson(version = "1.0.0")), "sample.tupkg")
        val pluginsDir = File(e.store.dataDir, "plugins")
        // Force the grant write to fail after the new directory has been placed.
        val grantsPath = e.store.pluginGrantsPath("sample.plugin")
        // Make the grants directory read-only so store.savePluginGrants fails after
        // the new plugin directory has been placed. Existing grants stay intact.
        val grantsDir = grantsPath.parentFile
        val grantsBefore = grantsPath.readText()
        assertTrue(grantsDir.setWritable(false, false))
        try {
            val v2 = tupkg(manifest = manifestJson(version = "2.0.0"), wasm = fixture("config_only"))
            try {
                e.manager.installPackage(v2, "sample.tupkg", overwrite = true)
                fail("expected install failure")
            } catch (_: CoreError) {
            }
            val restored = e.manager.scan().single()
            assertTrue(restored.valid)
            assertEquals("1.0.0", restored.version)
            assertEquals("1.0.0", e.manager.scan().first { it.id == "sample.plugin" }.version)
            val leftovers = pluginsDir.listFiles()?.filter {
                it.name.startsWith(".backup-") || it.name.startsWith(".staging-")
            } ?: emptyList()
            assertTrue("leftovers=$leftovers", leftovers.isEmpty())
            // No install audit entry was written for the failed overwrite.
            assertFalse(e.audit.recent(20).any { it.event == "install" && it.detail?.contains("2.0.0") == true })
            // Old grants were never replaced.
            assertEquals(grantsBefore, grantsPath.readText())
        } finally {
            grantsDir.setWritable(true, false)
        }

        // After the failure cause is removed, the overwrite succeeds and cleans up backup/staging.
        e.manager.installPackage(
            tupkg(manifest = manifestJson(version = "2.0.0"), wasm = fixture("config_only")),
            "sample.tupkg",
            overwrite = true,
        )
        assertEquals("2.0.0", e.manager.scan().single().version)
        val leftovers = pluginsDir.listFiles()?.filter {
            it.name.startsWith(".backup-") || it.name.startsWith(".staging-")
        } ?: emptyList()
        assertTrue("leftovers=$leftovers", leftovers.isEmpty())
    }

    @Test
    fun syntheticConfigOnlyAndSecretKeyFixturesWork() {
        val e = env()
        val ui = """{"placement":"sidebar","config":{"properties":{"api_key":{"type":"secret"}}}}"""
        val cfg = e.manager.installPackage(
            tupkg(manifest = manifestJson(id = "sample.cfg", ui = ui, capabilities = """["ui"]"""), wasm = fixture("config_only")),
            "cfg.tupkg",
        )
        val resp = e.manager.callPlugin(cfg.id, "m", "{}")
        assertTrue(resp.ok)
        assertTrue(resp.dataJson!!.contains("secret_keys"))
        val secManifest = parsePluginManifest(manifestJson(id = "sample.sec", ui = ui, capabilities = """["ui"]"""))
        e.manager.installPackage(
            tupkg(manifest = manifestJson(id = "sample.sec", ui = ui, capabilities = """["ui"]"""), wasm = fixture("secret_key")),
            "sec.tupkg",
        )
        e.manager.setSecret(secManifest, "api_key", "abc")
        val sec = e.manager.callPlugin("sample.sec", "m", "{}")
        assertTrue("err=${sec.error} raw=${sec.dataJson}", sec.ok)
        assertTrue(sec.dataJson!!.contains("abc"))
    }
}
