package com.janeluo.tuneunseal.plugin.file

import com.janeluo.tuneunseal.model.FileGrant
import com.janeluo.tuneunseal.model.GrantMode
import com.janeluo.tuneunseal.model.PLUGIN_SCHEMA
import com.janeluo.tuneunseal.model.PluginGrants
import com.janeluo.tuneunseal.model.PluginManifest
import com.janeluo.tuneunseal.model.parsePluginManifest
import com.janeluo.tuneunseal.plugin.audit.PluginAuditLog
import com.janeluo.tuneunseal.plugin.host.PermissionPrompter
import com.janeluo.tuneunseal.plugin.host.PermissionRequest
import com.janeluo.tuneunseal.plugin.host.PluginEnvelopes
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** PH-09: `file_request` virtual roots (D-FILE), traversal/symlink guards, ask/deny, limits and audit. */
class PluginFileHostTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun manifest(fileRead: Boolean = true, fileWrite: Boolean = true): PluginManifest =
        parsePluginManifest(
            """{"schema":"$PLUGIN_SCHEMA","id":"sample.plugin","name":"Sample","version":"1.0.0","api_version":2,"min_app_version":"0.4.0","capabilities":[],"permissions":{"file_read":$fileRead,"file_write":$fileWrite}}""",
        )

    private fun b64(s: String): String = Base64.getEncoder().encodeToString(s.toByteArray())

    private fun errorOf(envelope: String): Pair<String, String> {
        val obj = Json.parseToJsonElement(envelope) as JsonObject
        assertEquals(false, (obj["ok"] as JsonPrimitive).content.toBoolean())
        val err = obj["error"] as JsonObject
        return (err["code"] as JsonPrimitive).content to (err["message"] as JsonPrimitive).content
    }

    private fun dataOf(envelope: String): JsonObject {
        val obj = Json.parseToJsonElement(envelope) as JsonObject
        assertEquals(true, (obj["ok"] as JsonPrimitive).content.toBoolean())
        return obj["data"] as JsonObject
    }

    private class Env(
        val rootA: File,
        val rootB: File,
        val provider: MapDocumentIoProvider,
        val audit: PluginAuditLog,
        val manifest: PluginManifest,
    ) {
        var grants = PluginGrants(
            fileRead = FileGrant(GrantMode.ALLOW, listOf("grant://a", "grant://b")),
            fileWrite = FileGrant(GrantMode.ALLOW, listOf("grant://a", "grant://b")),
        )
        var prompter: PermissionPrompter = PermissionPrompter.NON_INTERACTIVE
        var maxFileBytes: Int = 16 * 1024 * 1024

        fun host(): PluginFileHostImpl = PluginFileHostImpl(
            pluginId = manifest.id,
            manifest = manifest,
            grantsLoader = { grants },
            prompter = prompter,
            audit = audit,
            ioProvider = provider,
            maxFileBytes = maxFileBytes,
        )
    }

    private fun env(fileRead: Boolean = true, fileWrite: Boolean = true): Env {
        val rootA = tmp.newFolder()
        val rootB = tmp.newFolder()
        val provider = MapDocumentIoProvider()
        provider.register("grant://a", FileDocumentIo(rootA))
        provider.register("grant://b", FileDocumentIo(rootB))
        return Env(rootA, rootB, provider, PluginAuditLog(tmp.root), manifest(fileRead, fileWrite))
    }

    @Test
    fun writesReadsAndListsThroughIndependentVirtualRoots() {
        val e = env()
        val h = e.host()
        val write = dataOf(h.request("""{"op":"write","path":"/grants/0/sub/note.txt","content_base64":"${b64("hello")}"}"""))
        assertEquals("5", (write["size"] as JsonPrimitive).content)
        assertEquals("hello", File(e.rootA, "sub/note.txt").readText())
        assertFalse(File(e.rootB, "sub/note.txt").exists())

        val read = dataOf(h.request("""{"op":"read","path":"/grants/0/sub/note.txt"}"""))
        assertEquals("hello", String(Base64.getDecoder().decode((read["content_base64"] as JsonPrimitive).content)))
        assertEquals("5", (read["size"] as JsonPrimitive).content)

        val writeB = dataOf(h.request("""{"op":"write","path":"/grants/1/b.txt","content_base64":"${b64("bbb")}"}"""))
        assertEquals("3", (writeB["size"] as JsonPrimitive).content)
        assertEquals("bbb", File(e.rootB, "b.txt").readText())

        val listRoot = dataOf(h.request("""{"op":"list","path":"/grants/0"}"""))
        val rootEntries = listRoot["entries"] as JsonArray
        assertEquals(1, rootEntries.size)
        assertEquals("sub", ((rootEntries[0] as JsonObject)["name"] as JsonPrimitive).content)
        assertEquals("dir", ((rootEntries[0] as JsonObject)["kind"] as JsonPrimitive).content)

        val listSub = dataOf(h.request("""{"op":"list","path":"/grants/0/sub"}"""))
        val entries = listSub["entries"] as JsonArray
        assertEquals(1, entries.size)
        assertEquals("note.txt", ((entries[0] as JsonObject)["name"] as JsonPrimitive).content)
        assertEquals("file", ((entries[0] as JsonObject)["kind"] as JsonPrimitive).content)
        assertEquals("5", ((entries[0] as JsonObject)["size"] as JsonPrimitive).content)

        val audit = e.audit.recent(20)
        assertEquals(listOf("file_write", "file_read", "file_write", "file_list", "file_list"), audit.map { it.event })
        assertTrue(audit.all { it.decision == "allow" })
        assertEquals("/grants/0/sub/note.txt", audit.first().target)
        // Audit never contains file content or base64 payload.
        assertFalse(audit.any { (it.detail ?: "").contains("aGVsbG8") || it.target.contains("aGVsbG8") })
    }

    @Test
    fun rejectsTraversalEscapeMalformedPathsAndUnmappedRoots() {
        val e = env()
        val h = e.host()
        File(e.rootA, "safe.txt").writeText("safe")
        val outside = tmp.newFolder("outside")
        File(outside, "secret.txt").writeText("secret")

        val cases = listOf(
            """{"op":"read","path":"/grants/0/../outside/secret.txt"}""" to "path_not_allowed",
            """{"op":"read","path":"/grants/0/sub/../safe.txt"}""" to "path_not_allowed",
            """{"op":"read","path":"/grants/0/./safe.txt"}""" to "path_not_allowed",
            """{"op":"read","path":"/grants/0//safe.txt"}""" to "path_not_allowed",
            """{"op":"read","path":"/grants/2/safe.txt"}""" to "path_not_allowed",
            """{"op":"read","path":"/grants/-1/safe.txt"}""" to "path_not_allowed",
            """{"op":"read","path":"/grants/x/safe.txt"}""" to "path_not_allowed",
            """{"op":"read","path":"/other/0/safe.txt"}""" to "path_not_allowed",
            """{"op":"read","path":"grants/0/safe.txt"}""" to "invalid_request",
            """{"op":"read","path":"/grants/0\\safe.txt"}""" to "invalid_request",
            """{"op":"read","path":"/storage/emulated/0/safe.txt"}""" to "path_not_allowed",
            """{"op":"read","path":"/grants/0/bad\u0000name"}""" to "invalid_request",
            """{"op":"read","path":"/${"a".repeat(1025)}"}""" to "invalid_request",
            """{"op":"delete","path":"/grants/0/safe.txt"}""" to "invalid_request",
            """{"op":"read","path":""}""" to "invalid_request",
            """not-json""" to "invalid_request",
        )
        for ((req, expected) in cases) {
            val (code, _) = errorOf(h.request(req))
            assertEquals("request=$req", expected, code)
        }
        // Reading a directory is rejected; writing the root itself is rejected.
        assertEquals("invalid_request", errorOf(h.request("""{"op":"read","path":"/grants/0"}""")).first)
        assertEquals("path_not_allowed", errorOf(h.request("""{"op":"write","path":"/grants/0","content_base64":"${b64("x")}"}""")).first)
        // Unmapped root (provider returns null) is rejected and audited.
        e.provider.register("grant://a", FileDocumentIo(tmp.root))
        val env2 = env()
        env2.grants = PluginGrants(
            fileRead = FileGrant(GrantMode.ALLOW, listOf("grant://missing")),
            fileWrite = FileGrant(GrantMode.ALLOW, listOf("grant://missing")),
        )
        assertEquals("path_not_allowed", errorOf(env2.host().request("""{"op":"read","path":"/grants/0/a.txt"}""")).first)
        // All denials are audited.
        assertTrue(e.audit.recent(100).any { it.decision == "deny" })
    }

    @Test
    fun blocksSymlinkEscapesOnReadListAndWrite() {
        val e = env()
        val outside = tmp.newFolder("outside-link")
        File(outside, "secret.txt").writeText("secret")
        val dirLink = File(e.rootA, "escape")
        Files.createSymbolicLink(dirLink.toPath(), outside.toPath())
        val fileLink = File(e.rootA, "leaf.txt")
        Files.createSymbolicLink(fileLink.toPath(), File(outside, "secret.txt").toPath())
        val h = e.host()

        assertEquals("path_not_allowed", errorOf(h.request("""{"op":"read","path":"/grants/0/escape/secret.txt"}""")).first)
        assertEquals("path_not_allowed", errorOf(h.request("""{"op":"list","path":"/grants/0/escape"}""")).first)
        assertEquals("path_not_allowed", errorOf(h.request("""{"op":"write","path":"/grants/0/escape/new.txt","content_base64":"${b64("x")}"}""")).first)
        assertEquals("path_not_allowed", errorOf(h.request("""{"op":"read","path":"/grants/0/leaf.txt"}""")).first)
        assertEquals("path_not_allowed", errorOf(h.request("""{"op":"write","path":"/grants/0/leaf.txt","content_base64":"${b64("x")}"}""")).first)
        assertEquals("secret", File(outside, "secret.txt").readText())
        assertFalse(File(outside, "new.txt").exists())

        // Listing the root still reports the symlink itself without following it.
        val data = dataOf(h.request("""{"op":"list","path":"/grants/0"}"""))
        val entries = data["entries"] as JsonArray
        val kinds = entries.map { ((it as JsonObject)["name"] as JsonPrimitive).content to ((it as JsonObject)["kind"] as JsonPrimitive).content }.toMap()
        assertEquals("symlink", kinds["escape"])
        assertEquals("symlink", kinds["leaf.txt"])
    }

    @Test
    fun enforcesDeclaredCapabilitiesDenyGrantsAndUnconfiguredDirectories() {
        val e = env(fileRead = true, fileWrite = false)
        File(e.rootA, "a.txt").writeText("hello")
        val h = e.host()
        // file_write is not declared in the manifest.
        assertEquals("permission_denied", errorOf(h.request("""{"op":"write","path":"/grants/0/a.txt","content_base64":"${b64("x")}"}""")).first)

        // Initial state: file_read ALLOW with grant://a configured can read the file.
        assertEquals("hello", File(e.rootA, "a.txt").readText())
        val initial = dataOf(h.request("""{"op":"read","path":"/grants/0/a.txt"}"""))
        assertEquals("hello", String(Base64.getDecoder().decode((initial["content_base64"] as JsonPrimitive).content)))

        // Explicit DENY grant rejects the read.
        e.grants = e.grants.copy(fileRead = FileGrant(GrantMode.DENY, listOf("grant://a")))
        assertEquals("permission_denied", errorOf(h.request("""{"op":"read","path":"/grants/0/a.txt"}""")).first)

        // ALLOW with no configured directories maps no virtual root.
        e.grants = e.grants.copy(fileRead = FileGrant(GrantMode.ALLOW, emptyList()))
        val (code, msg) = errorOf(h.request("""{"op":"read","path":"/grants/0/a.txt"}"""))
        assertEquals("path_not_allowed", code)
        assertTrue(msg.contains("插件管理"))
    }

    @Test
    fun askModeRequiresForegroundPromptAndAuditsDecision() {
        val e = env()
        File(e.rootA, "a.txt").writeText("abc")
        e.grants = e.grants.copy(fileRead = FileGrant(GrantMode.ASK, listOf("grant://a")))
        val h = e.host()

        // Background / non-interactive: permission_required with deny audit.
        val (code, msg) = errorOf(h.request("""{"op":"read","path":"/grants/0/a.txt"}"""))
        assertEquals("permission_required", code)
        assertTrue(msg.contains("插件管理"))
        val deniedAudit = e.audit.recent(1).single()
        assertEquals("file_read", deniedAudit.event)
        assertEquals("deny", deniedAudit.decision)
        assertEquals("permission_required", deniedAudit.detail)

        // Foreground allow -> ask_allowed audit and data returned.
        var request: PermissionRequest? = null
        e.prompter = object : PermissionPrompter {
            override fun isAvailable(): Boolean = true
            override fun confirm(request2: PermissionRequest): Boolean {
                request = request2
                return true
            }
        }
        val data = dataOf(e.host().request("""{"op":"read","path":"/grants/0/a.txt"}"""))
        assertEquals("abc", String(Base64.getDecoder().decode((data["content_base64"] as JsonPrimitive).content)))
        assertEquals(PermissionRequest.FileRead("sample.plugin", "/grants/0/a.txt"), request)
        val allowedAudit = e.audit.recent(1).single()
        assertEquals("ask_allowed", allowedAudit.decision)
        assertEquals("/grants/0/a.txt", allowedAudit.target)

        // Foreground deny -> permission_denied audit user_denied.
        e.prompter = object : PermissionPrompter {
            override fun isAvailable(): Boolean = true
            override fun confirm(request2: PermissionRequest): Boolean = false
        }
        assertEquals("permission_denied", errorOf(e.host().request("""{"op":"read","path":"/grants/0/a.txt"}""")).first)
        assertEquals("permission_denied", e.audit.recent(1).single().detail)
    }

    @Test
    fun enforcesFileSizeAndBase64LimitsAndListLimit() {
        val e = env()
        e.maxFileBytes = 4
        val h = e.host()
        assertEquals("file_too_large", errorOf(h.request("""{"op":"write","path":"/grants/0/big.txt","content_base64":"${b64("12345")}"}""")).first)
        File(e.rootA, "big.txt").writeText("12345")
        assertEquals("file_too_large", errorOf(h.request("""{"op":"read","path":"/grants/0/big.txt"}""")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"op":"write","path":"/grants/0/a.txt","content_base64":"!!!not-base64!!!"}""")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"op":"write","path":"/grants/0/a.txt"}""")).first)
        assertEquals("invalid_request", errorOf(h.request("""{"op":"write","path":"/grants/0/a.txt","content_base64":123}""")).first)
        // Missing read target.
        assertEquals("not_found", errorOf(h.request("""{"op":"read","path":"/grants/0/missing.txt"}""")).first)
        // List limit 500.
        val many = tmp.newFolder("many")
        repeat(505) { File(many, "f%03d.txt".format(it)).writeText("") }
        e.provider.register("grant://many", FileDocumentIo(many))
        e.grants = e.grants.copy(fileRead = FileGrant(GrantMode.ALLOW, listOf("grant://many")))
        e.maxFileBytes = 16 * 1024 * 1024
        val list = dataOf(e.host().request("""{"op":"list","path":"/grants/0"}"""))
        assertEquals(500, (list["entries"] as JsonArray).size)
    }

    @Test
    fun envelopeHelpersMatchContract() {
        val ok = Json.parseToJsonElement(PluginEnvelopes.successData(kotlinx.serialization.json.buildJsonObject { put("x", JsonPrimitive(1)) }))
        assertEquals(true, ((ok as JsonObject)["ok"] as JsonPrimitive).content.toBoolean())
        val err = Json.parseToJsonElement(PluginEnvelopes.error("code_x", "msg")) as JsonObject
        assertEquals("code_x", ((err["error"] as JsonObject)["code"] as JsonPrimitive).content)
    }
}
