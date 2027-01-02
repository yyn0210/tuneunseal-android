package com.janeluo.tuneunseal.online

import com.janeluo.tuneunseal.model.CAPABILITY_ONLINE_SEARCH
import com.janeluo.tuneunseal.model.PluginManifest
import com.janeluo.tuneunseal.plugin.host.InstalledPlugin
import com.janeluo.tuneunseal.plugin.host.PluginManager
import com.janeluo.tuneunseal.plugin.runtime.PluginCallException
import com.janeluo.tuneunseal.plugin.runtime.PluginFailureKind
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// ---------------------------------------------------------------------------
// Source discovery (OS-01)
// ---------------------------------------------------------------------------

/**
 * Available online sources: valid installed plugins that are enabled and
 * declare the `online-search` capability, in deterministic order (plugin ID,
 * then display name).
 */
fun discoverOnlineSources(manager: PluginManager): List<OnlinePluginSource> {
    val sources = manager.scan()
        .filter { it.valid && it.enabled }
        .mapNotNull { it.manifest }
        .filter { it.hasCapability(CAPABILITY_ONLINE_SEARCH) }
        .map { OnlinePluginSource(id = it.id, name = it.name, version = it.version) }
    return sortOnlineSources(sources)
}

fun discoverOnlineSources(plugins: List<InstalledPlugin>): List<OnlinePluginSource> {
    val sources = plugins
        .filter { it.valid && it.enabled }
        .mapNotNull { it.manifest }
        .filter { it.hasCapability(CAPABILITY_ONLINE_SEARCH) }
        .map { OnlinePluginSource(id = it.id, name = it.name, version = it.version) }
    return sortOnlineSources(sources)
}

// ---------------------------------------------------------------------------
// Plugin availability classification (desktop `online_plugin_availability`)
// ---------------------------------------------------------------------------

enum class OnlinePluginAvailability {
    READY,
    NOT_INSTALLED,
    DISABLED_OR_INVALID,
}

fun onlinePluginAvailability(
    validEnabledOnline: Int,
    installedOnline: Int,
    invalidOnline: Int,
): OnlinePluginAvailability = when {
    validEnabledOnline > 0 -> OnlinePluginAvailability.READY
    installedOnline == 0 && invalidOnline == 0 -> OnlinePluginAvailability.NOT_INSTALLED
    else -> OnlinePluginAvailability.DISABLED_OR_INVALID
}

/** Best-effort check whether raw manifest text still advertises `online-search`. */
fun manifestTextMayBeOnlineSearch(text: String): Boolean {
    val value = try {
        Json.parseToJsonElement(text)
    } catch (_: Exception) {
        return false
    }
    val obj = value as? JsonObject ?: return false
    val capabilities = obj["capabilities"] as? JsonArray ?: return false
    return capabilities.any { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content == CAPABILITY_ONLINE_SEARCH }
}

/** Classify installed online-search plugins for UI notices and validation. */
fun classifyOnlineAvailability(manager: PluginManager): OnlinePluginAvailability {
    val entries = manager.scan()
    val validOnline = entries.filter { entry ->
        entry.valid && entry.manifest?.hasCapability(CAPABILITY_ONLINE_SEARCH) == true
    }
    val validEnabledOnline = validOnline.count { it.enabled }
    val installedOnline = validOnline.size
    val invalidOnline = entries.count { entry ->
        if (entry.valid) return@count false
        val manifestFile = File(File(manager.pluginsDir(), entry.directoryName), "plugin.json")
        val text = try {
            if (manifestFile.isFile) manifestFile.readText(Charsets.UTF_8) else ""
        } catch (_: Exception) {
            ""
        }
        manifestTextMayBeOnlineSearch(text)
    }
    return onlinePluginAvailability(validEnabledOnline, installedOnline, invalidOnline)
}

// ---------------------------------------------------------------------------
// Plugin gateway backed by PluginManager
// ---------------------------------------------------------------------------

/** [OnlinePluginGateway] that dispatches [online-search] calls to Wasm plugins. */
class PluginManagerOnlineGateway(private val manager: PluginManager) : OnlinePluginGateway {

    private fun onlineManifest(entry: InstalledPlugin): PluginManifest? =
        entry.manifest?.takeIf { it.id == entry.id && it.hasCapability(CAPABILITY_ONLINE_SEARCH) }

    override fun isAvailable(sourceId: String): Boolean {
        val entry = manager.scan().firstOrNull { it.id == sourceId } ?: return false
        if (!entry.valid || !entry.enabled) return false
        val manifest = entry.manifest ?: return false
        return manifest.id == sourceId && manifest.hasCapability(CAPABILITY_ONLINE_SEARCH)
    }

    override fun call(
        sourceId: String,
        method: String,
        paramsJson: String,
        timeoutMs: Long,
    ): PluginInvocationResponse {
        val entry = manager.scan().firstOrNull { it.id == sourceId }
        if (entry == null || !entry.valid || !entry.enabled) {
            throw OnlinePluginException.Unavailable(sourceId)
        }
        val manifest = entry.manifest
        if (manifest == null || manifest.id != sourceId) {
            throw OnlinePluginException.Unavailable(sourceId)
        }
        if (onlineManifest(entry) == null) {
            throw OnlinePluginException.MissingCapability(sourceId)
        }
        val response = try {
            manager.callPlugin(
                pluginId = sourceId,
                method = method,
                paramsJson = paramsJson,
                timeoutMillis = timeoutMs,
                interactive = false,
            )
        } catch (e: PluginCallException) {
            val message = when (e.kind) {
                PluginFailureKind.TIMEOUT -> "插件调用超时（$timeoutMs 毫秒）"
                else -> e.message ?: e.kind.name
            }
            throw OnlinePluginException.InvocationFailed(message)
        } catch (e: com.janeluo.tuneunseal.model.CoreError) {
            throw OnlinePluginException.Unavailable(sourceId)
        }
        return PluginInvocationResponse(
            ok = response.ok,
            dataJson = response.dataJson,
            errorCode = response.error?.code,
            errorMessage = response.error?.message,
        )
    }
}

// ---------------------------------------------------------------------------
// Pure UI-state helpers (desktop `state.rs` parity)
// ---------------------------------------------------------------------------

/** Format the download-directory hint with only the final directory name. */
fun onlineDownloadDirHint(display: String): String {
    val trimmed = display.trimEnd('\\', '/')
    val leaf = trimmed.split('\\', '/').lastOrNull { it.isNotEmpty() } ?: trimmed
    if (leaf.isEmpty()) return "下载到：…"
    val sep = if (display.contains('\\')) '\\' else '/'
    return "下载到：…$sep$leaf"
}

/** Unified empty/loading/result state chosen for the result panel. */
enum class OnlineResultState {
    Searching,
    AllFailed,
    FilterNoHit,
    AllHidden,
    NoResult,
    Results,
}

fun onlineResultState(
    searching: Boolean,
    allFailed: Boolean,
    filterActive: Boolean,
    visibleRows: Int,
    playableTotal: Int,
    hiddenTotal: Int,
    showHidden: Boolean,
): OnlineResultState = when {
    searching -> OnlineResultState.Searching
    allFailed -> OnlineResultState.AllFailed
    filterActive && visibleRows == 0 -> OnlineResultState.FilterNoHit
    playableTotal == 0 && hiddenTotal > 0 && !showHidden -> OnlineResultState.AllHidden
    visibleRows == 0 -> OnlineResultState.NoResult
    else -> OnlineResultState.Results
}

/** Format the hidden summary text (`已隐藏 N 首（未找到直链 X / 仅试听 Y）`). */
fun hiddenSummaryText(tracks: List<OnlineTrack>): String {
    val (noLink, trial) = onlineHiddenCounts(tracks)
    val total = noLink + trial
    return "已隐藏 $total 首（未找到直链 $noLink / 仅试听 $trial）"
}

/** Rows visible under the default hide-unplayable policy and the filter text. */
fun visibleOnlineTracks(
    tracks: List<OnlineTrack>,
    showHidden: Boolean,
    filterText: String,
): List<OnlineTrack> = tracks.filter { track ->
    (showHidden || track.playable) && onlineFilterMatches(track, filterText)
}

/**
 * Search-form validation message for the online page: returns `null` when the
 * request may proceed, otherwise the user-visible Chinese message.
 */
fun onlineSearchValidationMessage(
    query: String,
    availability: OnlinePluginAvailability,
    selectedSourceCount: Int,
): String? = when {
    query.trim().isEmpty() -> "请输入关键词"
    availability == OnlinePluginAvailability.NOT_INSTALLED ->
        "尚未安装在线搜索插件，请前往「插件管理」安装并启用插件"
    availability == OnlinePluginAvailability.DISABLED_OR_INVALID ->
        "在线搜索插件未启用，请前往「插件管理」启用插件后重试"
    selectedSourceCount <= 0 -> "至少勾选一个音源"
    else -> null
}

