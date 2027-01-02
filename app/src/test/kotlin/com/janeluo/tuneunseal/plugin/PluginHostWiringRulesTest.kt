package com.janeluo.tuneunseal.plugin

import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.GrantMode
import com.janeluo.tuneunseal.model.PLUGIN_SCHEMA
import com.janeluo.tuneunseal.model.PluginGrants
import com.janeluo.tuneunseal.plugin.audit.PluginAuditLog
import com.janeluo.tuneunseal.plugin.file.MapDocumentIoProvider
import com.janeluo.tuneunseal.plugin.host.PermissionRequest
import com.janeluo.tuneunseal.plugin.host.PluginManager
import com.janeluo.tuneunseal.plugin.secret.AesGcmSecretCipher
import com.janeluo.tuneunseal.store.Store
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Production-assembly-layer tests for the foreground "always allow" wiring:
 * real [PluginManager] + real Store, using the app's [PluginHostWiringRules].
 */
class PluginHostWiringRulesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun wasmFixture(): ByteArray {
        var cursor: File? = File("").absoluteFile
        while (cursor != null) {
            val f = File(cursor, "core/plugin-host/src/test/resources/wasm/echo_abi.wasm")
            if (f.isFile) return f.readBytes()
            cursor = cursor.parentFile
        }
        error("missing synthetic wasm fixture")
    }

    private fun manifest(hosts: String): String =
        """{"schema":"$PLUGIN_SCHEMA","id":"sample.http","name":"Sample HTTP","version":"1.0.0","api_version":2,"min_app_version":"0.4.0","entry":"plugin.wasm","capabilities":[],"permissions":{"network_hosts":$hosts,"file_read":false,"file_write":false}}"""

    private fun tupkg(manifest: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("plugin.json")); z.write(manifest.toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("plugin.wasm")); z.write(wasmFixture()); z.closeEntry()
        }
        return out.toByteArray()
    }

    private class Env(val manager: PluginManager, val audit: PluginAuditLog)

    private fun env(hosts: String = """["*.example.test","api.example.test"]"""): Env {
        val root = tmp.newFolder()
        val data = File(root, "data").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        val store = Store(data, cache)
        store.ensureDirs()
        val provider = MapDocumentIoProvider()
        val audit = PluginAuditLog(data)
        val manager = PluginManager(
            store = store,
            documentIoProvider = provider,
            directoryChecker = provider,
            cipher = AesGcmSecretCipher(ByteArray(32) { (it + 3).toByte() }),
            audit = audit,
            nowMs = { 4321L },
        )
        manager.installPackage(tupkg(manifest(hosts)), "sample.tupkg")
        return Env(manager, audit)
    }

    @Test
    fun alwaysAllowPersistsWildcardAndExactPatternsTogether() {
        val e = env()
        val m = e.manager.scan().single().manifest!!
        e.manager.updateGrants(
            m,
            PluginGrants(
                network = mapOf("*.example.test" to GrantMode.ASK, "api.example.test" to GrantMode.ASK),
            ),
        )
        val request = PermissionRequest.Network("sample.http", "api.example.test")
        assertTrue(PluginHostWiringRules.canPersistAlways(e.manager, request))
        assertTrue(PluginHostWiringRules.onAlwaysAllow(e.manager, request))
        val grants = e.manager.loadGrants(m)
        assertEquals(
            mapOf("*.example.test" to GrantMode.ALLOW, "api.example.test" to GrantMode.ALLOW),
            grants.network,
        )
        // The request's effective grant now evaluates to ALLOW, so it is no longer persistable.
        assertFalse(PluginHostWiringRules.canPersistAlways(e.manager, request))
    }

    @Test
    fun overlapWithStricterDenyIsNotPersistableAndWritesNothing() {
        val e = env()
        val m = e.manager.scan().single().manifest!!
        e.manager.updateGrants(
            m,
            PluginGrants(
                network = mapOf("*.example.test" to GrantMode.ASK, "api.example.test" to GrantMode.DENY),
            ),
        )
        val auditBefore = e.audit.recent(100).size
        val request = PermissionRequest.Network("sample.http", "api.example.test")
        assertFalse(PluginHostWiringRules.canPersistAlways(e.manager, request))
        assertFalse(PluginHostWiringRules.onAlwaysAllow(e.manager, request))
        assertEquals(
            mapOf("*.example.test" to GrantMode.ASK, "api.example.test" to GrantMode.DENY),
            e.manager.loadGrants(m).network,
        )
        assertEquals(auditBefore, e.audit.recent(100).size)
    }

    @Test
    fun grantSaveFailureReportsFailureAndLeavesGrantsUnchanged() {
        val e = env()
        val m = e.manager.scan().single().manifest!!
        e.manager.updateGrants(
            m,
            PluginGrants(
                network = mapOf("*.example.test" to GrantMode.ASK, "api.example.test" to GrantMode.ASK),
            ),
        )
        val request = PermissionRequest.Network("sample.http", "api.example.test")
        assertTrue(PluginHostWiringRules.canPersistAlways(e.manager, request))
        assertFalse(
            PluginHostWiringRules.onAlwaysAllow(e.manager, request) { _, _ ->
                throw CoreError.Io(java.io.IOException("simulated disk failure"))
            },
        )
        assertEquals(
            mapOf("*.example.test" to GrantMode.ASK, "api.example.test" to GrantMode.ASK),
            e.manager.loadGrants(m).network,
        )
    }

    @Test
    fun nonNetworkAndUndeclaredHostRequestsAreNeverPersistable() {
        val e = env()
        val fileRequest = PermissionRequest.FileRead("sample.http", "/grants/0/a.txt")
        assertFalse(PluginHostWiringRules.canPersistAlways(e.manager, fileRequest))
        assertFalse(PluginHostWiringRules.onAlwaysAllow(e.manager, fileRequest))

        val m = e.manager.scan().single().manifest!!
        e.manager.updateGrants(
            m,
            PluginGrants(
                network = mapOf("*.example.test" to GrantMode.ASK, "api.example.test" to GrantMode.ASK),
            ),
        )
        val undeclared = PermissionRequest.Network("sample.http", "evil.other.test")
        assertFalse(PluginHostWiringRules.canPersistAlways(e.manager, undeclared))
        assertFalse(PluginHostWiringRules.onAlwaysAllow(e.manager, undeclared))

        val unknownPlugin = PermissionRequest.Network("missing.plugin", "api.example.test")
        assertFalse(PluginHostWiringRules.canPersistAlways(e.manager, unknownPlugin))
        assertFalse(PluginHostWiringRules.onAlwaysAllow(e.manager, unknownPlugin))
    }
}
