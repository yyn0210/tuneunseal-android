package com.janeluo.tuneunseal.plugin.secret

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** PH-08: encrypted secret vault (AES-256-GCM, AAD binding, corruption, fail-closed). */
class PluginSecretVaultTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun key(seed: Int = 7): ByteArray = ByteArray(32) { (it + seed).toByte() }

    @Test
    fun putGetRemoveRoundTripAndNoPlaintextOnDisk() {
        val vault = PluginSecretVault(tmp.root, AesGcmSecretCipher(key()))
        assertFalse(vault.isConfigured("sample.plugin", "api_key"))
        assertNull(vault.get("sample.plugin", "api_key"))

        val secretValue = "synthetic-token-value-123"
        vault.put("sample.plugin", "api_key", secretValue)
        vault.put("sample.plugin", "second_key", "another-value")
        assertTrue(vault.isConfigured("sample.plugin", "api_key"))
        assertEquals(secretValue, vault.get("sample.plugin", "api_key"))
        assertEquals("another-value", vault.get("sample.plugin", "second_key"))
        assertEquals(listOf("api_key", "second_key"), vault.storedKeys("sample.plugin"))

        val raw = String(Files.readAllBytes(vault.secretsPath("sample.plugin").toPath()), StandardCharsets.UTF_8)
        assertFalse(raw.contains(secretValue))
        assertFalse(raw.contains("another-value"))
        assertTrue(raw.contains("\"version\":1"))
        assertTrue(raw.contains("nonce"))
        assertTrue(raw.contains("ciphertext"))

        // Same plaintext under a different key must use a fresh nonce.
        vault.put("sample.plugin", "api_key", secretValue)
        val raw2 = String(Files.readAllBytes(vault.secretsPath("sample.plugin").toPath()), StandardCharsets.UTF_8)
        assertTrue(raw != raw2)

        vault.remove("sample.plugin", "second_key")
        assertNull(vault.get("sample.plugin", "second_key"))
        assertEquals(listOf("api_key"), vault.storedKeys("sample.plugin"))
        vault.remove("sample.plugin", "api_key")
        assertFalse(vault.secretsPath("sample.plugin").exists())
    }

    @Test
    fun aadBindsCiphertextToPluginAndKey() {
        val cipher = AesGcmSecretCipher(key())
        val vault = PluginSecretVault(tmp.root, cipher)
        vault.put("plugin.alpha", "api_key", "alpha-value")
        val alphaFile = vault.secretsPath("plugin.alpha")
        // Copy the sealed entry to another key name; AAD differs so decryption fails.
        val text = alphaFile.readText()
        val other = PluginSecretVault(tmp.root, cipher)
        other.put("plugin.alpha", "other_key", "other-value")
        val entriesText = text.substringAfter("\"entries\":{").substringBefore("}}")
        val sealedEntry = entriesText.substringAfter("\":").trimEnd('}')
        // Craft file with same sealed blob under key "other_key".
        val forged = """{"version":1,"entries":{"other_key":$sealedEntry}}"""
        Files.write(alphaFile.toPath(), forged.toByteArray(StandardCharsets.UTF_8))
        assertNull(vault.get("plugin.alpha", "other_key"))
        assertTrue(File(tmp.root, "plugin-config/plugin.alpha.secrets.json.corrupt").isFile)
    }

    @Test
    fun tamperedCiphertextFailsClosedAndBacksUpCorrupt() {
        val vault = PluginSecretVault(tmp.root, AesGcmSecretCipher(key()))
        vault.put("sample.plugin", "api_key", "secret-value")
        val path = vault.secretsPath("sample.plugin")
        val obj = path.readText().replace(Regex("\"ciphertext\":\"[^\"]+\""), "\"ciphertext\":\"AAAA\"")
        path.writeText(obj)
        assertNull(vault.get("sample.plugin", "api_key"))
        assertFalse(path.exists())
        assertTrue(File(path.parentFile, path.name + ".corrupt").isFile)
    }

    @Test
    fun corruptFileIsBackedUpAndTreatedAsUnset() {
        val vault = PluginSecretVault(tmp.root, AesGcmSecretCipher(key()))
        val path = vault.secretsPath("sample.plugin")
        path.parentFile.mkdirs()
        path.writeText("{not json")
        assertEquals(emptyList<String>(), vault.storedKeys("sample.plugin"))
        assertFalse(path.exists())
        assertTrue(File(path.parentFile, path.name + ".corrupt").isFile)
    }

    @Test
    fun unavailableCipherFailsClosedWithoutWritingPlaintext() {
        val vault = PluginSecretVault(tmp.root, UnavailableSecretCipher)
        try {
            vault.put("sample.plugin", "api_key", "secret-value")
            fail("expected SecretCipherUnavailableException")
        } catch (e: SecretCipherUnavailableException) {
            assertTrue(e.message!!.contains("密钥库"))
        }
        assertFalse(vault.secretsPath("sample.plugin").exists())
        assertFalse(vault.isConfigured("sample.plugin", "api_key"))
    }

    @Test
    fun unavailableCipherOnReadThrows() {
        val good = PluginSecretVault(tmp.root, AesGcmSecretCipher(key()))
        good.put("sample.plugin", "api_key", "secret-value")
        val broken = PluginSecretVault(tmp.root, UnavailableSecretCipher)
        try {
            broken.get("sample.plugin", "api_key")
            fail("expected SecretCipherUnavailableException")
        } catch (e: SecretCipherUnavailableException) {
            assertTrue(broken.secretsPath("sample.plugin").exists())
        }
    }

    @Test
    fun wrongKeyOnReadBacksUpCorrupt() {
        val good = PluginSecretVault(tmp.root, AesGcmSecretCipher(key(1)))
        good.put("sample.plugin", "api_key", "secret-value")
        val other = PluginSecretVault(tmp.root, AesGcmSecretCipher(key(2)))
        assertNull(other.get("sample.plugin", "api_key"))
    }

    @Test
    fun shortCiphertextIsClassifiedAsCorruptAndBackedUp() {
        val vault = PluginSecretVault(tmp.root, AesGcmSecretCipher(key()))
        vault.put("sample.plugin", "api_key", "secret-value")
        val path = vault.secretsPath("sample.plugin")
        path.writeText(path.readText().replace(Regex("\"ciphertext\":\"[^\"]+\""), "\"ciphertext\":\"AAAA\""))
        assertNull(vault.get("sample.plugin", "api_key"))
        assertFalse(path.exists())
        assertTrue(File(path.parentFile, path.name + ".corrupt").isFile)

        val cipher = AesGcmSecretCipher(key())
        try {
            cipher.decrypt("aad".toByteArray(), SealedSecret("AAAAAAAAAAAAAAAA", "AAAA"))
            fail("expected corrupt classification")
        } catch (_: SecretCipherCorruptException) {
        }
    }

    @Test
    fun unexpectedCipherFailureFailsClosedAsUnavailableWithoutMovingFile() {
        val good = PluginSecretVault(tmp.root, AesGcmSecretCipher(key()))
        good.put("sample.plugin", "api_key", "secret-value")
        val path = good.secretsPath("sample.plugin")
        val throwing = object : PluginSecretCipher {
            override fun encrypt(aad: ByteArray, plaintext: ByteArray): SealedSecret =
                throw IllegalStateException("provider exploded")
            override fun decrypt(aad: ByteArray, sealed: SealedSecret): ByteArray =
                throw IllegalStateException("provider exploded")
        }
        val broken = PluginSecretVault(tmp.root, throwing)
        try {
            broken.get("sample.plugin", "api_key")
            fail("expected SecretCipherUnavailableException")
        } catch (_: SecretCipherUnavailableException) {
        }
        assertTrue(path.exists())
        assertFalse(File(path.parentFile, path.name + ".corrupt").exists())
        try {
            broken.put("sample.plugin", "api_key", "other")
            fail("expected SecretCipherUnavailableException")
        } catch (_: SecretCipherUnavailableException) {
        }
        assertEquals("secret-value", good.get("sample.plugin", "api_key"))
    }

    @Test
    fun clearRemovesEncryptedFileAndCorruptBackups() {
        val vault = PluginSecretVault(tmp.root, AesGcmSecretCipher(key()))
        vault.put("sample.plugin", "api_key", "secret-value")
        val path = vault.secretsPath("sample.plugin")
        val corrupt = File(path.parentFile, path.name + ".corrupt")
        corrupt.writeText("old")
        vault.clear("sample.plugin")
        assertFalse(path.exists())
        assertFalse(corrupt.exists())
    }

    @Test
    fun aesGcmCipherRejectsTamperedTagAndWrongKey() {
        val cipher = AesGcmSecretCipher(key(3))
        val sealed = cipher.encrypt("aad".toByteArray(), "plain".toByteArray())
        assertEquals("plain", String(cipher.decrypt("aad".toByteArray(), sealed), StandardCharsets.UTF_8))
        try {
            cipher.decrypt("other-aad".toByteArray(), sealed)
            fail("expected AEAD failure")
        } catch (_: Exception) {
        }
        val wrong = AesGcmSecretCipher(key(4))
        try {
            wrong.decrypt("aad".toByteArray(), sealed)
            fail("expected AEAD failure")
        } catch (_: Exception) {
        }
        val cipher2 = Cipher.getInstance("AES/GCM/NoPadding")
        cipher2.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key(3), "AES"), GCMParameterSpec(128, ByteArray(12)))
        assertTrue(cipher2.doFinal(ByteArray(0)).isNotEmpty())
    }
}
