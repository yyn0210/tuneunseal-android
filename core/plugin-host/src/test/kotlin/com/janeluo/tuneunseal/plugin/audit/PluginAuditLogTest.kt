package com.janeluo.tuneunseal.plugin.audit

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** PH-11: JSONL audit log append, rotation, corrupt-line skip and sanitization. */
class PluginAuditLogTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun appendAndReadRecentOldestFirst() {
        var now = 1000L
        val log = PluginAuditLog(tmp.root, nowMs = { now })
        log.append("sample.plugin", "install", "sample.plugin@1.0.0", "ok", "overwrite=false")
        now = 2000L
        log.append("sample.plugin", "http", "https://example.invalid/path", "allow", "status=200")
        now = 3000L
        log.append("sample.plugin", "grants", "sample.plugin", "ok", null)

        val entries = log.recent(10)
        assertEquals(3, entries.size)
        assertEquals(listOf(1000L, 2000L, 3000L), entries.map { it.tsMs })
        assertEquals("install", entries[0].event)
        assertNull(entries[2].detail)
        assertEquals("status=200", entries[1].detail)

        val limited = log.recent(2)
        assertEquals(listOf(2000L, 3000L), limited.map { it.tsMs })
        assertTrue(log.recent(0).isEmpty())
        assertTrue(log.recent(-5).isEmpty())
    }

    @Test
    fun writesExpectedJsonLinesFormat() {
        val log = PluginAuditLog(tmp.root, nowMs = { 42L })
        log.append("sample.plugin", "file_read", "/grants/0/a.txt", "allow", "ok size=3")
        val line = File(tmp.root, "plugin-audit.log").readText().trim()
        assertTrue(line.startsWith("{"))
        assertTrue(line.contains("\"ts_ms\":42"))
        assertTrue(line.contains("\"plugin_id\":\"sample.plugin\""))
        assertTrue(line.contains("\"event\":\"file_read\""))
        assertTrue(line.contains("\"target\":\"/grants/0/a.txt\""))
        assertTrue(line.contains("\"decision\":\"allow\""))
        assertTrue(line.contains("\"detail\":\"ok size=3\""))
    }

    @Test
    fun rotatesAtMaxBytesKeepingOneBackup() {
        val log = PluginAuditLog(tmp.root, nowMs = { 7L }, maxBytes = 200L)
        for (i in 0 until 12) {
            log.append("sample.plugin", "http", "https://example.invalid/$i", "allow", "n=$i")
        }
        val active = File(tmp.root, "plugin-audit.log")
        val rotated = File(tmp.root, "plugin-audit.log.1")
        assertTrue(active.isFile)
        assertTrue(rotated.isFile)
        assertTrue(active.length() <= 200L)
        val entries = log.recent(100)
        assertTrue(entries.isNotEmpty())
        // The newest entry is always present; order is oldest-to-newest across rotated + active.
        assertEquals("https://example.invalid/11", entries.last().target)
        val timestamps = entries.map { it.tsMs }
        assertTrue(timestamps.all { it == 7L })
    }

    @Test
    fun skipsCorruptLinesAndBlankLines() {
        val log = PluginAuditLog(tmp.root, nowMs = { 5L })
        log.append("sample.plugin", "install", "a", "ok", null)
        val file = File(tmp.root, "plugin-audit.log")
        file.appendText("not-json\n\n{\"ts_ms\":\"bad\"}\n{\"ts_ms\":1,\"plugin_id\":\"sample.plugin\",\"event\":\"http\"}\n")
        log.append("sample.plugin", "uninstall", "b", "ok", null)
        val entries = log.recent(10)
        assertEquals(listOf("install", "uninstall"), entries.map { it.event })
    }

    @Test
    fun sanitizesTargetAndDetailToSingleLineBoundedText() {
        val log = PluginAuditLog(tmp.root, nowMs = { 1L })
        val longTarget = "x".repeat(500)
        log.append("sample.plugin", "file_read", "$longTarget\nnext", "deny", "line1\r\nline2")
        val entry = log.recent(1).single()
        assertFalse(entry.target.contains('\n'))
        assertFalse(entry.detail!!.contains('\n'))
        assertFalse(entry.detail!!.contains('\r'))
        assertTrue(entry.target.length <= 512)
        assertTrue(entry.detail!!.length <= 512)
        // On-disk JSONL still has exactly one line per entry.
        assertEquals(1, File(tmp.root, "plugin-audit.log").readLines().size)
    }

    @Test
    fun clearRemovesActiveAndRotated() {
        val log = PluginAuditLog(tmp.root, nowMs = { 1L })
        log.append("sample.plugin", "install", "a", "ok", null)
        File(tmp.root, "plugin-audit.log.1").writeText("old")
        log.clear()
        assertFalse(File(tmp.root, "plugin-audit.log").exists())
        assertFalse(File(tmp.root, "plugin-audit.log.1").exists())
        assertTrue(log.recent().isEmpty())
    }
}
