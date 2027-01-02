package com.janeluo.tuneunseal.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Required value of `plugin.json`'s `schema` field. */
const val PLUGIN_SCHEMA: String = "tuneunseal.plugin.v2"

/** Host/plugin ABI version implemented by this build. */
const val PLUGIN_API_VERSION: Int = 2

/** Default entry wasm filename inside a `.tupkg` package. */
const val DEFAULT_PLUGIN_ENTRY: String = "plugin.wasm"

/** Current application version used for `min_app_version` checks (desktop baseline parity). */
const val PLUGIN_HOST_APP_VERSION: String = "0.6.1"

const val CAPABILITY_ONLINE_SEARCH: String = "online-search"
const val CAPABILITY_UI: String = "ui"
const val CAPABILITY_CLI: String = "cli"

const val MAX_HOST_PATTERNS: Int = 64
const val MAX_PAGE_ACTIONS: Int = 16
const val MAX_PLUGIN_CLI_COMMANDS: Int = 16
const val MAX_STRING_VALUE_BYTES: Int = 8192
const val MAX_PATH_VALUE_CHARS: Int = 1024
const val MAX_ENUM_OPTIONS: Int = 64
const val MAX_SECRET_VALUE_BYTES: Int = 8192

/** Built-in CLI command names that plugin commands may not shadow. */
val RESERVED_CLI_COMMAND_NAMES: Set<String> = setOf(
    "help", "version", "gui", "plugin", "plugins", "update", "install", "uninstall",
    "enable", "disable", "list", "config", "status", "-h", "--help", "-v", "--version",
)

/** Fixed host-owned UI slots a plugin page can be mounted into. */
enum class UiPlacement(val jsonValue: String) {
    SIDEBAR("sidebar"),
    TOOLBAR("toolbar"),
    SETTINGS_SECTION("settings.section"),
    TOOLS_PAGE("tools.page");

    companion object {
        fun fromJson(value: String): UiPlacement? = entries.firstOrNull { it.jsonValue == value }
    }
}

enum class PathKind(val jsonValue: String) {
    FILE("file"),
    DIRECTORY("directory"),
    ANY("any");

    companion object {
        fun fromJson(value: String): PathKind? = entries.firstOrNull { it.jsonValue == value }
    }
}

/** One config property in the supported JSON Schema subset. */
data class UiConfigField(
    val kind: ConfigFieldKind,
    val title: String = "",
    val description: String = "",
    val defaultValue: JsonElement? = null,
    val enumValues: List<JsonElement> = emptyList(),
    val minimum: Double? = null,
    val maximum: Double? = null,
    val pathType: PathKind? = null,
    val placeholder: String? = null,
)

/** `ui.config`: an object schema with the supported field subset. */
data class UiConfigSchema(
    val title: String? = null,
    val properties: Map<String, UiConfigField> = emptyMap(),
    val required: List<String> = emptyList(),
) {
    val secretKeys: List<String>
        get() = properties.filterValues { it.kind == ConfigFieldKind.SECRET }.keys.sorted()
}

/** Declarative page action: host renders a button, calls `method` with `{action, config}`. */
data class UiPageAction(
    val id: String,
    val label: String,
    val method: String? = null,
    val description: String? = null,
    val confirm: String? = null,
) {
    val methodName: String get() = method ?: id
}

data class UiPage(val actions: List<UiPageAction> = emptyList())

/** Host-rendered UI declaration; plugins never provide HTML/JS/WebView. */
data class PluginUi(
    val placement: UiPlacement,
    val title: String? = null,
    val page: UiPage? = null,
    val config: UiConfigSchema? = null,
) {
    fun displayTitle(fallback: String): String = title ?: fallback
}

data class PluginCliCommand(
    val name: String,
    val description: String,
    val method: String? = null,
    val hidden: Boolean = false,
) {
    val methodName: String get() = method ?: "cli.$name"
}

data class PluginCli(val commands: List<PluginCliCommand> = emptyList())

data class PluginPermissions(
    val networkHosts: List<String> = emptyList(),
    val fileRead: Boolean = false,
    val fileWrite: Boolean = false,
)

/** Parsed and normalized `plugin.json` v2 manifest. */
data class PluginManifest(
    val schema: String,
    val id: String,
    val name: String,
    val version: String,
    val apiVersion: Int,
    val minAppVersion: String,
    val description: String = "",
    val author: String = "",
    val homepage: String? = null,
    val license: String? = null,
    val icon: String? = null,
    val capabilities: List<String> = emptyList(),
    val entry: String = DEFAULT_PLUGIN_ENTRY,
    val permissions: PluginPermissions = PluginPermissions(),
    val ui: PluginUi? = null,
    val cli: PluginCli? = null,
) {
    fun hasCapability(capability: String): Boolean = capabilities.contains(capability)
    val uiTitle: String get() = ui?.displayTitle(name) ?: name
}

private fun invalid(message: String): Nothing = throw CoreError.InvalidInput(message)

/**
 * Parse and validate `plugin.json` v2 text (desktop `parse_manifest` parity).
 * Throws [CoreError.InvalidInput] with a readable Chinese message on failure.
 */
fun parsePluginManifest(
    jsonText: String,
    currentAppVersion: String = PLUGIN_HOST_APP_VERSION,
): PluginManifest {
    val root = try {
        Json.parseToJsonElement(jsonText)
    } catch (e: Exception) {
        invalid("插件清单不是有效的 JSON：${e.message ?: e.javaClass.simpleName}")
    }
    val obj = root as? JsonObject ?: invalid("插件清单必须是 JSON 对象")
    return validatePluginManifest(parseManifestObject(obj), currentAppVersion)
}

private fun JsonObject.str(key: String): String? {
    val el = this[key] ?: return null
    if (el is JsonNull) return null
    val p = el as? JsonPrimitive ?: invalid("插件清单字段 $key 必须是字符串")
    if (!p.isString) invalid("插件清单字段 $key 必须是字符串")
    return p.content
}

private fun JsonObject.optStr(key: String): String? = str(key)

private fun JsonObject.optBool(key: String): Boolean {
    val el = this[key] ?: return false
    if (el is JsonNull) return false
    val p = el as? JsonPrimitive ?: invalid("插件清单字段 $key 必须是布尔值")
    return p.booleanOrNull ?: invalid("插件清单字段 $key 必须是布尔值")
}

private fun JsonObject.optStringList(key: String): List<String> {
    val el = this[key] ?: return emptyList()
    if (el is JsonNull) return emptyList()
    val arr = el as? JsonArray ?: invalid("插件清单字段 $key 必须是字符串数组")
    return arr.map { item ->
        val p = item as? JsonPrimitive
        if (p == null || !p.isString) invalid("插件清单字段 $key 只能包含字符串")
        p.content
    }
}

private fun parseManifestObject(o: JsonObject): PluginManifest {
    val schema = o.str("schema") ?: ""
    val id = o.str("id") ?: invalid("插件清单缺少 id")
    val name = o.str("name") ?: invalid("插件清单缺少 name")
    val version = o.str("version") ?: invalid("插件清单缺少 version")
    val apiEl = o["api_version"]
    val apiVersion = when {
        apiEl is JsonPrimitive && !apiEl.isString -> apiEl.content.toIntOrNull()
            ?: invalid("插件 api_version 必须是整数")
        else -> invalid("插件清单缺少 api_version")
    }
    val minAppVersion = o.str("min_app_version") ?: ""
    val permissionsObj = o["permissions"]
    val permissions = if (permissionsObj == null || permissionsObj is JsonNull) {
        PluginPermissions()
    } else {
        val po = permissionsObj as? JsonObject ?: invalid("插件清单字段 permissions 必须是对象")
        PluginPermissions(
            networkHosts = po.optStringList("network_hosts"),
            fileRead = po.optBool("file_read"),
            fileWrite = po.optBool("file_write"),
        )
    }
    val ui = o["ui"]?.takeIf { it !is JsonNull }?.let { parseUi(it) }
    val cli = o["cli"]?.takeIf { it !is JsonNull }?.let { parseCli(it) }
    return PluginManifest(
        schema = schema,
        id = id,
        name = name,
        version = version,
        apiVersion = apiVersion,
        minAppVersion = minAppVersion,
        description = o.str("description") ?: "",
        author = o.str("author") ?: "",
        homepage = o.optStr("homepage"),
        license = o.optStr("license"),
        icon = o.optStr("icon"),
        capabilities = o.optStringList("capabilities"),
        entry = o.str("entry") ?: DEFAULT_PLUGIN_ENTRY,
        permissions = permissions,
        ui = ui,
        cli = cli,
    )
}

private fun parseUi(el: JsonElement): PluginUi {
    val o = el as? JsonObject ?: invalid("插件清单字段 ui 必须是对象")
    val placementRaw = o.str("placement") ?: invalid("插件 ui.placement 缺失")
    val placement = UiPlacement.fromJson(placementRaw)
        ?: invalid("插件 ui.placement 无效：$placementRaw（支持 sidebar、toolbar、settings.section、tools.page）")
    val page = o["page"]?.takeIf { it !is JsonNull }?.let { pEl ->
        val po = pEl as? JsonObject ?: invalid("插件 ui.page 必须是对象")
        val actionsEl = po["actions"] ?: JsonNull
        val actions = if (actionsEl is JsonNull) emptyList() else {
            val arr = actionsEl as? JsonArray ?: invalid("插件 ui.page.actions 必须是数组")
            arr.map { aEl ->
                val ao = aEl as? JsonObject ?: invalid("插件 ui.page.actions 项必须是对象")
                UiPageAction(
                    id = ao.str("id") ?: invalid("插件 ui.page.actions 缺少 id"),
                    label = ao.str("label") ?: invalid("插件 ui.page.actions 缺少 label"),
                    method = ao.optStr("method"),
                    description = ao.optStr("description"),
                    confirm = ao.optStr("confirm"),
                )
            }
        }
        UiPage(actions)
    }
    val config = o["config"]?.takeIf { it !is JsonNull }?.let { parseConfigSchema(it) }
    return PluginUi(placement = placement, title = o.optStr("title"), page = page, config = config)
}

private fun parseConfigSchema(el: JsonElement): UiConfigSchema {
    val o = el as? JsonObject ?: invalid("插件 ui.config 必须是对象")
    val propsEl = o["properties"] ?: invalid("插件 ui.config 缺少 properties")
    val propsObj = propsEl as? JsonObject ?: invalid("插件 ui.config.properties 必须是对象")
    val properties = LinkedHashMap<String, UiConfigField>()
    for ((key, value) in propsObj) {
        val fo = value as? JsonObject ?: invalid("插件 ui.config.$key 必须是对象")
        val typeStr = fo.str("type") ?: invalid("插件 ui.config.$key 缺少 type")
        val kind = ConfigFieldKind.fromJson(typeStr)
            ?: invalid("插件 ui.config.$key 的 type 不受支持：$typeStr")
        val enumValues = (fo["enum"]?.takeIf { it !is JsonNull }?.let { e ->
            val arr = e as? JsonArray ?: invalid("插件 ui.config.$key.enum 必须是数组")
            arr.toList()
        } ?: emptyList())
        val minimum = fo["minimum"]?.takeIf { it !is JsonNull }?.let { num ->
            val p = num as? JsonPrimitive ?: invalid("插件 ui.config.$key.minimum 必须是数字")
            p.doubleOrNull ?: invalid("插件 ui.config.$key.minimum 必须是数字")
        }
        val maximum = fo["maximum"]?.takeIf { it !is JsonNull }?.let { num ->
            val p = num as? JsonPrimitive ?: invalid("插件 ui.config.$key.maximum 必须是数字")
            p.doubleOrNull ?: invalid("插件 ui.config.$key.maximum 必须是数字")
        }
        val pathType = fo.optStr("path_type")?.let {
            PathKind.fromJson(it) ?: invalid("插件 ui.config.$key.path_type 无效：$it")
        }
        properties[key] = UiConfigField(
            kind = kind,
            title = fo.optStr("title") ?: "",
            description = fo.optStr("description") ?: "",
            defaultValue = fo["default"]?.takeIf { it !is JsonNull },
            enumValues = enumValues,
            minimum = minimum,
            maximum = maximum,
            pathType = pathType,
            placeholder = fo.optStr("placeholder"),
        )
    }
    val required = o.optStringList("required")
    return UiConfigSchema(title = o.optStr("title"), properties = properties, required = required)
}

private fun parseCli(el: JsonElement): PluginCli {
    val o = el as? JsonObject ?: invalid("插件清单字段 cli 必须是对象")
    val commandsEl = o["commands"] ?: invalid("插件 cli.commands 缺失")
    val arr = commandsEl as? JsonArray ?: invalid("插件 cli.commands 必须是数组")
    val commands = arr.map { cEl ->
        val co = cEl as? JsonObject ?: invalid("插件 cli.commands 项必须是对象")
        PluginCliCommand(
            name = co.str("name") ?: invalid("插件 cli.commands 缺少 name"),
            description = co.str("description") ?: invalid("插件 cli.commands 缺少 description"),
            method = co.optStr("method"),
            hidden = co.optBool("hidden"),
        )
    }
    return PluginCli(commands)
}

/** Semantic validation + normalization (desktop `validate_manifest` parity). */
fun validatePluginManifest(
    input: PluginManifest,
    currentAppVersion: String = PLUGIN_HOST_APP_VERSION,
): PluginManifest {
    var m = input
    if (m.schema.trim() != PLUGIN_SCHEMA) {
        invalid("不支持的插件清单格式：schema 必须为 $PLUGIN_SCHEMA")
    }
    validatePluginId(m.id)?.let { invalid("插件 ID 无效：$it") }

    val name = m.name.trim()
    if (name.isEmpty()) invalid("插件名称不能为空")
    if (name.length > 100) invalid("插件名称过长（最多 100 个字符）")
    m = m.copy(name = name)

    if (parseSemVer(m.version) == null) {
        invalid("插件版本号无效：${semVerError(m.version) ?: "格式错误"}（需要 semver，例如 1.0.0）")
    }
    if (m.apiVersion != PLUGIN_API_VERSION) {
        invalid("插件 api_version 无效：必须为 $PLUGIN_API_VERSION（当前为 ${m.apiVersion}）")
    }
    val minApp = parseSemVer(m.minAppVersion) ?: invalid(
        "插件 min_app_version 无效：${semVerError(m.minAppVersion) ?: "格式错误"}（需要 semver，例如 0.4.0）",
    )
    if (m.minAppVersion.trim().isEmpty()) {
        invalid("插件 min_app_version 无效：缺少版本号（需要 semver，例如 0.4.0）")
    }
    val current = parseSemVer(currentAppVersion) ?: invalid("当前应用版本号无效：$currentAppVersion")
    if (compareSemVer(minApp, current) > 0) {
        invalid("插件要求应用版本至少 ${m.minAppVersion}，当前应用版本为 $currentAppVersion")
    }

    if (m.description.length > 2000) invalid("插件描述过长（最多 2000 个字符）")
    if (m.author.length > 200) invalid("插件作者过长（最多 200 个字符）")

    val homepage = m.homepage?.trim()?.takeIf { it.isNotEmpty() }
    if (homepage != null) {
        if (homepage.length > 500) invalid("插件 homepage 过长（最多 500 个字符）")
        if (!isHttpUrl(homepage)) invalid("插件 homepage 无效：必须是 http 或 https 地址")
    }
    val license = m.license?.trim()?.takeIf { it.isNotEmpty() }
    if (license != null && license.length > 64) invalid("插件 license 过长（最多 64 个字符）")
    val icon = m.icon?.trim()?.takeIf { it.isNotEmpty() }
    if (icon != null && (icon.length > 64 || !isPlainFilename(icon))) {
        invalid("插件 icon 无效：必须是根目录下的文件名（当前为 $icon）")
    }

    if (m.capabilities.size > 16) invalid("插件能力列表过长（最多 16 项）")
    val capabilities = ArrayList<String>()
    for (cap in m.capabilities) {
        if (cap !in setOf(CAPABILITY_ONLINE_SEARCH, CAPABILITY_UI, CAPABILITY_CLI)) {
            invalid("不支持的插件能力：$cap（支持 online-search、ui、cli）")
        }
        if (!capabilities.contains(cap)) capabilities.add(cap)
    }
    val hasUi = capabilities.contains(CAPABILITY_UI)
    val hasCli = capabilities.contains(CAPABILITY_CLI)
    if (m.ui != null && !hasUi) invalid("插件声明了 ui 区块，但 capabilities 缺少 $CAPABILITY_UI")
    if (m.ui == null && hasUi) invalid("插件 capabilities 声明了 ui，但缺少 ui 区块")
    val ui = m.ui?.let { validateUi(it) }
    if (m.cli != null && !hasCli) invalid("插件声明了 cli 区块，但 capabilities 缺少 $CAPABILITY_CLI")
    if (m.cli == null && hasCli) invalid("插件 capabilities 声明了 cli，但缺少 cli 区块")
    val cli = m.cli?.let { validateCli(it) }

    val entry = m.entry.trim()
    if (entry.isEmpty()) invalid("插件 entry 不能为空")
    if (entry.length > 64 || !isPlainFilename(entry)) {
        invalid("插件入口文件名无效：$entry（必须位于包根目录）")
    }
    if (!entry.lowercase().endsWith(".wasm")) invalid("插件入口必须是 .wasm 文件：$entry")
    if (entry.equals("plugin.json", ignoreCase = true)) invalid("插件入口不能是 plugin.json")

    val hostsIn = m.permissions.networkHosts
    if (hostsIn.size > MAX_HOST_PATTERNS) invalid("插件 permissions.network_hosts 过多（最多 $MAX_HOST_PATTERNS 项）")
    val hosts = ArrayList<String>()
    for (raw in hostsIn) {
        val pattern = validateHostPattern(raw)
            ?: invalid("network_hosts 无效：${hostPatternError(raw)}")
        if (!hosts.contains(pattern)) hosts.add(pattern)
    }

    return m.copy(
        schema = PLUGIN_SCHEMA,
        homepage = homepage,
        license = license,
        icon = icon,
        capabilities = capabilities,
        entry = entry,
        permissions = m.permissions.copy(networkHosts = hosts),
        ui = ui,
        cli = cli,
    )
}

private fun validateUi(ui: PluginUi): PluginUi {
    val title = ui.title?.trim()?.takeIf { it.isNotEmpty() }
    if (title != null && title.length > 100) invalid("插件 ui.title 过长（最多 100 个字符）")
    val page = ui.page?.let { p ->
        if (p.actions.size > MAX_PAGE_ACTIONS) invalid("插件 ui.page.actions 过多（最多 $MAX_PAGE_ACTIONS 项）")
        val seen = HashSet<String>()
        val actions = p.actions.map { raw ->
            val id = raw.id.trim()
            if (!isUiIdentifier(id)) {
                invalid("插件 ui.page.actions.id 无效：${raw.id}（需为小写字母/数字开头的 2-32 位标识符）")
            }
            if (!seen.add(id)) invalid("插件 ui.page.actions 包含重复的 id：$id")
            val label = raw.label.trim()
            if (label.isEmpty() || label.length > 40) {
                invalid("插件 ui.page.actions[\"$id\"].label 无效（长度需为 1-40 个字符）")
            }
            val method = raw.method?.trim()?.takeIf { it.isNotEmpty() }
            if (method != null && !isPluginMethodName(method)) {
                invalid("插件 ui.page.actions[\"$id\"].method 无效：$method")
            }
            val description = raw.description?.trim()?.takeIf { it.isNotEmpty() }
            if (description != null && description.length > 200) {
                invalid("插件 ui.page.actions[\"$id\"].description 过长（最多 200 个字符）")
            }
            val confirm = raw.confirm?.trim()?.takeIf { it.isNotEmpty() }
            if (confirm != null && confirm.length > 200) {
                invalid("插件 ui.page.actions[\"$id\"].confirm 过长（最多 200 个字符）")
            }
            raw.copy(id = id, label = label, method = method, description = description, confirm = confirm)
        }
        UiPage(actions)
    }
    val config = ui.config?.let { validateConfigSchema(it) }
    return ui.copy(title = title, page = page, config = config)
}

private fun validateCli(cli: PluginCli): PluginCli {
    if (cli.commands.size < 1 || cli.commands.size > MAX_PLUGIN_CLI_COMMANDS) {
        invalid("插件 cli.commands 数量无效（需为 1-$MAX_PLUGIN_CLI_COMMANDS 项）")
    }
    val seen = HashSet<String>()
    val commands = cli.commands.map { raw ->
        val name = raw.name.trim()
        if (!isCliCommandName(name)) {
            invalid("插件 cli.commands.name 无效：${raw.name}（需为小写字母/数字开头的 1-32 位标识符）")
        }
        if (RESERVED_CLI_COMMAND_NAMES.contains(name)) {
            invalid("插件 cli 命令名使用了保留名：$name")
        }
        if (!seen.add(name)) invalid("插件 cli.commands 包含重复的命令名：$name")
        val description = raw.description.trim()
        if (description.isEmpty() || description.length > 120) {
            invalid("插件 cli.commands[\"$name\"].description 无效（长度需为 1-120 个字符）")
        }
        val method = raw.method?.trim()?.takeIf { it.isNotEmpty() }
        if (method != null && !isPluginMethodName(method)) {
            invalid("插件 cli.commands[\"$name\"].method 无效：$method")
        }
        PluginCliCommand(name = name, description = description, method = method, hidden = raw.hidden)
    }
    return PluginCli(commands)
}

/** Validate and normalize `ui.config`. */
fun validateConfigSchema(schema: UiConfigSchema): UiConfigSchema {
    val title = schema.title?.trim()?.takeIf { it.isNotEmpty() }
    if (title != null && title.length > 80) invalid("插件 ui.config.title 过长（最多 80 个字符）")
    if (schema.properties.size > MAX_CONFIG_PROPERTIES) {
        invalid("插件 ui.config.properties 过多（最多 $MAX_CONFIG_PROPERTIES 项）")
    }
    val props = LinkedHashMap<String, UiConfigField>()
    for ((key, raw) in schema.properties) {
        if (!isValidConfigPropertyKey(key)) {
            invalid("插件 ui.config 属性名无效：$key（仅允许字母、数字、_、.、-，且以字母或 _ 开头）")
        }
        val titleText = raw.title.trim()
        if (titleText.length > 60) invalid("插件 ui.config.$key.title 过长（最多 60 个字符）")
        val description = raw.description.trim()
        if (description.length > 200) invalid("插件 ui.config.$key.description 过长（最多 200 个字符）")
        val placeholder = raw.placeholder?.trim()?.takeIf { it.isNotEmpty() }
        if (placeholder != null && placeholder.length > 80) {
            invalid("插件 ui.config.$key.placeholder 过长（最多 80 个字符）")
        }
        var field = raw.copy(
            title = titleText.ifEmpty { key },
            description = description,
            placeholder = placeholder,
        )
        when (field.kind) {
            ConfigFieldKind.ENUM -> {
                if (field.enumValues.isEmpty()) invalid("插件 ui.config.$key 为 enum 类型，必须提供非空 enum 选项")
                if (field.enumValues.size > MAX_ENUM_OPTIONS) {
                    invalid("插件 ui.config.$key.enum 选项过多（最多 $MAX_ENUM_OPTIONS 项）")
                }
                if (!field.enumValues.all { isPrimitiveJson(it) }) {
                    invalid("插件 ui.config.$key.enum 只能包含字符串、数字或布尔值")
                }
                if (field.enumValues.distinct() != field.enumValues) {
                    invalid("插件 ui.config.$key.enum 包含重复选项")
                }
                val def = field.defaultValue
                if (def != null && !field.enumValues.contains(def)) {
                    invalid("插件 ui.config.$key.default 不在 enum 选项内")
                }
            }
            ConfigFieldKind.SECRET -> {
                if (field.defaultValue != null) {
                    invalid("插件 ui.config.$key 为 secret 类型，不允许在清单中提供默认值")
                }
                if (field.enumValues.isNotEmpty()) {
                    invalid("插件 ui.config.$key 为 secret 类型，不能同时声明 enum")
                }
            }
            ConfigFieldKind.NUMBER -> {
                if (field.enumValues.isNotEmpty()) {
                    invalid("插件 ui.config.$key 为 number 类型，不能同时声明 enum")
                }
                val min = field.minimum
                val max = field.maximum
                if (min != null && max != null && min > max) {
                    invalid("插件 ui.config.$key 的 minimum 不能大于 maximum")
                }
            }
            else -> {
                if (field.enumValues.isNotEmpty()) {
                    invalid("插件 ui.config.$key 不是 enum 类型，不能声明 enum")
                }
            }
        }
        field.defaultValue?.let { def ->
            val err = validateConfigFieldValue(field, def)
            if (err != null) invalid("插件 ui.config.$key.default 无效：$err")
        }
        props[key] = field
    }
    val required = ArrayList<String>()
    for (key in schema.required) {
        if (!props.containsKey(key)) invalid("插件 ui.config.required 引用了不存在的属性：$key")
        if (required.contains(key)) invalid("插件 ui.config.required 包含重复属性：$key")
        required.add(key)
    }
    return UiConfigSchema(title = title, properties = props, required = required)
}

fun isValidConfigPropertyKey(key: String): Boolean {
    if (key.isEmpty() || key.length > 48) return false
    if (!(key[0] in 'a'..'z' || key[0] in 'A'..'Z' || key[0] == '_')) return false
    return key.drop(1).all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '.' || it == '-' }
}

private fun isPrimitiveJson(el: JsonElement): Boolean =
    el is JsonPrimitive && (el.isString || el.booleanOrNull != null || el.doubleOrNull != null)

/** Validate one value against a field; returns null when valid, otherwise a Chinese reason. */
fun validateConfigFieldValue(field: UiConfigField, value: JsonElement): String? = when (field.kind) {
    ConfigFieldKind.STRING -> {
        val p = value as? JsonPrimitive
        if (p == null || !p.isString) "必须是字符串"
        else if (p.content.toByteArray(Charsets.UTF_8).size > MAX_STRING_VALUE_BYTES) {
            "长度超过 $MAX_STRING_VALUE_BYTES 字节"
        } else null
    }
    ConfigFieldKind.NUMBER -> {
        val p = value as? JsonPrimitive
        val n = if (p != null && !p.isString) p.doubleOrNull else null
        when {
            n == null || !n.isFinite() -> "必须是有限数字"
            field.minimum != null && n < field.minimum -> "不能小于 ${formatNumber(field.minimum)}"
            field.maximum != null && n > field.maximum -> "不能大于 ${formatNumber(field.maximum)}"
            else -> null
        }
    }
    ConfigFieldKind.BOOLEAN -> {
        val p = value as? JsonPrimitive
        if (p != null && !p.isString && p.booleanOrNull != null) null else "必须是布尔值"
    }
    ConfigFieldKind.ENUM -> {
        if (field.enumValues.contains(value)) null else "必须是允许的选项之一"
    }
    ConfigFieldKind.PATH -> {
        val p = value as? JsonPrimitive
        if (p == null || !p.isString) "必须是路径字符串"
        else validatePathValue(p.content)
    }
    ConfigFieldKind.SECRET -> "secret 字段不能写入配置文件，请使用加密密钥存储"
}

private fun formatNumber(n: Double): String =
    if (n == n.toLong().toDouble()) n.toLong().toString() else n.toString()

/** Validate a path config value: empty allowed, else absolute, no control chars, no `..`. */
fun validatePathValue(raw: String): String? {
    if (raw.length > MAX_PATH_VALUE_CHARS) return "路径过长（最多 $MAX_PATH_VALUE_CHARS 个字符）"
    if (raw.isEmpty()) return null
    if (raw.any { it.isISOControl() || it == '\u0000' }) return "路径不能包含控制字符或空字符"
    val isUri = Regex("""^[A-Za-z][A-Za-z0-9+.-]*://""").containsMatchIn(raw)
    val absolute = raw.startsWith("/") || isUri || Regex("""^[A-Za-z]:[\\/]""").containsMatchIn(raw)
    if (!absolute) return "路径必须是绝对路径"
    if (raw.split('/', '\\').any { it == ".." }) return "路径不能包含 .."
    return null
}

/** Validate a complete non-secret config map against the schema. */
fun validateConfigValues(
    schema: UiConfigSchema,
    values: Map<String, JsonElement>,
): Map<String, JsonElement> {
    val out = LinkedHashMap<String, JsonElement>()
    for ((key, value) in values) {
        val field = schema.properties[key] ?: invalid("未知的配置项：$key")
        validateConfigFieldValue(field, value)?.let { invalid("配置项 $key 无效：$it") }
        out[key] = value
    }
    for (key in schema.required) {
        val field = schema.properties[key]
        val value = out[key]
        // A required string/path explicitly saved as an empty string counts as
        // missing; an omitted value is missing too. Form callers omit empty
        // fields so schema defaults still apply.
        val emptyText = (field?.kind == ConfigFieldKind.STRING || field?.kind == ConfigFieldKind.PATH) &&
            value is JsonPrimitive && value.isString && value.content.isEmpty()
        if (emptyText) invalid("缺少必填配置项：$key")
        val hasValue = value != null && value !is JsonNull
        val hasDefault = field?.defaultValue != null
        val isSecret = field?.kind == ConfigFieldKind.SECRET
        if (!hasValue && !hasDefault && !isSecret) invalid("缺少必填配置项：$key")
    }
    return out
}

/** Effective non-secret config: schema defaults overlaid with valid saved values. */
fun effectiveConfigValues(
    schema: UiConfigSchema,
    saved: Map<String, JsonElement>,
): Map<String, JsonElement> {
    val out = LinkedHashMap<String, JsonElement>()
    for ((key, field) in schema.properties) {
        if (field.kind == ConfigFieldKind.SECRET) continue
        val def = field.defaultValue ?: continue
        if (validateConfigFieldValue(field, def) == null) out[key] = def
    }
    for ((key, value) in saved) {
        val field = schema.properties[key] ?: continue
        if (field.kind == ConfigFieldKind.SECRET) continue
        if (validateConfigFieldValue(field, value) == null) out[key] = value
    }
    return out
}

/** Validate a secret value for a declared secret config key. */
fun validateSecretValue(schema: UiConfigSchema, key: String, value: String): Unit {
    val field = schema.properties[key]
    if (field == null || field.kind != ConfigFieldKind.SECRET) {
        invalid("插件未声明 secret 配置项：$key")
    }
    if (value.toByteArray(Charsets.UTF_8).size > MAX_SECRET_VALUE_BYTES) {
        invalid("secret 值过长（最多 $MAX_SECRET_VALUE_BYTES 字节）")
    }
}

// ---------------------------------------------------------------------------
// Plugin IDs, filenames, host patterns, semver (shared by model and host)
// ---------------------------------------------------------------------------

fun isPlainFilename(name: String): Boolean {
    if (name.isEmpty() || name == "." || name == ".." || name.startsWith(".") ||
        name.contains("..") || name.contains('/') || name.contains('\\') || name.contains(':') ||
        name.any { it.isISOControl() }
    ) return false
    return true
}

fun isHttpUrl(url: String): Boolean = try {
    val uri = java.net.URI(url)
    (uri.scheme == "http" || uri.scheme == "https") && !uri.host.isNullOrEmpty()
} catch (_: Exception) {
    false
}

fun isUiIdentifier(id: String): Boolean {
    if (id.length < 2 || id.length > 32) return false
    if (!(id[0] in 'a'..'z' || id[0] in '0'..'9')) return false
    return id.drop(1).all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '_' || it == '-' }
}

fun isPluginMethodName(name: String): Boolean =
    name.isNotEmpty() && name.length <= 64 &&
        name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' || it == '.' }

fun isCliCommandName(name: String): Boolean {
    if (name.isEmpty() || name.length > 32) return false
    if (!(name[0] in 'a'..'z' || name[0] in '0'..'9')) return false
    return name.all { it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }
}

/** Validate and normalize one `network_hosts` entry; returns null when invalid. */
fun validateHostPattern(raw: String): String? {
    val pattern = raw.trim().lowercase()
    if (pattern.isEmpty() || pattern.length > 253) return null
    val host = if (pattern.startsWith("*.")) {
        val suffix = pattern.substring(2)
        if (suffix.isEmpty()) return null
        suffix
    } else {
        if (pattern.contains('*')) return null
        pattern
    }
    if (host.any { it == ':' || it == '/' || it == '@' || it == ' ' }) return null
    if (!isValidHostName(host)) return null
    return pattern
}

fun hostPatternError(raw: String): String {
    val pattern = raw.trim().lowercase()
    if (pattern.isEmpty()) return "主机不能为空"
    if (pattern.length > 253) return "主机过长：$raw"
    if (pattern.contains('*') && !pattern.startsWith("*.")) return "通配符只允许出现在开头（*.example.com）：$raw"
    if (pattern == "*.") return "通配主机无效：$raw"
    val host = if (pattern.startsWith("*.")) pattern.substring(2) else pattern
    if (host.any { it == ':' || it == '/' || it == '@' || it == ' ' }) {
        return "主机不能包含协议、端口或路径：$raw"
    }
    return "$raw：${hostNameError(host)}"
}

private fun hostNameError(host: String): String {
    if (host.isEmpty()) return "主机为空"
    if (host.startsWith('.') || host.endsWith('.')) return "主机不能以点开头或结尾"
    for (label in host.split('.')) {
        if (label.isEmpty()) return "主机包含空标签"
        if (label.length > 63) return "主机标签过长"
        if (label.startsWith('-') || label.endsWith('-')) return "主机标签不能以连字符开头或结尾"
        if (!label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) {
            return "主机只能包含字母、数字、连字符和点"
        }
    }
    return "主机无效"
}

private fun isValidHostName(host: String): Boolean {
    if (host.isEmpty() || host.length > 253) return false
    if (host.startsWith('.') || host.endsWith('.')) return false
    return host.split('.').all { label ->
        label.isNotEmpty() && label.length <= 63 &&
            !label.startsWith('-') && !label.endsWith('-') &&
            label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
    }
}

/** Normalize a host value from a URL before matching (lowercase, strip IPv6 brackets/trailing dot). */
fun normalizeHost(host: String): String {
    var h = host.trim().lowercase()
    if (h.startsWith("[") && h.endsWith("]") && h.length > 2) h = h.substring(1, h.length - 1)
    while (h.endsWith(".")) h = h.dropLast(1)
    return h
}

/** Exact/wildcard host matching: `*.example.com` matches subdomains only, not the bare domain. */
fun hostMatches(host: String, pattern: String): Boolean {
    val h = normalizeHost(host)
    val p = pattern.trim().lowercase()
    return if (p.startsWith("*.")) {
        val suffix = p.substring(2)
        h.length > suffix.length + 1 && h.endsWith(suffix) &&
            h[h.length - suffix.length - 1] == '.'
    } else {
        h == p
    }
}

fun hostAllowed(host: String, patterns: List<String>): Boolean =
    patterns.any { hostMatches(host, it) }

/**
 * Effective network grant for a request host across all matching manifest
 * patterns: the most restrictive mode wins (deny > ask > allow). Returns null
 * when no declared pattern matches the host (host_not_allowed).
 */
fun effectiveNetworkGrant(
    patterns: List<String>,
    grants: PluginGrants,
    host: String,
): GrantMode? {
    val matching = patterns.filter { hostMatches(host, it) }
    if (matching.isEmpty()) return null
    var effective = GrantMode.ALLOW
    for (pattern in matching) {
        val mode = grants.network[pattern] ?: GrantMode.ALLOW
        if (mode.ordinal > effective.ordinal) effective = mode
    }
    return effective
}

/**
 * Manifest-aware merge/normalization of persisted grants: unknown network
 * patterns are dropped, undeclared file capabilities become fixed deny, and
 * network modes default to allow for declared hosts missing from the file.
 */
fun normalizePluginGrants(manifest: PluginManifest, grants: PluginGrants): PluginGrants {
    val network = LinkedHashMap<String, GrantMode>()
    for (pattern in manifest.permissions.networkHosts) {
        network[pattern] = grants.network[pattern] ?: GrantMode.ALLOW
    }
    return PluginGrants(
        network = network,
        fileRead = if (manifest.permissions.fileRead) normalizeFileGrant(grants.fileRead)
        else FileGrant(GrantMode.DENY, emptyList()),
        fileWrite = if (manifest.permissions.fileWrite) normalizeFileGrant(grants.fileWrite)
        else FileGrant(GrantMode.DENY, emptyList()),
    )
}

/** Defaults for a manifest (declared hosts allow; declared file caps ask; undeclared deny). */
fun defaultGrants(manifest: PluginManifest): PluginGrants = PluginGrants.defaultsForPermissions(
    networkHosts = manifest.permissions.networkHosts,
    fileReadDeclared = manifest.permissions.fileRead,
    fileWriteDeclared = manifest.permissions.fileWrite,
)

/** Canonicalize persisted CLI command names for conflict checks (valid names only). */
fun pluginCliCommandNames(manifest: PluginManifest): List<String> =
    manifest.cli?.commands?.map { it.name }?.distinct()?.sorted() ?: emptyList()

// ---------------------------------------------------------------------------
// Minimal semver (major.minor.patch[-pre][+build])
// ---------------------------------------------------------------------------

data class SemVer(
    val major: Long,
    val minor: Long,
    val patch: Long,
    val pre: List<String> = emptyList(),
)

fun parseSemVer(raw: String): SemVer? {
    val s = raw.trim()
    if (s.isEmpty() || s.length > 64 || s.any { it.isWhitespace() }) return null
    val plus = s.split('+', limit = 2)
    if (plus.size == 2 && !validIdentifiers(plus[1], allowNumericLeadingZeros = true)) return null
    val coreAndPre = plus[0].split('-', limit = 2)
    val pre = if (coreAndPre.size == 2) {
        val preStr = coreAndPre[1]
        if (!validIdentifiers(preStr, allowNumericLeadingZeros = false)) return null
        preStr.split('.')
    } else emptyList()
    val parts = coreAndPre[0].split('.')
    if (parts.size != 3) return null
    fun part(p: String): Long? {
        if (p.isEmpty() || !p.all { it in '0'..'9' }) return null
        if (p.length > 1 && p.startsWith('0')) return null
        return p.toLongOrNull()
    }
    val major = part(parts[0]) ?: return null
    val minor = part(parts[1]) ?: return null
    val patch = part(parts[2]) ?: return null
    return SemVer(major, minor, patch, pre)
}

private fun semVerError(raw: String): String? {
    val s = raw.trim()
    if (s.isEmpty() || s.length > 64) return "长度必须为 1-64 个字符"
    if (s.any { it.isWhitespace() }) return "不能包含空白字符"
    return "格式无效"
}

private fun validIdentifiers(part: String, allowNumericLeadingZeros: Boolean): Boolean {
    if (part.isEmpty()) return false
    for (id in part.split('.')) {
        if (id.isEmpty()) return false
        if (!id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }) return false
        if (!allowNumericLeadingZeros && id.all { it in '0'..'9' } && id.length > 1 && id.startsWith('0')) {
            return false
        }
    }
    return true
}

fun compareSemVer(a: SemVer, b: SemVer): Int {
    if (a.major != b.major) return a.major.compareTo(b.major)
    if (a.minor != b.minor) return a.minor.compareTo(b.minor)
    if (a.patch != b.patch) return a.patch.compareTo(b.patch)
    if (a.pre.isEmpty() && b.pre.isEmpty()) return 0
    if (a.pre.isEmpty()) return 1
    if (b.pre.isEmpty()) return -1
    for (i in 0 until minOf(a.pre.size, b.pre.size)) {
        val l = a.pre[i]
        val r = b.pre[i]
        val ln = l.toLongOrNull()
        val rn = r.toLongOrNull()
        val ord = when {
            ln != null && rn != null -> ln.compareTo(rn)
            ln != null -> -1
            rn != null -> 1
            else -> l.compareTo(r)
        }
        if (ord != 0) return ord
    }
    return a.pre.size.compareTo(b.pre.size)
}

/** Cross-plugin CLI command conflict check: returns sorted conflicting names. */
fun cliCommandConflicts(existing: Map<String, List<String>>, newPluginId: String, newCommands: List<String>): List<String> {
    val conflicts = ArrayList<String>()
    for (name in newCommands) {
        for ((id, names) in existing) {
            if (id != newPluginId && names.contains(name)) {
                if (!conflicts.contains(name)) conflicts.add(name)
            }
        }
    }
    return conflicts.sorted()
}
