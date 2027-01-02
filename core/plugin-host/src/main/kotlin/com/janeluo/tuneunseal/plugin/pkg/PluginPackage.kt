package com.janeluo.tuneunseal.plugin.pkg

import com.janeluo.tuneunseal.model.CAPABILITY_CLI
import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.PLUGIN_HOST_APP_VERSION
import com.janeluo.tuneunseal.model.PluginManifest
import com.janeluo.tuneunseal.model.isPlainFilename
import com.janeluo.tuneunseal.model.parsePluginManifest
import com.janeluo.tuneunseal.plugin.runtime.ChicoryPluginRuntime
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.zip.ZipInputStream

/** Package limits (desktop v0.6.1 `plugins/package.rs` parity). */
object PluginPackageLimits {
    const val PACKAGE_EXTENSION = "tupkg"
    const val MANIFEST_FILE = "plugin.json"
    const val MAX_PACKAGE_FILES = 64
    const val MAX_PACKAGE_BYTES: Long = 64L * 1024L * 1024L
    const val MAX_FILE_BYTES: Long = 64L * 1024L * 1024L
    const val MAX_TOTAL_BYTES: Long = 64L * 1024L * 1024L
    const val MAX_MANIFEST_BYTES: Long = 512L * 1024L
    val ALLOWED_OPTIONAL_FILES = listOf("icon.png", "README.md", "LICENSE")
}

data class ParsedPackage(
    val manifest: PluginManifest,
    val files: Map<String, ByteArray>,
)

private fun invalid(message: String): Nothing = throw CoreError.InvalidInput(message)

/** Validate the `.tupkg` extension (case-insensitive). */
fun requireTupkgExtension(fileName: String) {
    if (!fileName.lowercase(Locale.ROOT).endsWith(".${PluginPackageLimits.PACKAGE_EXTENSION}")) {
        invalid("插件包扩展名必须为 .${PluginPackageLimits.PACKAGE_EXTENSION}")
    }
}

/** Validate WASM bytes: `\0asm` magic + Chicory parse/validation. */
fun validateWasmBytes(bytes: ByteArray) {
    if (bytes.size < 8 || bytes[0] != 0x00.toByte() || bytes[1] != 0x61.toByte() ||
        bytes[2] != 0x73.toByte() || bytes[3] != 0x6d.toByte()
    ) {
        invalid("入口文件不是有效的 WASM 模块（缺少 \\0asm 魔数）")
    }
    try {
        ChicoryPluginRuntime(bytes)
    } catch (e: Exception) {
        invalid("入口文件不是有效的 WASM 模块：${e.message ?: e.javaClass.simpleName}")
    }
}

/**
 * Parse and fully validate a `.tupkg` archive without extracting it.
 * Returns the normalized manifest and the file bytes that installation writes.
 */
fun inspectTupkg(
    bytes: ByteArray,
    currentAppVersion: String = PLUGIN_HOST_APP_VERSION,
    cliConflicts: (PluginManifest) -> String? = { null },
): ParsedPackage {
    if (bytes.size.toLong() > PluginPackageLimits.MAX_PACKAGE_BYTES) {
        invalid("插件包文件过大（上限 ${PluginPackageLimits.MAX_PACKAGE_BYTES / (1024 * 1024)} MB）")
    }
    if (bytes.size < 4 || bytes[0] != 'P'.code.toByte() || bytes[1] != 'K'.code.toByte()) {
        invalid("插件包不是有效的 ZIP 容器（文件头不是 PK）")
    }
    val files = LinkedHashMap<String, ByteArray>()
    var manifestBytes: ByteArray? = null
    var totalUncompressed = 0L
    var entryCount = 0
    try {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                entryCount++
                if (entryCount > PluginPackageLimits.MAX_PACKAGE_FILES) {
                    invalid("插件包文件数量过多（上限 ${PluginPackageLimits.MAX_PACKAGE_FILES} 个）")
                }
                if (name.isEmpty() || name.endsWith("/") || entry.isDirectory) {
                    invalid("插件包不允许包含目录条目：$name")
                }
                validateEntryName(name)
                if (files.containsKey(name.lowercase(Locale.ROOT))) {
                    invalid("插件包包含重复条目：$name")
                }
                val maxForEntry = if (name == PluginPackageLimits.MANIFEST_FILE) {
                    PluginPackageLimits.MAX_MANIFEST_BYTES.toInt()
                } else {
                    PluginPackageLimits.MAX_FILE_BYTES.toInt()
                }
                val data = readEntryLimited(zip, name, maxForEntry)
                totalUncompressed += data.size
                if (totalUncompressed > PluginPackageLimits.MAX_TOTAL_BYTES) {
                    invalid("插件包解压后总大小超过上限（${PluginPackageLimits.MAX_TOTAL_BYTES / (1024 * 1024)} MB）")
                }
                if (name == PluginPackageLimits.MANIFEST_FILE) {
                    manifestBytes = data
                }
                files[name] = data
            }
        }
    } catch (e: CoreError) {
        throw e
    } catch (e: Exception) {
        invalid("插件包不是有效的 ZIP 文件：${e.message ?: e.javaClass.simpleName}")
    }
    if (entryCount == 0) invalid("插件包为空")
    val manifestRaw = manifestBytes ?: invalid("插件包缺少根目录的 plugin.json")
    val manifestText = try {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        decoder.decode(java.nio.ByteBuffer.wrap(manifestRaw)).toString()
    } catch (_: Exception) {
        invalid("plugin.json 不是有效的 UTF-8 文本")
    }
    val manifest = parsePluginManifest(manifestText, currentAppVersion)
    cliConflicts(manifest)?.let { invalid(it) }

    if (!files.containsKey(manifest.entry)) invalid("插件包缺少入口文件：${manifest.entry}")
    val allowed = HashSet<String>()
    allowed.add(PluginPackageLimits.MANIFEST_FILE)
    allowed.add(manifest.entry)
    allowed.addAll(PluginPackageLimits.ALLOWED_OPTIONAL_FILES)
    manifest.icon?.let { allowed.add(it) }
    for (name in files.keys) {
        if (!allowed.contains(name)) {
            invalid("插件包包含不允许的根目录文件：$name（仅允许 plugin.json、${manifest.entry}、icon.png、README.md、LICENSE）")
        }
    }
    manifest.icon?.let { icon ->
        if (!files.containsKey(icon)) invalid("插件清单声明了 icon $icon，但插件包中不存在该文件")
    }
    validateWasmBytes(files.getValue(manifest.entry))
    return ParsedPackage(manifest, files)
}

/** Validate one archive entry name: plain root-level filename only (no separators/traversal). */
fun validateEntryName(name: String) {
    if (name.isEmpty() || name.contains('\\') || name.contains(':') || name.startsWith("/") ||
        name.contains('/') || name == "." || name == ".." || name.contains("..") ||
        name.any { it.isISOControl() } || !isPlainFilename(name)
    ) {
        invalid("插件包条目名称无效（只允许根目录文件）：$name")
    }
}

private fun readEntryLimited(zip: ZipInputStream, name: String, maxBytes: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
        val read = zip.read(buf)
        if (read < 0) break
        total += read
        if (total > maxBytes.toLong()) {
            if (name == PluginPackageLimits.MANIFEST_FILE) {
                invalid("插件清单 plugin.json 过大（上限 ${PluginPackageLimits.MAX_MANIFEST_BYTES / 1024} KB）")
            }
            invalid("插件包文件 $name 超过单文件大小上限（${PluginPackageLimits.MAX_FILE_BYTES / (1024 * 1024)} MB）")
        }
        out.write(buf, 0, read)
    }
    return out.toByteArray()
}
