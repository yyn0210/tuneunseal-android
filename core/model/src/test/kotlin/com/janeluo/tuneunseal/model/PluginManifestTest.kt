package com.janeluo.tuneunseal.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** PH-01/PH-02: manifest v2 parsing/validation, host patterns, semver, config schema, CLI limits. */
class PluginManifestTest {

    private fun manifest(
        id: String = "sample.plugin",
        name: String = "Sample Plugin",
        version: String = "1.0.0",
        minAppVersion: String = "0.4.0",
        capabilities: String = "[]",
        permissions: String = "{}",
        ui: String? = null,
        cli: String? = null,
        extra: String = "",
    ): String {
        val fields = ArrayList<String>()
        fields.add(""""schema":"$PLUGIN_SCHEMA"""")
        fields.add(""""id":"$id"""")
        fields.add(""""name":"$name"""")
        fields.add(""""version":"$version"""")
        fields.add(""""api_version":2""")
        fields.add(""""min_app_version":"$minAppVersion"""")
        fields.add(""""capabilities":$capabilities""")
        fields.add(""""permissions":$permissions""")
        if (ui != null) fields.add(""""ui":$ui""")
        if (cli != null) fields.add(""""cli":$cli""")
        if (extra.isNotEmpty()) fields.add(extra)
        return fields.joinToString(",", "{", "}")
    }

    private fun parseOk(json: String): PluginManifest = parsePluginManifest(json)

    private fun expectInvalid(fragment: String, block: () -> Unit) {
        try {
            block()
            fail("expected CoreError.InvalidInput containing: $fragment")
        } catch (e: CoreError.InvalidInput) {
            assertTrue("message=${e.message}", e.message!!.contains(fragment))
        }
    }

    @Test
    fun parsesFullV2ManifestAndNormalizesHosts() {
        val json = manifest(
            capabilities = """["online-search","ui","cli"]""",
            permissions = """{"network_hosts":["API.Example.TEST","*.cdn.example.test","api.example.test"],"file_read":true,"file_write":true}""",
            ui = """{"placement":"tools.page","title":"Sample Tools","page":{"actions":[{"id":"run_check","label":"Run check","method":"sample.run","confirm":"Confirm run?"}]},"config":{"title":"Settings","properties":{"endpoint":{"type":"string","title":"Endpoint","default":"https://example.test"},"limit":{"type":"number","minimum":1,"maximum":50,"default":10},"enabled":{"type":"boolean","default":true},"mode":{"type":"enum","enum":["fast","careful"],"default":"fast"},"folder":{"type":"path","path_type":"directory"},"api_key":{"type":"secret","title":"Key"}},"required":["endpoint"]}}""",
            cli = """{"commands":[{"name":"fetch","description":"Fetch sample","method":"sample.fetch","hidden":false},{"name":"internal","description":"Hidden command","hidden":true}]}""",
            extra = """"author":"Sample Author","description":"Synthetic sample","homepage":"https://example.test","license":"MIT"""",
        )
        val m = parseOk(json)
        assertEquals("sample.plugin", m.id)
        assertEquals(listOf("online-search", "ui", "cli"), m.capabilities)
        assertEquals(listOf("api.example.test", "*.cdn.example.test"), m.permissions.networkHosts)
        assertEquals(UiPlacement.TOOLS_PAGE, m.ui?.placement)
        assertEquals(1, m.ui?.page?.actions?.size)
        assertEquals("sample.run", m.ui?.page?.actions?.get(0)?.methodName)
        assertEquals(ConfigFieldKind.SECRET, m.ui?.config?.properties?.get("api_key")?.kind)
        assertEquals(listOf("api_key"), m.ui?.config?.secretKeys)
        assertEquals("sample.fetch", m.cli?.commands?.get(0)?.methodName)
        assertTrue(m.cli?.commands?.get(1)?.hidden ?: false)
    }

    @Test
    fun rejectsWrongSchemaAndApiVersion() {
        expectInvalid("schema") { manifest().replace(PLUGIN_SCHEMA, "tuneunseal.plugin.v1").let(::parseOk) }
        expectInvalid("api_version") { manifest().replace("\"api_version\":2", "\"api_version\":1").let(::parseOk) }
        expectInvalid("api_version") { manifest().replace("\"api_version\":2", "\"api_version\":\"2\"").let(::parseOk) }
    }

    @Test
    fun rejectsInvalidPluginIds() {
        for (bad in listOf("a", "Upper.case", ".dot", "has space", "bad..id", "x".repeat(41), "-lead")) {
            expectInvalid("插件 ID 无效") { parseOk(manifest(id = bad)) }
        }
        for (good in listOf("ab", "0a", "sample.plugin-2_x", "a".repeat(40))) {
            assertEquals(good, parseOk(manifest(id = good)).id)
        }
    }

    @Test
    fun rejectsInvalidNameVersionAndCompatibility() {
        expectInvalid("插件名称不能为空") { parseOk(manifest(name = "  ")) }
        expectInvalid("插件名称过长") { parseOk(manifest(name = "n".repeat(101))) }
        expectInvalid("插件版本号无效") { parseOk(manifest(version = "1.0")) }
        expectInvalid("min_app_version") { parseOk(manifest(minAppVersion = "abc")) }
        expectInvalid("应用版本至少") { parseOk(manifest(minAppVersion = "9.0.0")) }
        expectInvalid("min_app_version 无效") { parseOk(manifest(minAppVersion = "")) }
    }

    @Test
    fun rejectsBadHomepageAndIcon() {
        expectInvalid("homepage") { parseOk(manifest(extra = """"homepage":"ftp://example.test"""")) }
        expectInvalid("icon") { parseOk(manifest(extra = """"icon":"../icon.png"""")) }
        expectInvalid("icon") { parseOk(manifest(extra = """"icon":"a/b.png"""")) }
        assertEquals("icon.png", parseOk(manifest(extra = """"icon":"icon.png"""")).icon)
    }

    @Test
    fun enforcesCapabilityUiAndCliConsistency() {
        expectInvalid("不支持的插件能力") { parseOk(manifest(capabilities = """["unknown"]""")) }
        expectInvalid("ui 区块") { parseOk(manifest(capabilities = """["ui"]""")) }
        expectInvalid("ui 区块") { parseOk(manifest(capabilities = "[]", ui = """{"placement":"sidebar"}""")) }
        expectInvalid("cli 区块") { parseOk(manifest(capabilities = """["cli"]""")) }
        expectInvalid("cli 区块") { parseOk(manifest(capabilities = "[]", cli = """{"commands":[{"name":"fetch","description":"x"}]}""")) }
        expectInvalid("placement") { parseOk(manifest(capabilities = """["ui"]""", ui = """{"placement":"hacked"}""")) }
    }

    @Test
    fun validatesHostPatternsAndWildcardNormalization() {
        val ok = parseOk(manifest(permissions = """{"network_hosts":["*.Example.test"]}"""))
        assertEquals(listOf("*.example.test"), ok.permissions.networkHosts)
        for (bad in listOf("*", "https://example.test", "api.example.test/path", "a..b.test", "-bad.test", "exa mple.test", "host:443", "*.test..")) {
            expectInvalid("network_hosts") { parseOk(manifest(permissions = """{"network_hosts":["$bad"]}""")) }
        }
        val tooMany = (0 until 65).joinToString(",", "[", "]") { "\"h$it.example.test\"" }
        expectInvalid("network_hosts 过多") { parseOk(manifest(permissions = """{"network_hosts":$tooMany}""")) }
    }

    @Test
    fun validatesUiPageActions() {
        fun uiWithActions(json: String) = manifest(capabilities = """["ui"]""", ui = """{"placement":"sidebar","page":{"actions":$json}}""")
        expectInvalid("actions 过多") {
            parseOk(uiWithActions((0 until 17).joinToString(",", "[", "]") { """{"id":"act_$it","label":"Run"}""" }))
        }
        expectInvalid("重复的 id") {
            parseOk(uiWithActions("""[{"id":"act_one","label":"A"},{"id":"act_one","label":"B"}]"""))
        }
        expectInvalid("label 无效") { parseOk(uiWithActions("""[{"id":"act_one","label":""}]""")) }
        expectInvalid("id 无效") { parseOk(uiWithActions("""[{"id":"X","label":"A"}]""")) }
        expectInvalid("method 无效") { parseOk(uiWithActions("""[{"id":"act_one","label":"A","method":"bad method"}]""")) }
        expectInvalid("confirm 过长") {
            parseOk(uiWithActions("""[{"id":"act_one","label":"A","confirm":"${"c".repeat(201)}"}]"""))
        }
    }

    @Test
    fun validatesConfigSchemaSubset() {
        fun uiWithConfig(config: String) = manifest(capabilities = """["ui"]""", ui = """{"placement":"tools.page","config":$config}""")
        expectInvalid("enum 类型") { parseOk(uiWithConfig("""{"properties":{"mode":{"type":"enum"}}}""")) }
        expectInvalid("重复选项") { parseOk(uiWithConfig("""{"properties":{"mode":{"type":"enum","enum":["a","a"]}}}""")) }
        expectInvalid("不在 enum 选项内") { parseOk(uiWithConfig("""{"properties":{"mode":{"type":"enum","enum":["a"],"default":"b"}}}""")) }
        expectInvalid("不允许在清单中提供默认值") { parseOk(uiWithConfig("""{"properties":{"key":{"type":"secret","default":"x"}}}""")) }
        expectInvalid("minimum 不能大于 maximum") { parseOk(uiWithConfig("""{"properties":{"n":{"type":"number","minimum":5,"maximum":1}}}""")) }
        expectInvalid("引用了不存在的属性") { parseOk(uiWithConfig("""{"properties":{"a":{"type":"string"}},"required":["b"]}""")) }
        expectInvalid("属性名无效") { parseOk(uiWithConfig("""{"properties":{"1bad":{"type":"string"}}}""")) }
        expectInvalid("title 过长") { parseOk(uiWithConfig("""{"properties":{"a":{"type":"string","title":"${"t".repeat(61)}"}}}""")) }
        val ok = parseOk(uiWithConfig("""{"properties":{"a":{"type":"string","default":"x"},"n":{"type":"number","default":3},"flag":{"type":"boolean","default":false},"mode":{"type":"enum","enum":["a","b"],"default":"a"}}}"""))
        assertEquals("a", ok.ui?.config?.properties?.get("a")?.title)
    }

    @Test
    fun validatesCliDeclarations() {
        fun cliWith(commands: String) = manifest(capabilities = """["cli"]""", cli = """{"commands":$commands}""")
        expectInvalid("1-16") { parseOk(cliWith("[]")) }
        for (reserved in listOf("help", "version", "plugin", "install", "uninstall", "status")) {
            expectInvalid("保留名") { parseOk(cliWith("""[{"name":"$reserved","description":"x"}]""")) }
        }
        expectInvalid("name 无效") { parseOk(cliWith("""[{"name":"Bad Name","description":"x"}]""")) }
        expectInvalid("重复的命令名") {
            parseOk(cliWith("""[{"name":"fetch","description":"a"},{"name":"fetch","description":"b"}]"""))
        }
        expectInvalid("description 无效") { parseOk(cliWith("""[{"name":"fetch","description":""}]""")) }
        expectInvalid("method 无效") { parseOk(cliWith("""[{"name":"fetch","description":"a","method":"bad method"}]""")) }
    }

    @Test
    fun semverParsingAndComparison() {
        assertNotNull(parseSemVer("1.2.3"))
        assertNotNull(parseSemVer("0.4.0-alpha.1"))
        assertNotNull(parseSemVer("1.0.0+build.5"))
        assertNull(parseSemVer("1.0"))
        assertNull(parseSemVer("01.0.0"))
        assertNull(parseSemVer("v1.0.0"))
        assertTrue(compareSemVer(parseSemVer("1.0.0")!!, parseSemVer("1.0.1")!!) < 0)
        assertTrue(compareSemVer(parseSemVer("1.0.0-alpha")!!, parseSemVer("1.0.0")!!) < 0)
        assertTrue(compareSemVer(parseSemVer("2.0.0")!!, parseSemVer("1.9.9")!!) > 0)
        assertEquals(0, compareSemVer(parseSemVer("1.2.3")!!, parseSemVer("1.2.3")!!))
    }

    @Test
    fun hostMatchingAndMostStrictGrant() {
        assertTrue(hostMatches("API.example.test", "api.example.test"))
        assertTrue(hostMatches("a.b.example.test", "*.example.test"))
        assertFalse(hostMatches("example.test", "*.example.test"))
        assertFalse(hostMatches("badexample.test", "*.example.test"))
        val manifest = parseOk(
            manifest(
                permissions = """{"network_hosts":["*.example.test","api.example.test"]}""",
            ),
        )
        val grants = PluginGrants(
            network = mapOf("*.example.test" to GrantMode.ALLOW, "api.example.test" to GrantMode.DENY),
        )
        assertEquals(GrantMode.DENY, effectiveNetworkGrant(manifest.permissions.networkHosts, grants, "api.example.test"))
        val askGrants = PluginGrants(
            network = mapOf("*.example.test" to GrantMode.ALLOW, "api.example.test" to GrantMode.ASK),
        )
        assertEquals(GrantMode.ASK, effectiveNetworkGrant(manifest.permissions.networkHosts, askGrants, "api.example.test"))
        assertEquals(GrantMode.ALLOW, effectiveNetworkGrant(manifest.permissions.networkHosts, askGrants, "cdn.example.test"))
        assertNull(effectiveNetworkGrant(manifest.permissions.networkHosts, askGrants, "other.test"))
    }

    @Test
    fun grantsDefaultsNormalizationAndRevocation() {
        val manifest = parseOk(
            manifest(
                permissions = """{"network_hosts":["api.example.test"],"file_read":true,"file_write":false}""",
            ),
        )
        val defaults = defaultGrants(manifest)
        assertEquals(GrantMode.ALLOW, defaults.network["api.example.test"])
        assertEquals(GrantMode.ASK, defaults.fileRead.mode)
        assertTrue(defaults.fileRead.directories.isEmpty())
        assertEquals(GrantMode.DENY, defaults.fileWrite.mode)
        val merged = normalizePluginGrants(
            manifest,
            PluginGrants(
                network = mapOf("api.example.test" to GrantMode.ASK, "unknown.test" to GrantMode.ALLOW),
                fileRead = FileGrant(GrantMode.ALLOW, listOf("/grant/read")),
                fileWrite = FileGrant(GrantMode.ALLOW, listOf("/grant/write")),
            ),
        )
        assertEquals(setOf("api.example.test"), merged.network.keys)
        assertEquals(GrantMode.ASK, merged.network["api.example.test"])
        assertEquals(listOf("/grant/read"), merged.fileRead.directories)
        assertEquals(GrantMode.DENY, merged.fileWrite.mode)
        assertTrue(merged.fileWrite.directories.isEmpty())
    }

    @Test
    fun configValueValidationAndEffectiveFallback() {
        val schema = validateConfigSchema(
            UiConfigSchema(
                properties = mapOf(
                    "endpoint" to UiConfigField(ConfigFieldKind.STRING, defaultValue = JsonPrimitive("https://example.test")),
                    "limit" to UiConfigField(ConfigFieldKind.NUMBER, minimum = 1.0, maximum = 50.0, defaultValue = JsonPrimitive(10)),
                    "enabled" to UiConfigField(ConfigFieldKind.BOOLEAN, defaultValue = JsonPrimitive(true)),
                    "mode" to UiConfigField(ConfigFieldKind.ENUM, enumValues = listOf(JsonPrimitive("fast"), JsonPrimitive("careful"))),
                    "folder" to UiConfigField(ConfigFieldKind.PATH),
                    "api_key" to UiConfigField(ConfigFieldKind.SECRET),
                ),
                required = listOf("endpoint"),
            ),
        )
        val saved = validateConfigValues(
            schema,
            mapOf(
                "endpoint" to JsonPrimitive("https://custom.example.test"),
                "limit" to JsonPrimitive(20),
                "enabled" to JsonPrimitive(false),
                "mode" to JsonPrimitive("careful"),
                "folder" to JsonPrimitive("/storage/demo"),
            ),
        )
        expectInvalid("未知的配置项") { validateConfigValues(schema, mapOf("other" to JsonPrimitive("x"))) }
        expectInvalid("secret 字段不能写入配置文件") { validateConfigValues(schema, mapOf("api_key" to JsonPrimitive("secret"))) }
        expectInvalid("不能大于") { validateConfigValues(schema, mapOf("limit" to JsonPrimitive(99))) }
        expectInvalid("不能小于") { validateConfigValues(schema, mapOf("limit" to JsonPrimitive(0))) }
        expectInvalid("必须是允许的选项之一") { validateConfigValues(schema, mapOf("mode" to JsonPrimitive("turbo"))) }
        expectInvalid("必须是布尔值") { validateConfigValues(schema, mapOf("enabled" to JsonPrimitive("yes"))) }
        expectInvalid("路径必须是绝对路径") { validateConfigValues(schema, mapOf("folder" to JsonPrimitive("relative/path"))) }
        expectInvalid("路径不能包含 ..") { validateConfigValues(schema, mapOf("folder" to JsonPrimitive("/a/../b"))) }
        expectInvalid("长度超过") { validateConfigValues(schema, mapOf("endpoint" to JsonPrimitive("x".repeat(9000)))) }

        val effective = effectiveConfigValues(schema, saved)
        assertEquals("https://custom.example.test", effective["endpoint"]?.let { (it as JsonPrimitive).content })
        assertEquals(20.0, (effective["limit"] as JsonPrimitive).content.toDouble(), 0.0)
        assertFalse(effective.containsKey("api_key"))
        // Invalid saved values fall back to defaults / are dropped.
        val fallback = effectiveConfigValues(
            schema,
            mapOf("limit" to JsonPrimitive(999), "mode" to JsonPrimitive("bogus")),
        )
        assertEquals(10.0, (fallback["limit"] as JsonPrimitive).content.toDouble(), 0.0)
        assertFalse(fallback.containsKey("mode"))
        assertEquals("https://example.test", (fallback["endpoint"] as JsonPrimitive).content)
    }

    @Test
    fun secretValueValidation() {
        val schema = UiConfigSchema(
            properties = mapOf(
                "api_key" to UiConfigField(ConfigFieldKind.SECRET),
                "endpoint" to UiConfigField(ConfigFieldKind.STRING),
            ),
        )
        validateSecretValue(schema, "api_key", "sample-token-value")
        expectInvalid("未声明 secret") { validateSecretValue(schema, "endpoint", "x") }
        expectInvalid("未声明 secret") { validateSecretValue(schema, "unknown", "x") }
        expectInvalid("secret 值过长") { validateSecretValue(schema, "api_key", "s".repeat(MAX_SECRET_VALUE_BYTES + 1)) }
    }

    @Test
    fun pathValidationRules() {
        assertNull(validatePathValue(""))
        assertNull(validatePathValue("/storage/emulated/0/Music"))
        assertNull(validatePathValue("content://com.android.externalstorage.documents/tree/primary%3AMusic"))
        assertNull(validatePathValue("C" + ":" + "\\" + "Music"))
        assertNotNull(validatePathValue("relative"))
        assertNotNull(validatePathValue("/a/../b"))
        assertNotNull(validatePathValue("/bad\npath"))
        assertNotNull(validatePathValue("/" + "x".repeat(MAX_PATH_VALUE_CHARS)))
    }

    @Test
    fun cliHelpersBuildParseAndValidate() {
        val params = buildCliParams(listOf("--query", "sample"), stdin = "input", nonInteractive = true)
        assertEquals("--query", (params["args"] as kotlinx.serialization.json.JsonArray)[0].let { (it as JsonPrimitive).content })
        assertEquals(true, (params["non_interactive"] as JsonPrimitive).content.toBoolean())
        assertEquals("input", (params["stdin"] as JsonPrimitive).content)

        val str = parseCliOutput(JsonPrimitive("line"))
        assertEquals("line", str.stdout)
        assertEquals(0, str.exitCode)
        val obj = parseCliOutput(
            Json.parseToJsonElement("""{"stdout":"out","stderr":"err","exit_code":3}"""),
        )
        assertEquals("out", obj.stdout)
        assertEquals("err", obj.stderr)
        assertEquals(3, obj.exitCode)
        expectInvalid("exit_code") { parseCliOutput(Json.parseToJsonElement("""{"exit_code":300}""")) }
        expectInvalid("exit_code") { parseCliOutput(Json.parseToJsonElement("""{"exit_code":"1"}""")) }
        expectInvalid("必须是字符串") { parseCliOutput(Json.parseToJsonElement("""{"stdout":5}""")) }
        expectInvalid("字符串或包含") { parseCliOutput(Json.parseToJsonElement("[1]")) }
        expectInvalid("stdout 过大") { parseCliOutput(JsonPrimitive("x".repeat(PluginCliLimits.MAX_CLI_STDOUT_BYTES + 1))) }

        expectInvalid("参数过多") { validateCliArgs(List(65) { "a" }) }
        expectInvalid("单个参数过长") { validateCliArgs(listOf("a".repeat(PluginCliLimits.MAX_CLI_ARG_BYTES + 1))) }
        expectInvalid("空字符") { validateCliArgs(listOf("a\u0000b")) }
        expectInvalid("标准输入超过") { buildCliParams(emptyList(), stdin = "x".repeat(PluginCliLimits.MAX_CLI_STDIN_BYTES + 1)) }
    }

    @Test
    fun cliResolutionConflictAndVisibility() {
        val a = parseOk(
            manifest(
                id = "plugin.alpha",
                capabilities = """["cli"]""",
                cli = """{"commands":[{"name":"fetch","description":"A fetch","hidden":false},{"name":"secret_cmd","description":"Hidden","hidden":true}]}""",
            ),
        )
        val b = parseOk(
            manifest(
                id = "plugin.beta",
                capabilities = """["cli"]""",
                cli = """{"commands":[{"name":"fetch","description":"B fetch"}]}""",
            ),
        )
        val visible = visiblePluginCliCommands(listOf(a to true, b to false))
        assertEquals(listOf("fetch"), visible.map { it.second.name })
        assertEquals("plugin.alpha", visible.first().first.id)

        val resolved = resolvePluginCliCommand(listOf(a to true, b to false), "FETCH")
        assertEquals("plugin.alpha", resolved?.first?.id)

        expectInvalid("CLI 命令名冲突") { resolvePluginCliCommand(listOf(a to true, b to true), "fetch") }
        expectInvalid("CLI 命令名冲突") {
            cliCommandConflicts(
                mapOf("plugin.alpha" to listOf("fetch")),
                "plugin.beta",
                listOf("fetch"),
            ).also { if (it.isNotEmpty()) throw CoreError.InvalidInput("CLI 命令名冲突：${it.joinToString()}") }
        }
    }

    @Test
    fun configValidationRejectsExplicitEmptyRequiredText() {
        val m = parseOk(
            manifest(
                capabilities = """["ui"]""",
                ui = """{"placement":"sidebar","config":{"properties":{"endpoint":{"type":"string","title":"Endpoint","default":"https://default.test"}},"required":["endpoint"]}}""",
            ),
        )
        val schema = m.ui!!.config!!
        expectInvalid("缺少必填配置项：endpoint") {
            validateConfigValues(schema, mapOf("endpoint" to JsonPrimitive("")))
        }
        // Omitted required field with a default remains valid (the default applies).
        assertTrue(validateConfigValues(schema, emptyMap()).isEmpty())
        assertEquals(
            "https://custom.test",
            (validateConfigValues(schema, mapOf("endpoint" to JsonPrimitive("https://custom.test")))["endpoint"] as JsonPrimitive).content,
        )

        val m2 = parseOk(
            manifest(
                capabilities = """["ui"]""",
                ui = """{"placement":"sidebar","config":{"properties":{"dir":{"type":"path","path_type":"any"}},"required":["dir"]}}""",
            ),
        )
        val schema2 = m2.ui!!.config!!
        expectInvalid("缺少必填配置项：dir") {
            validateConfigValues(schema2, mapOf("dir" to JsonPrimitive("")))
        }
        expectInvalid("缺少必填配置项：dir") { validateConfigValues(schema2, emptyMap()) }
    }
}
