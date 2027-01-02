package com.janeluo.tuneunseal.plugin.host

import com.janeluo.tuneunseal.model.CAPABILITY_UI
import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.FileGrant
import com.janeluo.tuneunseal.model.GrantMode
import com.janeluo.tuneunseal.model.PluginGrants
import com.janeluo.tuneunseal.model.PluginManifest
import com.janeluo.tuneunseal.model.defaultGrants
import com.janeluo.tuneunseal.model.normalizePluginGrants
import com.janeluo.tuneunseal.model.validateFileGrant
import com.janeluo.tuneunseal.model.effectiveNetworkGrant
import com.janeluo.tuneunseal.model.hostMatches

/** One permission prompt raised for a `GrantMode.ASK` call. */
sealed class PermissionRequest {
    abstract val pluginId: String
    abstract fun summary(): String

    data class Network(override val pluginId: String, val host: String) : PermissionRequest() {
        override fun summary(): String = "访问网络主机 $host"
    }

    data class FileRead(override val pluginId: String, val path: String) : PermissionRequest() {
        override fun summary(): String = "读取文件 $path"
    }

    data class FileWrite(override val pluginId: String, val path: String) : PermissionRequest() {
        override fun summary(): String = "写入文件 $path"
    }
}

/**
 * Foreground permission prompt callback. Returns true only when a foreground
 * activity showed a dialog and the user allowed this single request.
 */
interface PermissionPrompter {
    /** True only when a foreground activity is currently able to show a dialog. */
    fun isAvailable(): Boolean

    /** Show the prompt; returns true only when the user allowed this single request. */
    fun confirm(request: PermissionRequest): Boolean

    companion object {
        /** Non-interactive (background / CLI): `ask` resolves to permission_required. */
        val NON_INTERACTIVE: PermissionPrompter = object : PermissionPrompter {
            override fun isAvailable(): Boolean = false
            override fun confirm(request: PermissionRequest): Boolean = false
        }
    }
}

/** Manifest-aware grant store facade implemented by [PluginManager]. */
interface PluginGrantStore {
    /** Re-read grants from disk merged with manifest defaults. */
    fun loadGrants(manifest: PluginManifest): PluginGrants

    /** Validate, normalize and persist grants (write is best-effort locked). */
    fun saveGrants(manifest: PluginManifest, grants: PluginGrants): PluginGrants
}

/**
 * Validate grants against the manifest and installed root directories.
 * Unknown network hosts are rejected; undeclared file capabilities become
 * deny; declared file `allow` needs at least one accessible directory.
 */
fun validateGrantsForSave(
    manifest: PluginManifest,
    grants: PluginGrants,
    directoryChecker: (String) -> String?,
): PluginGrants {
    val declared = manifest.permissions.networkHosts
    for (host in grants.network.keys) {
        if (!declared.contains(host)) {
            throw CoreError.InvalidInput("插件 ${manifest.id} 未在清单中声明网络主机 $host，不能授权")
        }
    }
    val network = LinkedHashMap<String, GrantMode>()
    for (host in declared) {
        network[host] = grants.network[host] ?: GrantMode.ALLOW
    }
    val fileRead = validateDeclaredFileGrant(manifest, "file_read", manifest.permissions.fileRead, grants.fileRead, directoryChecker)
    val fileWrite = validateDeclaredFileGrant(manifest, "file_write", manifest.permissions.fileWrite, grants.fileWrite, directoryChecker)
    return PluginGrants(network = network, fileRead = fileRead, fileWrite = fileWrite)
}

private fun validateDeclaredFileGrant(
    manifest: PluginManifest,
    field: String,
    declared: Boolean,
    grant: FileGrant,
    directoryChecker: (String) -> String?,
): FileGrant {
    val normalized = validateFileGrant(manifest.id, field, declared, grant)
    if (normalized.mode == GrantMode.ALLOW) {
        for (dir in normalized.directories) {
            directoryChecker(dir)?.let { reason ->
                throw CoreError.InvalidInput("插件 ${manifest.id} 的 $field 授权目录无效（$dir）：$reason")
            }
        }
    }
    return normalized
}

/** Revoke-all preset: every network host and file capability denied, directories cleared. */
fun revokedAllGrants(manifest: PluginManifest): PluginGrants = PluginGrants(
    network = manifest.permissions.networkHosts.associateWith { GrantMode.DENY },
    fileRead = FileGrant(GrantMode.DENY, emptyList()),
    fileWrite = FileGrant(GrantMode.DENY, emptyList()),
)

/** Whether a manifest can render any host-owned UI entry. */
fun hasDeclarativeUi(manifest: PluginManifest): Boolean =
    manifest.hasCapability(CAPABILITY_UI) && manifest.ui != null

/** Merge saved grants with manifest defaults; drops undeclared capabilities. */
fun mergeLoadedGrants(manifest: PluginManifest, saved: PluginGrants?): PluginGrants {
    if (saved == null) return defaultGrants(manifest)
    return normalizePluginGrants(manifest, saved)
}

/** Declared manifest host patterns that match [host] (exact or wildcard). */
fun matchingNetworkPatterns(manifest: PluginManifest, host: String): List<String> =
    manifest.permissions.networkHosts.filter { hostMatches(host, it) }

/**
 * Whether an "always allow" decision for [host] can be persisted: the host must
 * match at least one declared pattern and the current effective grant must be ASK.
 */
fun canPersistAlwaysAllowNetwork(
    manifest: PluginManifest,
    grants: PluginGrants,
    host: String,
): Boolean {
    if (matchingNetworkPatterns(manifest, host).isEmpty()) return false
    return effectiveNetworkGrant(manifest.permissions.networkHosts, grants, host) == GrantMode.ASK
}

/**
 * Persist an "always allow" decision for [host] by setting **every** matching
 * declared host pattern to ALLOW, so wildcard/overlap matches stay consistent
 * with the runtime's strictest-match evaluation. Returns null without calling
 * [save] when nothing is persistable (no matching pattern, effective grant is
 * not ASK, or the normalized result would not evaluate to ALLOW for [host]).
 */
fun persistAlwaysAllowNetwork(
    manifest: PluginManifest,
    current: PluginGrants,
    host: String,
    save: (PluginGrants) -> Unit,
): PluginGrants? {
    val matching = matchingNetworkPatterns(manifest, host)
    if (matching.isEmpty()) return null
    if (effectiveNetworkGrant(manifest.permissions.networkHosts, current, host) != GrantMode.ASK) return null
    val updated = normalizePluginGrants(
        manifest,
        current.copy(network = current.network + matching.associateWith { GrantMode.ALLOW }),
    )
    if (effectiveNetworkGrant(manifest.permissions.networkHosts, updated, host) != GrantMode.ALLOW) return null
    save(updated)
    return updated
}
