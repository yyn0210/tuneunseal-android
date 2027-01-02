package com.janeluo.tuneunseal.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** CLI limits (desktop `plugins/cli.rs` parity, used by the debug-only runner). */
object PluginCliLimits {
    const val MAX_CLI_COMMANDS = MAX_PLUGIN_CLI_COMMANDS
    const val MAX_CLI_ARGS = 64
    const val MAX_CLI_ARG_BYTES = 16 * 1024
    const val MAX_CLI_STDIN_BYTES = 1024 * 1024
    const val MAX_CLI_STDOUT_BYTES = 4 * 1024 * 1024
    const val MAX_CLI_STDERR_BYTES = 1024 * 1024
}

data class PluginCliOutput(
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
)

/** Validate CLI arguments forwarded to a plugin command. */
fun validateCliArgs(args: List<String>) {
    if (args.size > PluginCliLimits.MAX_CLI_ARGS) {
        throw CoreError.InvalidInput("参数过多（最多 ${PluginCliLimits.MAX_CLI_ARGS} 个）")
    }
    for (arg in args) {
        if (arg.toByteArray(Charsets.UTF_8).size > PluginCliLimits.MAX_CLI_ARG_BYTES) {
            throw CoreError.InvalidInput("单个参数过长（上限 ${PluginCliLimits.MAX_CLI_ARG_BYTES} 字节）")
        }
        if (arg.contains('\u0000')) throw CoreError.InvalidInput("参数不能包含空字符")
    }
}

/** Build `{"args":[...],"stdin":"...","non_interactive":true}` for a plugin CLI method. */
fun buildCliParams(args: List<String>, stdin: String = "", nonInteractive: Boolean = true): JsonObject {
    validateCliArgs(args)
    if (stdin.toByteArray(Charsets.UTF_8).size > PluginCliLimits.MAX_CLI_STDIN_BYTES) {
        throw CoreError.InvalidInput("标准输入超过大小上限（${PluginCliLimits.MAX_CLI_STDIN_BYTES} 字节）")
    }
    return buildJsonObject {
        put("args", buildJsonArray { args.forEach { add(JsonPrimitive(it)) } })
        put("stdin", stdin)
        put("non_interactive", nonInteractive)
    }
}

/** Parse the `data` payload returned by a plugin CLI method. */
fun parseCliOutput(data: JsonElement): PluginCliOutput {
    val (stdout, stderr, exitCode) = when (data) {
        is JsonPrimitive -> {
            if (!data.isString) {
                throw CoreError.InvalidInput("插件 CLI 返回值必须是字符串或包含 stdout/stderr/exit_code 的对象")
            }
            Triple(data.content, "", 0)
        }
        is JsonObject -> {
            fun str(name: String): String {
                val el = data[name] ?: return ""
                if (el is JsonPrimitive && el.content == "null" && !el.isString) return ""
                val p = el as? JsonPrimitive
                if (p == null || !p.isString) {
                    throw CoreError.InvalidInput("CLI 输出的 $name 必须是字符串")
                }
                return p.content
            }
            val out = str("stdout")
            val err = str("stderr")
            val codeEl = data["exit_code"]
            val code = when {
                codeEl == null -> 0
                codeEl is JsonPrimitive && !codeEl.isString && codeEl.content == "null" -> 0
                else -> {
                    val p = codeEl as? JsonPrimitive
                    val n = if (p != null && !p.isString) p.intOrNull else null
                    if (n == null || n !in 0..255) {
                        throw CoreError.InvalidInput("CLI 输出的 exit_code 必须是 0-255 的整数")
                    }
                    n
                }
            }
            Triple(out, err, code)
        }
        else -> throw CoreError.InvalidInput("插件 CLI 返回值必须是字符串或包含 stdout/stderr/exit_code 的对象")
    }
    if (stdout.toByteArray(Charsets.UTF_8).size > PluginCliLimits.MAX_CLI_STDOUT_BYTES) {
        throw CoreError.InvalidInput("CLI 输出 stdout 过大（上限 ${PluginCliLimits.MAX_CLI_STDOUT_BYTES} 字节）")
    }
    if (stderr.toByteArray(Charsets.UTF_8).size > PluginCliLimits.MAX_CLI_STDERR_BYTES) {
        throw CoreError.InvalidInput("CLI 输出 stderr 过大（上限 ${PluginCliLimits.MAX_CLI_STDERR_BYTES} 字节）")
    }
    return PluginCliOutput(stdout, stderr, exitCode)
}

/** Resolve a declared CLI command across manifests (null when none matches). */
fun resolvePluginCliCommand(
    manifests: List<Pair<PluginManifest, Boolean>>,
    name: String,
): Pair<PluginManifest, PluginCliCommand>? {
    val target = name.trim().lowercase()
    var found: Pair<PluginManifest, PluginCliCommand>? = null
    for ((manifest, enabled) in manifests) {
        if (!enabled || !manifest.hasCapability(CAPABILITY_CLI)) continue
        val command = manifest.cli?.commands?.firstOrNull { it.name == target } ?: continue
        if (found != null && found.first.id != manifest.id) {
            throw CoreError.InvalidInput(
                "CLI 命令名冲突：$target 同时被插件 ${found.first.id} 与 ${manifest.id} 声明，请在插件管理中停用其中一个",
            )
        }
        found = manifest to command
    }
    return found
}

/** Visible (non-hidden) CLI commands of enabled plugins, sorted by command name. */
fun visiblePluginCliCommands(manifests: List<Pair<PluginManifest, Boolean>>): List<Pair<PluginManifest, PluginCliCommand>> {
    val out = ArrayList<Pair<PluginManifest, PluginCliCommand>>()
    for ((manifest, enabled) in manifests) {
        if (!enabled || !manifest.hasCapability(CAPABILITY_CLI)) continue
        manifest.cli?.commands?.filterNot { it.hidden }?.forEach { out.add(manifest to it) }
    }
    return out.sortedWith(compareBy({ it.second.name }, { it.first.id }))
}
