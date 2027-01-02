package com.janeluo.tuneunseal.plugin.host

import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.FileGrant
import com.janeluo.tuneunseal.model.GrantMode
import com.janeluo.tuneunseal.model.PLUGIN_SCHEMA
import com.janeluo.tuneunseal.model.PluginGrants
import com.janeluo.tuneunseal.model.PluginManifest
import com.janeluo.tuneunseal.model.parsePluginManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** PH-10: manifest-aware grant validation/normalization, revoke-all and defaults. */
class PluginPermissionsTest {

    private fun manifest(
        hosts: String = """["api.example.test","*.cdn.example.test"]""",
        fileRead: Boolean = true,
        fileWrite: Boolean = false,
        ui: Boolean = false,
    ): PluginManifest {
        val uiField = if (ui) ""","ui":{"placement":"sidebar"}""" else ""
        val caps = if (ui) """["ui"]""" else "[]"
        return parsePluginManifest(
            """{"schema":"$PLUGIN_SCHEMA","id":"sample.plugin","name":"Sample","version":"1.0.0","api_version":2,"min_app_version":"0.4.0","capabilities":$caps,"permissions":{"network_hosts":$hosts,"file_read":$fileRead,"file_write":$fileWrite}$uiField}""",
        )
    }

    private fun expectInvalid(fragment: String, block: () -> Unit) {
        try {
            block()
            fail("expected CoreError.InvalidInput containing: $fragment")
        } catch (e: CoreError.InvalidInput) {
            assertTrue("message=${e.message}", e.message!!.contains(fragment))
        }
    }

    @Test
    fun defaultsAndMergeDropUndeclaredEntries() {
        val m = manifest()
        val defaults = mergeLoadedGrants(m, null)
        assertEquals(mapOf("api.example.test" to GrantMode.ALLOW, "*.cdn.example.test" to GrantMode.ALLOW), defaults.network)
        assertEquals(FileGrant(GrantMode.ASK, emptyList()), defaults.fileRead)
        assertEquals(FileGrant(GrantMode.DENY, emptyList()), defaults.fileWrite)

        val merged = mergeLoadedGrants(
            m,
            PluginGrants(
                network = mapOf("api.example.test" to GrantMode.DENY, "unknown.test" to GrantMode.ALLOW),
                fileRead = FileGrant(GrantMode.ALLOW, listOf("/grant/read")),
                fileWrite = FileGrant(GrantMode.ALLOW, listOf("/grant/write")),
            ),
        )
        assertEquals(mapOf("api.example.test" to GrantMode.DENY, "*.cdn.example.test" to GrantMode.ALLOW), merged.network)
        assertEquals(FileGrant(GrantMode.ALLOW, listOf("/grant/read")), merged.fileRead)
        assertEquals(FileGrant(GrantMode.DENY, emptyList()), merged.fileWrite)
    }

    @Test
    fun validatesAndNormalizesGrantsForSave() {
        val m = manifest()
        val checked = ArrayList<String>()
        val saved = validateGrantsForSave(
            m,
            PluginGrants(
                network = mapOf("api.example.test" to GrantMode.ASK),
                fileRead = FileGrant(GrantMode.ALLOW, listOf("/grant/read", "/grant/read", " /grant/two ")),
            ),
        ) { dir ->
            checked.add(dir)
            if (dir == "/grant/bad") "不存在" else null
        }
        assertEquals(mapOf("api.example.test" to GrantMode.ASK, "*.cdn.example.test" to GrantMode.ALLOW), saved.network)
        assertEquals(listOf("/grant/read", "/grant/two"), saved.fileRead.directories)
        assertTrue(checked.containsAll(listOf("/grant/read", "/grant/two")))

        expectInvalid("未在清单中声明网络主机") {
            validateGrantsForSave(m, PluginGrants(network = mapOf("evil.example.test" to GrantMode.ALLOW))) { null }
        }
        expectInvalid("至少需要授权一个目录") {
            validateGrantsForSave(m, PluginGrants(fileRead = FileGrant(GrantMode.ALLOW, emptyList()))) { null }
        }
        expectInvalid("授权目录无效") {
            validateGrantsForSave(m, PluginGrants(fileRead = FileGrant(GrantMode.ALLOW, listOf("/grant/bad")))) { "不存在" }
        }
        expectInvalid("未在清单中声明 file_write") {
            validateGrantsForSave(m, PluginGrants(fileWrite = FileGrant(GrantMode.ALLOW, listOf("/grant/write")))) { null }
        }
        // Undeclared capability with ask/deny collapses to fixed deny.
        val forcedDeny = validateGrantsForSave(
            m,
            PluginGrants(fileWrite = FileGrant(GrantMode.ASK, listOf("/grant/write"))),
        ) { null }
        assertEquals(FileGrant(GrantMode.DENY, emptyList()), forcedDeny.fileWrite)
    }

    @Test
    fun revokeAllGrantsDeniesEverything() {
        val m = manifest(fileWrite = true)
        val revoked = revokedAllGrants(m)
        assertEquals(mapOf("api.example.test" to GrantMode.DENY, "*.cdn.example.test" to GrantMode.DENY), revoked.network)
        assertEquals(FileGrant(GrantMode.DENY, emptyList()), revoked.fileRead)
        assertEquals(FileGrant(GrantMode.DENY, emptyList()), revoked.fileWrite)
    }

    @Test
    fun declarativeUiDetection() {
        assertFalse(hasDeclarativeUi(manifest(ui = false)))
        assertTrue(hasDeclarativeUi(manifest(ui = true)))
    }
}
