package com.janeluo.tuneunseal.plugin.pkg

import com.janeluo.tuneunseal.model.CAPABILITY_CLI
import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.PLUGIN_HOST_APP_VERSION
import com.janeluo.tuneunseal.model.PLUGIN_SCHEMA
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** PH-02: `.tupkg` archive validation, traversal rejection, limits and WASM validation. */
class PluginPackageTest {

    private fun fixture(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("wasm/$name.wasm")
            ?.use { it.readBytes() }
            ?: error("missing fixture wasm/$name.wasm")

    private fun manifestJson(
        id: String = "sample.plugin",
        name: String = "Sample Plugin",
        entry: String = "plugin.wasm",
        extra: String = "",
        capabilities: String = "[]",
        cli: String? = null,
    ): String = buildString {
        append("{")
        append("\"schema\":\"$PLUGIN_SCHEMA\",")
        append("\"id\":\"$id\",\"name\":\"$name\",\"version\":\"1.0.0\",")
        append("\"api_version\":2,\"min_app_version\":\"0.4.0\",")
        append("\"entry\":\"$entry\",\"capabilities\":$capabilities,")
        if (cli != null) append("\"cli\":$cli,")
        if (extra.isNotEmpty()) append(extra).append(",")
        append("\"permissions\":{}")
        append("}")
    }

    private fun zip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun pkg(
        manifest: String = manifestJson(),
        wasmName: String = "plugin.wasm",
        wasm: ByteArray = fixture("echo_abi"),
        extra: List<Pair<String, ByteArray>> = emptyList(),
    ): ByteArray = zip(listOf("plugin.json" to manifest.toByteArray()) + (wasmName to wasm) + extra)

    private fun expectInvalid(fragment: String, block: () -> Unit) {
        try {
            block()
            fail("expected CoreError.InvalidInput containing: $fragment")
        } catch (e: CoreError.InvalidInput) {
            assertTrue("message=${e.message}", e.message!!.contains(fragment))
        }
    }

    @Test
    fun acceptsValidPackageWithOptionalFiles() {
        val bytes = pkg(extra = listOf("README.md" to "synthetic".toByteArray(), "LICENSE" to "MIT".toByteArray()))
        val parsed = inspectTupkg(bytes)
        assertEquals("sample.plugin", parsed.manifest.id)
        assertEquals(setOf("plugin.json", "plugin.wasm", "README.md", "LICENSE"), parsed.files.keys)
    }

    @Test
    fun validatesExtensionAndContainer() {
        requireTupkgExtension("sample.tupkg")
        requireTupkgExtension("sample.TUPKG")
        expectInvalid(".tupkg") { requireTupkgExtension("sample.zip") }
        expectInvalid(".tupkg") { requireTupkgExtension("tupkg") }
        expectInvalid("PK") { inspectTupkg("not a zip".toByteArray()) }
        expectInvalid("空") { inspectTupkg(zip(emptyList())) }
    }

    @Test
    fun rejectsTraversalAndNestedEntries() {
        for (bad in listOf("../evil.txt", "dir/file.txt", "/abs.txt", "a\\b.txt", "a..b"/* allowed plain? see below */)) {
            if (bad == "a..b") continue
            val bytes = pkg(extra = listOf(bad to "x".toByteArray()))
            expectInvalid("条目名称无效") { inspectTupkg(bytes) }
        }
        // `..` inside a plain root filename is rejected conservatively by validateEntryName.
        expectInvalid("条目名称无效") { validateEntryName("a..b") }
        validateEntryName("icon.png")
    }

    @Test
    fun rejectsMissingManifestEntryAndIllegalFiles() {
        expectInvalid("缺少根目录的 plugin.json") { inspectTupkg(zip(listOf("plugin.wasm" to fixture("echo_abi")))) }
        expectInvalid("缺少入口文件") { inspectTupkg(zip(listOf("plugin.json" to manifestJson().toByteArray()))) }
        expectInvalid("不允许的根目录文件") {
            inspectTupkg(pkg(extra = listOf("scripts.js" to "alert(1)".toByteArray())))
        }
        expectInvalid("不允许的根目录文件") {
            inspectTupkg(pkg(extra = listOf("plugin.wasm.bak" to fixture("echo_abi"))))
        }
    }

    @Test
    fun rejectsDuplicateEntriesAndTooManyFiles() {
        // Duplicate names are checked case-insensitively.
        expectInvalid("重复条目") {
            inspectTupkg(
                zip(
                    listOf(
                        "plugin.json" to manifestJson().toByteArray(),
                        "plugin.wasm" to fixture("echo_abi"),
                        "Plugin.json" to manifestJson().toByteArray(),
                    ),
                ),
            )
        }
        val many = (0 until 65).map { "extra$it.bin" to ByteArray(1) }
        expectInvalid("文件数量过多") { inspectTupkg(pkg(extra = many)) }
    }

    @Test
    fun rejectsInvalidManifestAndWasm() {
        expectInvalid("schema") { inspectTupkg(pkg(manifest = manifestJson().replace(PLUGIN_SCHEMA, "v1"))) }
        expectInvalid("应用版本至少") {
            inspectTupkg(pkg(manifest = manifestJson().replace("0.4.0", "9.0.0")))
        }
        expectInvalid("UTF-8") {
            inspectTupkg(zip(listOf("plugin.json" to byteArrayOf(0xff.toByte(), 0xfe.toByte()), "plugin.wasm" to fixture("echo_abi"))))
        }
        expectInvalid("WASM") { inspectTupkg(pkg(wasm = "not-wasm".toByteArray())) }
        expectInvalid("不是有效的 WASM") { inspectTupkg(pkg(wasm = byteArrayOf(0, 0x61, 0x73, 0x6d, 1, 0, 0, 0, 99))) }
    }

    @Test
    fun rejectsOversizedManifestAndWasRequiredPresent() {
        val huge = manifestJson(extra = "\"description\":\"${"d".repeat(PluginPackageLimits.MAX_MANIFEST_BYTES.toInt())}\"")
        expectInvalid("plugin.json 过大") { inspectTupkg(pkg(manifest = huge)) }
        val iconManifest = manifestJson(extra = "\"icon\":\"icon.png\"")
        expectInvalid("icon") { inspectTupkg(pkg(manifest = iconManifest)) }
        val withIcon = inspectTupkg(pkg(manifest = iconManifest, extra = listOf("icon.png" to byteArrayOf(1, 2, 3))))
        assertEquals("icon.png", withIcon.manifest.icon)
    }

    @Test
    fun reportsCliConflictsDuringInspection() {
        val cli = """{"commands":[{"name":"fetch","description":"Fetch sample"}]}"""
        val manifest = manifestJson(capabilities = """["cli"]""", cli = cli)
        assertEquals("sample.plugin", inspectTupkg(pkg(manifest = manifest)).manifest.id)
        expectInvalid("CLI 命令名冲突") {
            inspectTupkg(pkg(manifest = manifest)) { "CLI 命令名冲突：fetch 已被其他插件声明" }
        }
    }

    @Test
    fun manifestDeclaringCapabilityMustMatchCli() {
        expectInvalid("cli 区块") {
            inspectTupkg(pkg(manifest = manifestJson(capabilities = """["${CAPABILITY_CLI}"]""")))
        }
        assertEquals(PLUGIN_HOST_APP_VERSION, "0.6.1")
    }
}
