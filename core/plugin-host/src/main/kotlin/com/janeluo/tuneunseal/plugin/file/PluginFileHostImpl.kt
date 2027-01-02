package com.janeluo.tuneunseal.plugin.file

import com.janeluo.tuneunseal.model.FileGrant
import com.janeluo.tuneunseal.model.GrantMode
import com.janeluo.tuneunseal.model.PluginGrants
import com.janeluo.tuneunseal.model.PluginManifest
import com.janeluo.tuneunseal.plugin.audit.PluginAuditLog
import com.janeluo.tuneunseal.plugin.host.PermissionPrompter
import com.janeluo.tuneunseal.plugin.host.PermissionRequest
import com.janeluo.tuneunseal.plugin.host.PluginEnvelopes
import com.janeluo.tuneunseal.plugin.runtime.PluginFileHost
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Host `file_request` implementation using the D-FILE mapping:
 *
 * Each granted directory becomes an independent virtual root at
 * `/grants/<index>/<relative path>`, where `<index>` is the directory's
 * position in the persisted grant list (0-based). Plugins can never address
 * paths outside these roots; `..`, `.`, empty segments and control characters
 * are rejected before any I/O, and [PluginDocumentIo] implementations block
 * symlink escapes.
 */
class PluginFileHostImpl(
    private val pluginId: String,
    private val manifest: PluginManifest,
    private val grantsLoader: () -> PluginGrants,
    private val prompter: PermissionPrompter,
    private val audit: PluginAuditLog,
    private val ioProvider: PluginDocumentIoProvider,
    private val maxFileBytes: Int = MAX_FILE_BYTES,
) : PluginFileHost {

    override fun request(requestJson: String): String {
        var op: String? = null
        var path = ""
        fun eventName(): String = when (op) {
            "read" -> "file_read"
            "write" -> "file_write"
            "list" -> "file_list"
            else -> "file_read"
        }
        fun fail(code: String, message: String, decision: String = "deny"): String {
            audit.append(pluginId, eventName(), path.take(MAX_AUDIT_PATH), decision, code)
            return PluginEnvelopes.error(code, message)
        }
        val obj = try {
            Json.parseToJsonElement(requestJson) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return fail("invalid_request", "file_request 请求必须是 JSON 对象")
        op = (obj["op"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val pathEl = (obj["path"] as? JsonPrimitive)?.takeIf { it.isString }
        path = pathEl?.content ?: ""
        if (op !in setOf("read", "write", "list")) {
            return fail("invalid_request", "file_request.op 无效（仅支持 read、write、list）")
        }
        if (path.isEmpty() || path.length > 1024) {
            return fail("invalid_request", "file_request.path 无效（需为 1-1024 字符的绝对虚拟路径）")
        }
        if (path.any { it.isISOControl() || it == '\u0000' }) {
            return fail("invalid_request", "file_request.path 不能包含控制字符或空字符")
        }
        if (path.contains('\\')) {
            return fail("invalid_request", "file_request.path 不能包含反斜杠")
        }
        if (!path.startsWith("/")) {
            return fail("invalid_request", "file_request.path 必须是绝对虚拟路径（/grants/<index>/...）")
        }
        val segments = path.split('/').drop(1)
        if (segments.isEmpty() || segments.any { it.isEmpty() || it == "." || it == ".." }) {
            return fail("path_not_allowed", "路径包含非法分段（不允许空分段、. 或 ..）")
        }
        if (segments[0] != "grants" || segments.size < 2) {
            return fail("path_not_allowed", "路径不在已授权目录内（格式：/grants/<index>/...）")
        }
        val rootIndex = segments[1].toIntOrNull()
        if (rootIndex == null || rootIndex < 0) {
            return fail("path_not_allowed", "虚拟根编号无效：${segments[1]}")
        }
        val rel = segments.drop(2)

        val isWrite = op == "write"
        val declared = if (isWrite) manifest.permissions.fileWrite else manifest.permissions.fileRead
        if (!declared) {
            return fail(
                "permission_denied",
                "插件 $pluginId 未在清单中声明 ${if (isWrite) "file_write" else "file_read"} 权限",
            )
        }
        val grants = grantsLoader()
        val grant: FileGrant = if (isWrite) grants.fileWrite else grants.fileRead
        var decision = "allow"
        if (grant.mode == GrantMode.DENY) {
            return fail("permission_denied", "插件 $pluginId 的文件${if (isWrite) "写入" else "读取"}权限已被拒绝")
        }
        // Both allow and ask resolve the virtual root through the persisted directory list.
        if (grant.directories.isEmpty()) {
            return fail(
                "path_not_allowed",
                "尚未授予任何目录，请在“设置 → 插件管理”中添加授权目录（虚拟根 /grants/<index> 对应第 index 个授权目录）",
            )
        }
        if (rootIndex >= grant.directories.size) {
            return fail("path_not_allowed", "路径不在已授权目录内（虚拟根 /grants/$rootIndex 未授权）")
        }
        if (grant.mode == GrantMode.ASK) {
            if (!prompter.isAvailable()) {
                return fail(
                    "permission_required",
                    "插件 $pluginId 请求${if (isWrite) "写入" else "读取"} $path，需要在“设置 → 插件管理”中授权或每次确认",
                )
            }
            val request = if (isWrite) PermissionRequest.FileWrite(pluginId, path)
            else PermissionRequest.FileRead(pluginId, path)
            if (!prompter.confirm(request)) {
                return fail("permission_denied", "用户拒绝了插件 $pluginId 的文件访问请求")
            }
            decision = "ask_allowed"
        }
        val rootDir = grant.directories[rootIndex]
        val io = ioProvider.open(rootDir)
            ?: return fail("path_not_allowed", "授权目录不可访问（虚拟根 /grants/$rootIndex）", decision)
        return try {
            when (op) {
                "read" -> {
                    val bytes = io.read(rel, maxFileBytes)
                    audit.append(pluginId, "file_read", path.take(MAX_AUDIT_PATH), decision, "ok size=${bytes.size}")
                    PluginEnvelopes.success(
                        buildJsonObject {
                            put("content_base64", Base64.getEncoder().encodeToString(bytes))
                            put("size", bytes.size)
                        },
                    )
                }
                "write" -> {
                    val content = (obj["content_base64"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        ?: run {
                            audit.append(pluginId, "file_write", path.take(MAX_AUDIT_PATH), decision, "invalid_request")
                            return PluginEnvelopes.error("invalid_request", "file_request.content_base64 必须是 Base64 字符串")
                        }
                    val bytes = try {
                        Base64.getDecoder().decode(content)
                    } catch (_: Exception) {
                        audit.append(pluginId, "file_write", path.take(MAX_AUDIT_PATH), decision, "invalid_request")
                        return PluginEnvelopes.error("invalid_request", "file_request.content_base64 不是有效的 Base64")
                    }
                    if (bytes.size > maxFileBytes) {
                        audit.append(pluginId, "file_write", path.take(MAX_AUDIT_PATH), decision, "file_too_large")
                        return PluginEnvelopes.error(
                            "file_too_large",
                            "写入内容超过大小上限（${maxFileBytes / (1024 * 1024)} MB）",
                        )
                    }
                    io.write(rel, bytes)
                    audit.append(pluginId, "file_write", path.take(MAX_AUDIT_PATH), decision, "ok size=${bytes.size}")
                    PluginEnvelopes.success(buildJsonObject { put("size", bytes.size) })
                }
                "list" -> {
                    val entries = io.list(rel, MAX_LIST_ENTRIES)
                    audit.append(pluginId, "file_list", path.take(MAX_AUDIT_PATH), decision, "ok entries=${entries.size}")
                    PluginEnvelopes.success(
                        buildJsonObject {
                            put(
                                "entries",
                                buildJsonArray {
                                    for (entry in entries) {
                                        add(
                                            buildJsonObject {
                                                put("name", entry.name)
                                                put("kind", entry.kind.wire)
                                                put("size", entry.size)
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                }
                else -> PluginEnvelopes.error("invalid_request", "file_request.op 无效")
            }
        } catch (e: DocumentIoException) {
            audit.append(pluginId, eventName(), path.take(MAX_AUDIT_PATH), decision, e.code)
            PluginEnvelopes.error(e.code, e.message ?: e.code)
        } catch (e: Exception) {
            audit.append(pluginId, eventName(), path.take(MAX_AUDIT_PATH), decision, "io_error")
            PluginEnvelopes.error("io_error", "文件操作失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    companion object {
        const val MAX_FILE_BYTES = 16 * 1024 * 1024
        const val MAX_LIST_ENTRIES = 500
        private const val MAX_AUDIT_PATH = 1024
    }
}
