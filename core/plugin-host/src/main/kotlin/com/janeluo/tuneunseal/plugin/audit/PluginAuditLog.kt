package com.janeluo.tuneunseal.plugin.audit

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** UI-facing alias for one audit record. */
typealias PluginAuditEntryView = AuditEntry

/** One JSON Lines audit record (`plugin-audit.log`). */
data class AuditEntry(
    val tsMs: Long,
    val pluginId: String,
    val event: String,
    val target: String,
    val decision: String,
    val detail: String? = null,
)

/**
 * Append-only JSON Lines audit log at `<dataDir>/plugin-audit.log`.
 *
 * - each line is `{ts_ms, plugin_id, event, target, decision, detail?}`;
 * - rotates to `plugin-audit.log.1` when the active file would exceed 2 MiB
 *   (one backup kept);
 * - readers skip corrupt lines;
 * - callers must never pass secret plaintext, request bodies or file content
 *   in [AuditEntry.target]/[AuditEntry.detail] (values are trimmed/escaped).
 */
class PluginAuditLog(
    dataDir: File,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val maxBytes: Long = MAX_AUDIT_BYTES,
) {
    private val file = File(dataDir.absoluteFile, AUDIT_FILE_NAME)
    private val rotated = File(dataDir.absoluteFile, "$AUDIT_FILE_NAME.1")
    private val lock = lockFor(dataDir.absoluteFile)

    fun append(pluginId: String, event: String, target: String, decision: String, detail: String? = null): AuditEntry {
        val entry = AuditEntry(
            tsMs = nowMs(),
            pluginId = pluginId,
            event = event,
            target = sanitize(target),
            decision = decision,
            detail = detail?.let { sanitize(it) },
        )
        val line = encode(entry) + "\n"
        val bytes = line.toByteArray(StandardCharsets.UTF_8)
        synchronized(lock) {
            try {
                file.parentFile?.mkdirs()
                if (file.exists() && file.length() + bytes.size > maxBytes) rotateLocked()
                FileOutputStream(file, true).use { out ->
                    out.write(bytes)
                    out.flush()
                }
            } catch (_: Exception) {
                // Audit failures must not crash plugin calls; the log is best-effort.
            }
        }
        return entry
    }

    private fun rotateLocked() {
        if (rotated.exists()) rotated.delete()
        if (file.exists()) file.renameTo(rotated)
    }

    /** Read up to [limit] most recent valid entries, oldest first. */
    fun recent(limit: Int = 100): List<AuditEntry> {
        if (limit <= 0) return emptyList()
        val entries = ArrayList<AuditEntry>()
        synchronized(lock) {
            for (f in listOf(rotated, file)) {
                if (!f.isFile) continue
                try {
                    f.forEachLine { raw ->
                        decodeLine(raw)?.let { entries.add(it) }
                    }
                } catch (_: Exception) {
                    // Unreadable log file: skip.
                }
            }
        }
        return if (entries.size <= limit) entries else entries.subList(entries.size - limit, entries.size)
    }

    fun clear() {
        synchronized(lock) {
            file.delete()
            rotated.delete()
        }
    }

    private fun encode(entry: AuditEntry): String {
        val obj = buildJsonObject {
            put("ts_ms", entry.tsMs)
            put("plugin_id", entry.pluginId)
            put("event", entry.event)
            put("target", entry.target)
            put("decision", entry.decision)
            entry.detail?.let { put("detail", it) }
        }
        return Json.encodeToString(JsonElement.serializer(), obj)
    }

    private fun decodeLine(raw: String): AuditEntry? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return try {
            val obj = Json.parseToJsonElement(text) as? JsonObject ?: return null
            val ts = (obj["ts_ms"] as? JsonPrimitive)?.longOrNull ?: return null
            fun str(name: String): String? = (obj[name] as? JsonPrimitive)?.contentOrNull
            val pluginId = str("plugin_id") ?: return null
            val event = str("event") ?: return null
            val target = str("target") ?: return null
            val decision = str("decision") ?: return null
            AuditEntry(ts, pluginId, event, target, decision, str("detail"))
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitize(raw: String): String {
        val cleaned = raw.replace('\n', ' ').replace('\r', ' ').trim()
        return if (cleaned.length <= MAX_FIELD_CHARS) cleaned else cleaned.substring(0, MAX_FIELD_CHARS)
    }

    companion object {
        const val AUDIT_FILE_NAME = "plugin-audit.log"
        const val MAX_AUDIT_BYTES: Long = 2L * 1024L * 1024L
        private const val MAX_FIELD_CHARS = 512

        private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()
        private fun lockFor(dir: File): Any = locks.computeIfAbsent(dir.absolutePath) { Any() }
    }
}
