package com.janeluo.tuneunseal.model

/** Maximum number of granted directories per file capability (desktop parity). */
const val MAX_GRANT_DIRECTORIES: Int = 32

/** Maximum length of one granted directory path in characters. */
const val MAX_GRANT_DIR_CHARS: Int = 1024

/** Maximum number of plugin config properties (desktop parity, M4 uses it). */
const val MAX_CONFIG_PROPERTIES: Int = 64

/** Maximum serialized plugin config size accepted by the store (512 KiB). */
const val MAX_CONFIG_JSON_BYTES: Int = 512 * 1024

/**
 * How a plugin permission is handled when a plugin requests it.
 *
 * Serialized as `"allow"`, `"ask"` or `"deny"` (`snake_case`), default `ask`.
 */
enum class GrantMode(val jsonValue: String) {
    ALLOW("allow"),
    ASK("ask"),
    DENY("deny");

    companion object {
        fun fromJson(value: String): GrantMode? = entries.firstOrNull { it.jsonValue == value }
    }
}

/**
 * File read or write grant: a mode plus allowed directory roots used when the
 * mode is [GrantMode.ALLOW]. Defaults to `ask` with no directories.
 */
data class FileGrant(
    val mode: GrantMode = GrantMode.ASK,
    val directories: List<String> = emptyList(),
)

/**
 * Complete permission grant set for one plugin
 * (`plugin-permissions/<plugin_id>.json`).
 *
 * Schema matches desktop `PluginGrants`:
 * `{ "network": { "<manifest host pattern>": "allow|ask|deny" },
 *    "file_read": { "mode": "...", "directories": [...] },
 *    "file_write": { "mode": "...", "directories": [...] } }`.
 */
data class PluginGrants(
    val network: Map<String, GrantMode> = emptyMap(),
    val fileRead: FileGrant = FileGrant(),
    val fileWrite: FileGrant = FileGrant(),
) {
    /** Mode for one network host pattern (exact manifest pattern key); unknown -> deny. */
    fun networkMode(hostPattern: String): GrantMode = network[hostPattern] ?: GrantMode.DENY

    companion object {
        /**
         * Safe defaults when no grants file exists yet: declared network hosts
         * are allowed; file capabilities declared in the manifest require
         * authorization (`ask`), undeclared ones are fixed `deny`.
         */
        fun defaultsForPermissions(
            networkHosts: List<String>,
            fileReadDeclared: Boolean,
            fileWriteDeclared: Boolean,
        ): PluginGrants = PluginGrants(
            network = networkHosts.associateWith { GrantMode.ALLOW },
            fileRead = FileGrant(if (fileReadDeclared) GrantMode.ASK else GrantMode.DENY),
            fileWrite = FileGrant(if (fileWriteDeclared) GrantMode.ASK else GrantMode.DENY),
        )
    }
}

/**
 * Validate a plugin ID with the desktop v0.6.1 rules:
 * 2-40 ASCII bytes, starts with a lowercase letter or digit, then lowercase
 * letters, digits, `.`, `_` or `-`, and never contains `..`.
 *
 * Returns null when valid, otherwise a human-readable Chinese reason.
 */
fun validatePluginId(id: String): String? {
    val bytes = id.toByteArray(Charsets.UTF_8)
    if (bytes.size < 2 || bytes.size > 40) {
        return "长度必须为 2-40 个字符"
    }
    val first = bytes[0].toInt().toChar()
    if (!(first in 'a'..'z' || first in '0'..'9')) {
        return "必须以小写字母或数字开头"
    }
    for (i in 1 until bytes.size) {
        val b = bytes[i].toInt().toChar()
        if (!(b in 'a'..'z' || b in '0'..'9' || b == '.' || b == '_' || b == '-')) {
            return "只能包含小写字母、数字、点、下划线和连字符"
        }
    }
    if (id.contains("..")) {
        return "不能包含连续的 .."
    }
    return null
}

/** Canonicalize persisted plugin IDs: keep valid IDs, sort and deduplicate. */
fun canonicalPluginIds(ids: List<String>): List<String> =
    ids.map { it.trim() }
        .filter { validatePluginId(it) == null }
        .distinct()
        .sorted()

/**
 * Drop directories unless mode is `allow`, trim entries and drop blanks /
 * duplicates (desktop `normalize_file_grant`). Used as the first step of
 * [validateFileGrant] and by schema-only callers.
 */
fun normalizeFileGrant(grant: FileGrant): FileGrant {
    if (grant.mode != GrantMode.ALLOW) {
        return FileGrant(mode = grant.mode, directories = emptyList())
    }
    val directories = ArrayList<String>()
    for (raw in grant.directories) {
        val dir = raw.trim()
        if (dir.isNotEmpty() && directories.none { it == dir }) directories.add(dir)
    }
    return FileGrant(mode = grant.mode, directories = directories)
}

/**
 * Validate a file grant for save against manifest declarations
 * (desktop `validate_file_grant`). M4 builds the full permission UI on this;
 * M1-A only persists the schema.
 *
 * @throws CoreError.InvalidInput with the desktop-compatible message.
 */
fun validateFileGrant(
    pluginId: String,
    field: String,
    declared: Boolean,
    grant: FileGrant,
): FileGrant {
    if (!declared) {
        if (grant.mode == GrantMode.ALLOW) {
            throw CoreError.InvalidInput("插件 $pluginId 未在清单中声明 $field 权限，不能授权")
        }
        return FileGrant(mode = GrantMode.DENY, directories = emptyList())
    }
    if (grant.mode != GrantMode.ALLOW) {
        return FileGrant(mode = grant.mode, directories = emptyList())
    }
    if (grant.directories.isEmpty()) {
        throw CoreError.InvalidInput("插件 $pluginId 的 $field 设为 Allow 时至少需要授权一个目录")
    }
    if (grant.directories.size > MAX_GRANT_DIRECTORIES) {
        throw CoreError.InvalidInput(
            "插件 $pluginId 的 $field 授权目录过多（最多 $MAX_GRANT_DIRECTORIES 个）",
        )
    }
    val directories = ArrayList<String>()
    for (raw in grant.directories) {
        val canonical = try {
            validateGrantDirectory(raw)
        } catch (e: CoreError.InvalidInput) {
            throw CoreError.InvalidInput("$field 授权目录无效（$raw）：${e.message}")
        }
        if (directories.none { it == canonical }) directories.add(canonical)
    }
    return FileGrant(mode = GrantMode.ALLOW, directories = directories)
}

/**
 * Validate a granted directory root string (desktop `validate_grant_directory`).
 *
 * Android grants are SAF tree URIs / app-private paths, so this checks the
 * structural rules shared with desktop (non-empty, length, no control chars,
 * absolute-looking or URI, no `..` segment). Filesystem existence and symlink
 * canonicalization are resolved by the caller (M4).
 */
fun validateGrantDirectory(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) throw CoreError.InvalidInput("路径不能为空")
    if (PlaylistLogic.charCount(trimmed) > MAX_GRANT_DIR_CHARS) {
        throw CoreError.InvalidInput("路径过长（最多 $MAX_GRANT_DIR_CHARS 个字符）")
    }
    if (trimmed.any { it.isISOControl() || it == '\u0000' }) {
        throw CoreError.InvalidInput("路径不能包含控制字符或空字符")
    }
    val isUri = Regex("""^[A-Za-z][A-Za-z0-9+.-]*://""").containsMatchIn(trimmed)
    if (!isUri && !isAbsoluteDownloadDir(trimmed)) {
        throw CoreError.InvalidInput("必须是绝对路径")
    }
    val segments = trimmed.split('/', '\\')
    if (segments.any { it == ".." }) {
        throw CoreError.InvalidInput("路径不能包含 ..")
    }
    return trimmed
}

/**
 * Curated list of config field kinds supported by the host-rendered plugin
 * config form (desktop `ui.config` JSON Schema subset, defined for M4 schema
 * compatibility; validation UI is M4).
 */
enum class ConfigFieldKind(val jsonValue: String) {
    STRING("string"),
    NUMBER("number"),
    BOOLEAN("boolean"),
    ENUM("enum"),
    PATH("path"),
    SECRET("secret");

    companion object {
        fun fromJson(value: String): ConfigFieldKind? = entries.firstOrNull { it.jsonValue == value }
    }
}
