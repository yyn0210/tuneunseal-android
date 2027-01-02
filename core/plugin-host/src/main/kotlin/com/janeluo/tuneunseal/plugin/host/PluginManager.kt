package com.janeluo.tuneunseal.plugin.host

import com.janeluo.tuneunseal.model.CAPABILITY_CLI
import com.janeluo.tuneunseal.model.CAPABILITY_UI
import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.PluginCliOutput
import com.janeluo.tuneunseal.model.PluginGrants
import com.janeluo.tuneunseal.model.PluginManifest
import com.janeluo.tuneunseal.model.UiConfigSchema
import com.janeluo.tuneunseal.model.buildCliParams
import com.janeluo.tuneunseal.model.cliCommandConflicts
import com.janeluo.tuneunseal.model.effectiveConfigValues
import com.janeluo.tuneunseal.model.normalizePluginGrants
import com.janeluo.tuneunseal.model.parseCliOutput
import com.janeluo.tuneunseal.model.parsePluginManifest
import com.janeluo.tuneunseal.model.pluginCliCommandNames
import com.janeluo.tuneunseal.model.validateConfigValues
import com.janeluo.tuneunseal.model.validateSecretValue
import com.janeluo.tuneunseal.plugin.audit.PluginAuditEntryView
import com.janeluo.tuneunseal.plugin.audit.PluginAuditLog
import com.janeluo.tuneunseal.plugin.file.PluginDocumentIoProvider
import com.janeluo.tuneunseal.plugin.file.PluginFileHostImpl
import com.janeluo.tuneunseal.plugin.net.OkHttpPluginHttpEngine
import com.janeluo.tuneunseal.plugin.net.PluginHttpHostImpl
import com.janeluo.tuneunseal.plugin.net.PluginHttpEngine
import com.janeluo.tuneunseal.plugin.pkg.ParsedPackage
import com.janeluo.tuneunseal.plugin.pkg.PluginPackageLimits
import com.janeluo.tuneunseal.plugin.pkg.inspectTupkg
import com.janeluo.tuneunseal.plugin.pkg.requireTupkgExtension
import com.janeluo.tuneunseal.plugin.secret.PluginSecretCipher
import com.janeluo.tuneunseal.plugin.secret.PluginSecretVault
import com.janeluo.tuneunseal.plugin.secret.SecretCipherUnavailableException
import com.janeluo.tuneunseal.plugin.runtime.ChicoryPluginRuntime
import com.janeluo.tuneunseal.plugin.runtime.PluginCallException
import com.janeluo.tuneunseal.plugin.runtime.PluginCallResponse
import com.janeluo.tuneunseal.plugin.runtime.PluginConfigHost
import com.janeluo.tuneunseal.plugin.runtime.PluginFileHost
import com.janeluo.tuneunseal.plugin.runtime.PluginHostPorts
import com.janeluo.tuneunseal.plugin.runtime.PluginHostResolver
import com.janeluo.tuneunseal.plugin.runtime.PluginInvocation
import com.janeluo.tuneunseal.plugin.runtime.PluginRuntimeLimits
import com.janeluo.tuneunseal.plugin.runtime.PluginSecretHost
import com.janeluo.tuneunseal.store.Store
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** One installed plugin entry as shown on the management page. */
data class InstalledPlugin(
    val directoryName: String,
    val manifest: PluginManifest?,
    val invalidReason: String?,
    val enabled: Boolean,
    val name: String,
    val id: String,
    val version: String,
) {
    val valid: Boolean get() = manifest != null && invalidReason == null
}

/** Result of running a debug-only plugin CLI command. */
data class PluginCliRunResult(
    val pluginId: String,
    val command: String,
    val method: String,
    val output: PluginCliOutput?,
    val response: PluginCallResponse?,
    val error: String?,
)

/**
 * Plugin package, grant, config, secret, audit and runtime facility (M4).
 *
 * Directory layout under `<dataDir>` (desktop parity):
 * - `plugins/<plugin_id>/` extracted packages (`plugin.json`, entry wasm, optional files)
 * - `plugin-config/<plugin_id>.json` non-secret config values
 * - `plugin-config/<plugin_id>.secrets.json` AES-256-GCM encrypted secrets
 * - `plugin-permissions/<plugin_id>.json` grants
 * - `plugin-audit.log` (+ `.1` rotated) JSON Lines audit
 */
class PluginManager(
    private val store: Store,
    private val documentIoProvider: PluginDocumentIoProvider,
    private val directoryChecker: com.janeluo.tuneunseal.plugin.file.GrantDirectoryChecker,
    cipher: PluginSecretCipher,
    private val prompter: PermissionPrompter = PermissionPrompter.NON_INTERACTIVE,
    private val httpEngine: PluginHttpEngine = OkHttpPluginHttpEngine(),
    private val limits: PluginRuntimeLimits = PluginRuntimeLimits(),
    private val httpPolicy: com.janeluo.tuneunseal.plugin.net.HttpPolicy = com.janeluo.tuneunseal.plugin.net.HttpPolicy(),
    private val currentAppVersion: String = com.janeluo.tuneunseal.model.PLUGIN_HOST_APP_VERSION,
    private val audit: PluginAuditLog = PluginAuditLog(store.dataDir),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val dnsResolver: (String) -> List<java.net.InetAddress> = { host ->
        java.net.InetAddress.getAllByName(host).toList()
    },
) {
    val vault: PluginSecretVault = PluginSecretVault(store.dataDir, cipher)
    private val pluginsDir: File = File(store.dataDir, "plugins")
    private val runtimes = ConcurrentHashMap<String, ChicoryPluginRuntime>()
    private val entryCache = ConcurrentHashMap<String, CachedEntry>()
    private val lock = Any()

    private data class CachedEntry(val fingerprint: String, val entry: InstalledPlugin)

    private fun invalidate(dirName: String) {
        entryCache.remove(dirName)
        runtimes.remove(dirName)
    }

    /**
     * Cheap stat-based fingerprint of a plugin directory's root files. Installed
     * packages only contain root-level files; any content replacement changes
     * the entry's mtime/size and invalidates the manifest/wasm cache.
     */
    private fun dirFingerprint(dir: File): String {
        val files = dir.listFiles()?.sortedBy { it.name } ?: return "missing"
        return buildString {
            append(dir.lastModified()).append('|')
            for (f in files) {
                append(f.name).append(':').append(f.isFile).append(':')
                    .append(f.length()).append(':').append(f.lastModified()).append('|')
            }
        }
    }

    fun pluginsDir(): File = pluginsDir

    /** Recomputed enable state of a plugin ID from persisted settings. */
    fun isEnabled(pluginId: String): Boolean = store.loadSettings().isPluginEnabled(pluginId)

    /** Scan installed plugin directories. Invalid entries remain listable and uninstallable. */
    fun scan(): List<InstalledPlugin> {
        pluginsDir.mkdirs()
        val settings = store.loadSettings()
        val dirs = pluginsDir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") } ?: emptyList()
        val presentNames = dirs.mapTo(HashSet()) { it.name }
        if (entryCache.keys.any { it !in presentNames }) {
            entryCache.keys.retainAll(presentNames)
            runtimes.keys.retainAll(presentNames)
        }
        val result = ArrayList<InstalledPlugin>(dirs.size)
        for (dir in dirs) {
            result.add(loadEntry(dir, settings))
        }
        return result.sortedWith(compareBy({ it.name.lowercase() }, { it.id }))
    }

    private fun loadEntry(dir: File, settings: com.janeluo.tuneunseal.model.Settings): InstalledPlugin {
        val fingerprint = dirFingerprint(dir)
        val cached = entryCache[dir.name]
        if (cached != null && cached.fingerprint == fingerprint) {
            val base = cached.entry
            return if (base.valid && base.manifest != null) {
                base.copy(enabled = settings.isPluginEnabled(base.manifest.id))
            } else {
                base
            }
        }
        val entry = loadEntryUncached(dir, settings)
        entryCache[dir.name] = CachedEntry(fingerprint, entry)
        return entry
    }

    private fun loadEntryUncached(
        dir: File,
        settings: com.janeluo.tuneunseal.model.Settings,
    ): InstalledPlugin {
        val manifestFile = File(dir, PluginPackageLimits.MANIFEST_FILE)
        if (!manifestFile.isFile) {
            runtimes.remove(dir.name)
            return InstalledPlugin(
                directoryName = dir.name,
                manifest = null,
                invalidReason = "插件目录缺少 plugin.json",
                enabled = false,
                name = dir.name,
                id = dir.name,
                version = "",
            )
        }
        val manifest = try {
            val bytes = manifestFile.readBytes()
            if (bytes.size.toLong() > PluginPackageLimits.MAX_MANIFEST_BYTES) {
                throw CoreError.InvalidInput(
                    "插件清单 plugin.json 过大（上限 ${PluginPackageLimits.MAX_MANIFEST_BYTES / 1024} KB）",
                )
            }
            val text = String(bytes, StandardCharsets.UTF_8)
            parsePluginManifest(text, currentAppVersion)
        } catch (e: Exception) {
            val reason = (e as? CoreError)?.message ?: "插件清单无效：${e.message ?: e.javaClass.simpleName}"
            runtimes.remove(dir.name)
            return InstalledPlugin(
                directoryName = dir.name,
                manifest = null,
                invalidReason = reason,
                enabled = false,
                name = dir.name,
                id = dir.name,
                version = "",
            )
        }
        val entryFile = File(dir, manifest.entry)
        if (!entryFile.isFile) {
            runtimes.remove(dir.name)
            return invalidManifestEntry(dir, manifest, "插件目录缺少入口文件：${manifest.entry}")
        }
        try {
            val bytes = entryFile.readBytes()
            if (bytes.size.toLong() > PluginPackageLimits.MAX_FILE_BYTES) {
                throw CoreError.InvalidInput("插件入口文件过大")
            }
            val okMagic = bytes.size >= 8 && bytes[0] == 0x00.toByte() && bytes[1] == 0x61.toByte() &&
                bytes[2] == 0x73.toByte() && bytes[3] == 0x6d.toByte()
            if (!okMagic) throw CoreError.InvalidInput("入口文件不是有效的 WASM 模块（缺少 \\0asm 魔数）")
            // Build the runtime once: this validates the wasm module and populates
            // the runtime cache so later scans/calls reuse the compiled module.
            try {
                runtimes[dir.name] = buildRuntime(manifest, bytes)
            } catch (e: Exception) {
                throw CoreError.InvalidInput("入口文件不是有效的 WASM 模块：${e.message ?: e.javaClass.simpleName}")
            }
        } catch (e: Exception) {
            val reason = (e as? CoreError)?.message ?: "入口文件无效：${e.message ?: e.javaClass.simpleName}"
            runtimes.remove(dir.name)
            return invalidManifestEntry(dir, manifest, reason)
        }
        return InstalledPlugin(
            directoryName = dir.name,
            manifest = manifest,
            invalidReason = null,
            enabled = settings.isPluginEnabled(manifest.id),
            name = manifest.name,
            id = manifest.id,
            version = manifest.version,
        )
    }

    private fun invalidManifestEntry(dir: File, manifest: PluginManifest, reason: String) = InstalledPlugin(
        directoryName = dir.name,
        manifest = manifest,
        invalidReason = reason,
        enabled = false,
        name = manifest.name,
        id = manifest.id,
        version = manifest.version,
    )

    /** Pre-parse and validate a `.tupkg` for the install preview (no writes). */
    fun previewPackage(bytes: ByteArray, fileName: String): ParsedPackage {
        requireTupkgExtension(fileName)
        val installed = scan().filter { it.valid }
        return inspectTupkg(bytes, currentAppVersion) { manifest ->
            if (!manifest.hasCapability(CAPABILITY_CLI)) return@inspectTupkg null
            val existing = installed
                .filter { it.id != manifest.id && it.manifest?.hasCapability(CAPABILITY_CLI) == true }
                .associate { it.id to pluginCliCommandNames(it.manifest!!) }
            val conflicts = cliCommandConflicts(existing, manifest.id, pluginCliCommandNames(manifest))
            if (conflicts.isNotEmpty()) {
                "插件 CLI 命令名冲突：${conflicts.joinToString("、")} 已被其他插件声明"
            } else null
        }
    }

    /** Whether a package with the same ID is already installed (install wizard overwrite confirm). */
    fun hasExistingPlugin(manifest: PluginManifest): Boolean =
        scan().any { it.id == manifest.id || it.directoryName == manifest.id }

    /**
     * Validate and atomically install a `.tupkg`. When a plugin with the same ID
     * exists, [overwrite] must be true; otherwise [CoreError.InvalidInput] is thrown.
     * [initialGrants] defaults to the manifest default grants.
     */
    fun installPackage(
        bytes: ByteArray,
        fileName: String,
        overwrite: Boolean = false,
        initialGrants: PluginGrants? = null,
    ): PluginManifest {
        val parsed = previewPackage(bytes, fileName)
        val manifest = parsed.manifest
        val targetDir = File(pluginsDir, manifest.id)
        synchronized(lock) {
            pluginsDir.mkdirs()
            val existing = scan().firstOrNull { it.id == manifest.id || it.directoryName == manifest.id }
            if (existing != null && !overwrite) {
                throw CoreError.InvalidInput("已安装同 ID 插件：${manifest.id}（版本 ${existing.version.ifEmpty { "未知" }}），请确认覆盖安装")
            }
            val grantsToWrite = validateGrantsForSave(
                manifest,
                initialGrants ?: com.janeluo.tuneunseal.model.defaultGrants(manifest),
            ) { dir -> directoryChecker.check(dir) }
            val staging = File(pluginsDir, ".staging-${manifest.id}-${System.nanoTime()}")
            val backup = File(pluginsDir, ".backup-${manifest.id}-${System.nanoTime()}")
            var backupDir: File? = null
            var placedNew = false
            var succeeded = false
            try {
                if (!staging.mkdirs()) throw CoreError.Io(java.io.IOException("无法创建插件暂存目录"))
                for ((name, data) in parsed.files) {
                    // inspectTupkg already ensured root-level plain filenames; re-check defensively.
                    if (name.contains('/') || name.contains('\\') || name == ".." || name == ".") {
                        throw CoreError.InvalidInput("插件包条目名称无效：$name")
                    }
                    val dest = File(staging, name)
                    if (dest.canonicalFile.parentFile != staging.canonicalFile) {
                        throw CoreError.InvalidInput("插件包条目名称无效：$name")
                    }
                    dest.writeBytes(data)
                }
                // Clear stale cache for this id before replacing directory contents.
                invalidate(manifest.id)
                if (targetDir.exists()) {
                    if (!targetDir.renameTo(backup)) {
                        throw CoreError.Io(java.io.IOException("无法替换已安装插件目录"))
                    }
                    backupDir = backup
                }
                if (!staging.renameTo(targetDir)) {
                    throw CoreError.Io(java.io.IOException("无法移动插件到安装目录"))
                }
                placedNew = true
                storeGrants(manifest, grantsToWrite)
                audit.append(manifest.id, "install", "${manifest.id}@${manifest.version}", "ok", "overwrite=$overwrite")
                succeeded = true
                return manifest
            } catch (e: Exception) {
                runCatching { staging.deleteRecursively() }
                var restoreFailure: Throwable? = null
                val b = backupDir
                if (b != null) {
                    // Overwrite: remove the new directory if it was already placed,
                    // then restore the old directory. Never delete the backup if the
                    // restore fails, so the previous plugin remains recoverable.
                    if (placedNew && targetDir.exists()) deleteTreeSafely(targetDir)
                    if (targetDir.exists()) {
                        restoreFailure = java.io.IOException("目标目录仍存在，无法恢复旧插件")
                    } else if (b.exists() && !b.renameTo(targetDir)) {
                        restoreFailure = java.io.IOException("旧插件备份保留在 ${b.name}，可手动恢复")
                    }
                } else if (placedNew) {
                    deleteTreeSafely(targetDir)
                }
                invalidate(manifest.id)
                val detail = e.message ?: e.javaClass.simpleName
                val failure = if (restoreFailure != null) {
                    CoreError.Io(java.io.IOException("$detail；恢复失败：${restoreFailure.message}", e))
                } else if (e is CoreError) {
                    e
                } else {
                    CoreError.Io(e)
                }
                throw failure
            } finally {
                // Only a successful install deletes the old directory backup.
                if (succeeded) {
                    backupDir?.let { b -> if (b.exists()) deleteTreeSafely(b) }
                }
            }
        }
    }

    /** Persist grants for an installed manifest and return the normalized value. */
    private fun storeGrants(manifest: PluginManifest, grants: PluginGrants): PluginGrants {
        val normalized = validateGrantsForSave(manifest, grants) { dir -> directoryChecker.check(dir) }
        // store.savePluginGrants applies generic schema validation; we just wrote validated data.
        store.savePluginGrants(manifest.id, normalized)
        return normalized
    }

    /**
     * Uninstall a plugin directory (valid or invalid), removing its config,
     * encrypted secrets, grants and disabled record, then audit `uninstall`.
     */
    fun uninstall(directoryName: String): Boolean = synchronized(lock) {
        val safeName = directoryName.substringAfterLast('/').substringAfterLast('\\')
        if (safeName != directoryName || safeName.isEmpty() || safeName == "." || safeName == ".." ||
            safeName.startsWith(".")
        ) {
            throw CoreError.InvalidInput("插件目录名无效：$directoryName")
        }
        val dir = File(pluginsDir, safeName)
        val canonicalBase = pluginsDir.canonicalFile
        val canonicalDir = try { dir.canonicalFile } catch (_: Exception) { return false }
        if (canonicalDir.parentFile != canonicalBase) {
            throw CoreError.InvalidInput("插件目录名无效：$directoryName")
        }
        if (!dir.exists()) return false
        // Determine plugin ID from the manifest if readable; otherwise use the directory name.
        val manifestId = runCatching {
            val f = File(dir, PluginPackageLimits.MANIFEST_FILE)
            if (f.isFile && f.length() <= PluginPackageLimits.MAX_MANIFEST_BYTES) {
                parsePluginManifest(f.readText(StandardCharsets.UTF_8), currentAppVersion).id
            } else null
        }.getOrNull() ?: safeName
        val id = if (com.janeluo.tuneunseal.model.validatePluginId(manifestId) == null) manifestId else safeName
        deleteTreeSafely(dir)
        invalidate(id)
        invalidate(safeName)
        // Remove plugin-scoped persisted files (ignore path errors when IDs are not valid).
        if (com.janeluo.tuneunseal.model.validatePluginId(id) == null) {
            runCatching { store.pluginConfigPath(id).delete() }
            runCatching { store.pluginGrantsPath(id).delete() }
            runCatching { vault.clear(id) }
            runCatching { deleteCorruptSiblings(store.pluginConfigPath(id).parentFile, "$id.json") }
            runCatching { deleteCorruptSiblings(store.pluginGrantsPath(id).parentFile, "$id.json") }
            val settings = store.loadSettings()
            if (settings.disabledPlugins.contains(id)) {
                store.saveSettings(settings.withPluginEnabled(id, true))
            }
        }
        audit.append(id, "uninstall", id, "ok", null)
        true
    }

    private fun deleteCorruptSiblings(base: File, name: String) {
        base.listFiles()?.filter { it.name.startsWith("$name.corrupt") }?.forEach { it.delete() }
    }

    private fun deleteTreeSafely(root: File) {
        try {
            if (!root.exists()) return
            Files.walk(root.toPath()).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { p ->
                    runCatching { Files.deleteIfExists(p) }
                }
            }
        } catch (_: Exception) {
            // Symlinks or partial failures: fall back to best-effort deletion.
            runCatching { root.deleteRecursively() }
        }
    }

    /** Persist the enable/disable state in `settings.json` (`disabled_plugins`). */
    fun setEnabled(pluginId: String, enabled: Boolean) {
        val settings = store.loadSettings()
        store.saveSettings(settings.withPluginEnabled(pluginId, enabled))
    }

    // -----------------------------------------------------------------------
    // Grants
    // -----------------------------------------------------------------------

    /** Load grants from disk merged with manifest defaults (called for every plugin call). */
    fun loadGrants(manifest: PluginManifest): PluginGrants =
        normalizePluginGrants(manifest, store.loadPluginGrants(manifest.id))

    /** Validate, normalize, persist and audit a grant update. */
    fun updateGrants(manifest: PluginManifest, grants: PluginGrants): PluginGrants {
        val normalized = validateGrantsForSave(manifest, grants) { dir -> directoryChecker.check(dir) }
        store.savePluginGrants(manifest.id, normalized)
        audit.append(
            manifest.id,
            "grants",
            manifest.id,
            "ok",
            "network=${normalized.network.size} read=${normalized.fileRead.mode.jsonValue}/${normalized.fileRead.directories.size} " +
                "write=${normalized.fileWrite.mode.jsonValue}/${normalized.fileWrite.directories.size}",
        )
        return normalized
    }

    /** Revoke every network host and file capability (directories cleared). */
    fun revokeAllGrants(manifest: PluginManifest): PluginGrants =
        updateGrants(manifest, revokedAllGrants(manifest))

    // -----------------------------------------------------------------------
    // Config and secrets
    // -----------------------------------------------------------------------

    /** Effective config (defaults + valid saved non-secret values) for UI display. */
    fun effectiveConfig(manifest: PluginManifest): Map<String, JsonElement> {
        val schema = manifest.ui?.config ?: return emptyMap()
        return effectiveConfigValues(schema, store.loadPluginConfig(manifest.id))
    }

    /** Save non-secret config values validated against `ui.config`. */
    fun saveConfig(manifest: PluginManifest, values: Map<String, JsonElement>): Map<String, JsonElement> {
        val schema = manifest.ui?.config ?: UiConfigSchema()
        val validated = validateConfigValues(schema, values)
        store.savePluginConfig(manifest.id, validated)
        return validated
    }

    fun isSecretConfigured(manifest: PluginManifest, key: String): Boolean = vault.isConfigured(manifest.id, key)

    /** Encrypt and store one declared secret; plaintext never touches disk outside the cipher. */
    fun setSecret(manifest: PluginManifest, key: String, value: String) {
        val schema = manifest.ui?.config ?: throw CoreError.InvalidInput("插件 ${manifest.id} 未声明配置 schema")
        validateSecretValue(schema, key, value)
        vault.put(manifest.id, key, value)
    }

    /** Remove one declared secret from the encrypted vault. */
    fun clearSecret(manifest: PluginManifest, key: String) {
        val schema = manifest.ui?.config ?: return
        if (schema.properties[key]?.kind != com.janeluo.tuneunseal.model.ConfigFieldKind.SECRET) {
            throw CoreError.InvalidInput("插件未声明 secret 配置项：$key")
        }
        vault.remove(manifest.id, key)
    }

    // -----------------------------------------------------------------------
    // Audit
    // -----------------------------------------------------------------------

    fun recentAudit(limit: Int = 100): List<PluginAuditEntryView> = audit.recent(limit)

    // -----------------------------------------------------------------------
    // Runtime invocation
    // -----------------------------------------------------------------------

    private fun buildRuntime(manifest: PluginManifest, wasmBytes: ByteArray): ChicoryPluginRuntime {
        val ports = PluginHostPorts(
            resolver = PluginHostResolver { invocation ->
                portsFor(manifest.id, invocation)
            },
        )
        return ChicoryPluginRuntime(wasmBytes, limits, ports)
    }

    private fun runtimeFor(entry: InstalledPlugin): ChicoryPluginRuntime {
        val manifest = entry.manifest ?: throw CoreError.InvalidInput(entry.invalidReason ?: "插件状态无效")
        if (entry.invalidReason != null) throw CoreError.InvalidInput(entry.invalidReason)
        runtimes[entry.directoryName]?.let { return it }
        synchronized(lock) {
            runtimes[entry.directoryName]?.let { return it }
            val dir = File(pluginsDir, entry.directoryName)
            if (!dir.isDirectory || dir.canonicalFile.parentFile != pluginsDir.canonicalFile) {
                throw CoreError.InvalidInput("插件目录无效：${entry.directoryName}")
            }
            val file = File(dir, manifest.entry)
            if (!file.isFile) throw CoreError.InvalidInput("插件入口文件缺失：${manifest.entry}")
            val bytes = file.readBytes()
            val runtime = buildRuntime(manifest, bytes)
            runtimes[entry.directoryName] = runtime
            return runtime
        }
    }

    /** Call a plugin method via `tuneunseal_call` with per-plugin host functions bound. */
    @JvmOverloads
    fun callPlugin(
        pluginId: String,
        method: String,
        paramsJson: String = "null",
        timeoutMillis: Long = limits.timeoutMillis,
        interactive: Boolean = true,
    ): PluginCallResponse {
        val entry = scan().firstOrNull { it.id == pluginId }
            ?: throw CoreError.NotFound("未安装插件：$pluginId")
        if (!entry.valid) throw CoreError.InvalidInput(entry.invalidReason ?: "插件状态无效：$pluginId")
        if (!entry.enabled) throw CoreError.InvalidInput("插件 $pluginId 已停用，请在“设置 → 插件管理”中启用后重试")
        val runtime = runtimeFor(entry)
        return runtime.call(method, paramsJson, timeoutMillis, pluginId, interactive)
    }

    /** Host ports bound to one invocation; grants/config/secrets are re-read per call. */
    internal fun portsFor(pluginId: String, invocation: PluginInvocation): PluginHostPorts {
        val entry = scan().firstOrNull { it.id == pluginId }
        val manifest = entry?.manifest
        if (entry == null || manifest == null || !entry.valid) {
            val deny = { _: String ->
                """{"ok":false,"error":{"code":"permission_denied","message":"插件未安装或状态无效"}}"""
            }
            return PluginHostPorts(
                http = com.janeluo.tuneunseal.plugin.runtime.PluginHttpHost { deny(it) },
                config = PluginConfigHost {
                    """{"ok":false,"error":{"code":"permission_denied","message":"插件未安装或状态无效"}}"""
                },
                secret = PluginSecretHost { deny(it) },
                file = PluginFileHost { deny(it) },
            )
        }
        if (!entry.enabled) {
            val disabled = """{"ok":false,"error":{"code":"permission_denied","message":"插件已停用"}}"""
            return PluginHostPorts(
                http = com.janeluo.tuneunseal.plugin.runtime.PluginHttpHost { disabled },
                config = PluginConfigHost { disabled },
                secret = PluginSecretHost { disabled },
                file = PluginFileHost { disabled },
            )
        }
        // Non-interactive callers (debug CLI) must never reach the foreground
        // prompt even when a foreground Activity is available.
        val invocationPrompter = if (invocation.interactive) prompter else PermissionPrompter.NON_INTERACTIVE
        val httpHost = PluginHttpHostImpl(
            pluginId = manifest.id,
            manifest = manifest,
            grantsLoader = {
                // Re-read from disk on every request/hop so grant edits take effect immediately.
                val current = scan().firstOrNull { it.directoryName == entry.directoryName }
                if (current == null || !current.enabled || !current.valid) {
                    PluginGrants(
                        network = manifest.permissions.networkHosts.associateWith {
                            com.janeluo.tuneunseal.model.GrantMode.DENY
                        },
                    )
                } else {
                    loadGrants(manifest)
                }
            },
            prompter = invocationPrompter,
            audit = audit,
            policy = httpPolicy,
            engine = httpEngine,
            nowMs = nowMs,
            resolver = dnsResolver,
        )
        val configHost = PluginConfigHost {
            configGetEnvelope(manifest)
        }
        val secretHost = PluginSecretHost { requestJson ->
            secretGetEnvelope(manifest, requestJson)
        }
        val fileHost = PluginFileHostImpl(
            pluginId = manifest.id,
            manifest = manifest,
            grantsLoader = {
                val current = scan().firstOrNull { it.directoryName == entry.directoryName }
                if (current == null || !current.enabled || !current.valid) {
                    PluginGrants(
                        fileRead = com.janeluo.tuneunseal.model.FileGrant(com.janeluo.tuneunseal.model.GrantMode.DENY),
                        fileWrite = com.janeluo.tuneunseal.model.FileGrant(com.janeluo.tuneunseal.model.GrantMode.DENY),
                    )
                } else {
                    loadGrants(manifest)
                }
            },
            prompter = invocationPrompter,
            audit = audit,
            ioProvider = documentIoProvider,
        )
        return PluginHostPorts(http = httpHost, config = configHost, secret = secretHost, file = fileHost)
    }

    private fun configGetEnvelope(manifest: PluginManifest): String {
        val schema = manifest.ui?.config ?: UiConfigSchema()
        val effective = effectiveConfigValues(schema, store.loadPluginConfig(manifest.id))
        val secretKeys = try {
            vault.storedKeys(manifest.id).filter { key -> schema.properties[key]?.kind == com.janeluo.tuneunseal.model.ConfigFieldKind.SECRET }.sorted()
        } catch (_: Exception) {
            emptyList()
        }
        val data = buildJsonObject {
            put("config", JsonObject(effective))
            put(
                "secret_keys",
                kotlinx.serialization.json.JsonArray(secretKeys.map { JsonPrimitive(it) }),
            )
        }
        val envelope = PluginEnvelopes.success(data)
        if (envelope.toByteArray(StandardCharsets.UTF_8).size > limits.maxConfigJsonBytes) {
            audit.append(manifest.id, "config_get", "config", "deny", "config_too_large")
            return PluginEnvelopes.error(
                "config_too_large",
                "生效配置超过大小上限（${limits.maxConfigJsonBytes / 1024} KB）",
            )
        }
        audit.append(manifest.id, "config_get", "config", "allow", "ok")
        return envelope
    }

    private fun secretGetEnvelope(manifest: PluginManifest, requestJson: String): String {
        val key = try {
            val obj = Json.parseToJsonElement(requestJson) as? JsonObject
            (obj?.get("key") as? JsonPrimitive)?.takeIf { it.isString }?.content
        } catch (_: Exception) {
            null
        }
        if (key == null || key.isEmpty()) {
            audit.append(manifest.id, "secret_get", "invalid", "deny", "invalid_request")
            return PluginEnvelopes.error("invalid_request", "secret_get 请求必须是 {\"key\": \"...\"} 对象")
        }
        val schema = manifest.ui?.config
        val field = schema?.properties?.get(key)
        if (field == null || field.kind != com.janeluo.tuneunseal.model.ConfigFieldKind.SECRET) {
            audit.append(manifest.id, "secret_get", key, "deny", "not_declared")
            return PluginEnvelopes.error("permission_denied", "插件未声明 secret 配置项：$key")
        }
        val value = try {
            vault.get(manifest.id, key)
        } catch (e: SecretCipherUnavailableException) {
            audit.append(manifest.id, "secret_get", key, "deny", "keystore_unavailable")
            return PluginEnvelopes.error("secret_unavailable", "密钥库不可用：${e.message ?: "未初始化"}")
        } catch (e: Exception) {
            audit.append(manifest.id, "secret_get", key, "deny", "read_failed")
            return PluginEnvelopes.error("secret_unavailable", "读取密钥失败")
        }
        audit.append(manifest.id, "secret_get", key, "allow", if (value != null) "hit" else "miss")
        val data = buildJsonObject {
            if (value == null) put("value", kotlinx.serialization.json.JsonNull) else put("value", value)
        }
        return PluginEnvelopes.success(data)
    }

    // -----------------------------------------------------------------------
    // CLI (validation + debug-only invocation)
    // -----------------------------------------------------------------------

    /** All visible CLI commands of enabled, valid plugins (hidden commands excluded). */
    fun visibleCliCommands(): List<Pair<PluginManifest, com.janeluo.tuneunseal.model.PluginCliCommand>> =
        com.janeluo.tuneunseal.model.visiblePluginCliCommands(
            scan().filter { it.valid }.map { it.manifest!! to it.enabled },
        )

    /**
     * Run a declared plugin CLI command (debug/ADB entry only). Validates
     * arguments/stdin, builds CLI params and parses the stdout/stderr/exit code
     * output payload. Non-interactive: `ask` grants resolve to
     * `permission_required` pointing at plugin management.
     */
    fun runCliCommand(
        commandName: String,
        args: List<String> = emptyList(),
        stdin: String = "",
    ): PluginCliRunResult {
        val installed = scan().filter { it.valid }
        val resolved = com.janeluo.tuneunseal.model.resolvePluginCliCommand(
            installed.map { it.manifest!! to it.enabled },
            commandName,
        ) ?: run {
            val target = commandName.trim().lowercase()
            val disabledOwner = installed.firstOrNull { entry ->
                !entry.enabled && entry.manifest!!.cli?.commands?.any { it.name == target } == true
            }
            if (disabledOwner != null) {
                val disabledCommand = disabledOwner.manifest!!.cli!!.commands.first { it.name == target }
                val msg = "插件命令 `$commandName`（插件 ${disabledOwner.id}）不可用：插件已停用，请在“设置 → 插件管理”中启用"
                audit.append(disabledOwner.id, "cli", commandName, "deny", "disabled")
                return PluginCliRunResult(disabledOwner.id, commandName, disabledCommand.methodName, null, null, msg)
            }
            val msg = "未找到插件命令：$commandName"
            audit.append("-", "cli", commandName, "deny", "unknown_command")
            return PluginCliRunResult("-", commandName, "", null, null, msg)
        }
        val (manifest, command) = resolved
        val entry = installed.first { it.manifest!!.id == manifest.id }
        val method = command.methodName
        if (!entry.enabled) {
            val msg = "插件命令 `$commandName`（插件 ${manifest.id}）不可用：插件已停用，请在“设置 → 插件管理”中启用"
            audit.append(manifest.id, "cli", commandName, "deny", "disabled")
            return PluginCliRunResult(manifest.id, commandName, method, null, null, msg)
        }
        val params = try {
            buildCliParams(args, stdin, nonInteractive = true)
        } catch (e: CoreError) {
            return PluginCliRunResult(manifest.id, commandName, method, null, null, e.message)
        }
        return try {
            val response = callPlugin(manifest.id, method, params.toString(), interactive = false)
            if (!response.ok) {
                val error = response.error
                val msg = if (error != null && (error.code == "permission_required" || error.code == "permission_denied")) {
                    "插件命令 `$commandName`（插件 ${manifest.id}）当前不可用：插件可能缺少权限。请在“设置 → 插件管理”中授权后重试（${error.message}）"
                } else {
                    "插件命令 `$commandName` 调用失败：${error?.code ?: "unknown"} ${error?.message ?: ""}".trim()
                }
                PluginCliRunResult(manifest.id, commandName, method, null, response, msg)
            } else {
                val dataEl = try {
                    Json.parseToJsonElement(response.dataJson ?: "null")
                } catch (e: Exception) {
                    return PluginCliRunResult(manifest.id, commandName, method, null, response, "插件 CLI 返回值不是有效 JSON")
                }
                val out = parseCliOutput(dataEl)
                PluginCliRunResult(manifest.id, commandName, method, out, response, null)
            }
        } catch (e: CoreError) {
            PluginCliRunResult(manifest.id, commandName, method, null, null, e.message)
        } catch (e: PluginCallException) {
            PluginCliRunResult(manifest.id, commandName, method, null, null, e.message)
        }
    }
}
