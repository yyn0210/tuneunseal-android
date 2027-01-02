package com.janeluo.tuneunseal.plugin.secret

import com.janeluo.tuneunseal.model.CoreError
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.ShortBufferException
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** One AES-256-GCM sealed secret (base64 nonce + ciphertext). */
data class SealedSecret(val nonce: String, val ciphertext: String)

/**
 * Encrypts/decrypts plugin secret values with AES-256-GCM.
 *
 * Production supplies [AndroidKeystoreSecretCipher] (non-exportable Android
 * Keystore master key; fail-closed when unavailable). JVM tests supply
 * [AesGcmSecretCipher] with an in-memory random 256-bit key.
 */
interface PluginSecretCipher {
    /** Encrypt [plaintext] with [aad] as additional authenticated data. */
    fun encrypt(aad: ByteArray, plaintext: ByteArray): SealedSecret

    /**
     * Decrypt [sealed]. Throws [SecretCipherCorruptException] for tamper/format
     * corruption and [SecretCipherUnavailableException] when the keystore/cipher
     * cannot be used (fail-closed).
     */
    fun decrypt(aad: ByteArray, sealed: SealedSecret): ByteArray
}

/** Thrown when the platform secret cipher cannot be used (fail-closed, no plaintext fallback). */
class SecretCipherUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Thrown only for explicit ciphertext corruption (invalid base64/nonce format or
 * AEAD authentication failure). The vault backs the file up to `.corrupt` and
 * treats the secret as unset; unexpected platform/key errors must instead be
 * reported as [SecretCipherUnavailableException].
 */
class SecretCipherCorruptException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Pure-JVM AES-256-GCM cipher (tests and non-Android hosts). */
class AesGcmSecretCipher(key: ByteArray) : PluginSecretCipher {
    private val keySpec: SecretKeySpec

    init {
        require(key.size == 32) { "AES-256 key must be 32 bytes" }
        keySpec = SecretKeySpec(key, "AES")
    }

    override fun encrypt(aad: ByteArray, plaintext: ByteArray): SealedSecret {
        val nonce = ByteArray(NONCE_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(plaintext)
        return SealedSecret(b64(nonce), b64(ct))
    }

    override fun decrypt(aad: ByteArray, sealed: SealedSecret): ByteArray {
        val nonce = try {
            Base64.getDecoder().decode(sealed.nonce)
        } catch (e: IllegalArgumentException) {
            throw SecretCipherCorruptException("密文 nonce 不是有效 Base64", e)
        }
        if (nonce.size != NONCE_BYTES) throw SecretCipherCorruptException("密文 nonce 长度无效")
        val ciphertext = try {
            Base64.getDecoder().decode(sealed.ciphertext)
        } catch (e: IllegalArgumentException) {
            throw SecretCipherCorruptException("密文不是有效 Base64", e)
        }
        if (ciphertext.size < TAG_BITS / 8) throw SecretCipherCorruptException("密文长度无效")
        val cipher = try {
            Cipher.getInstance(TRANSFORMATION).also {
                it.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, nonce))
                it.updateAAD(aad)
            }
        } catch (e: GeneralSecurityException) {
            throw SecretCipherUnavailableException("AES-GCM 解密初始化失败", e)
        }
        return try {
            cipher.doFinal(ciphertext)
        } catch (e: AEADBadTagException) {
            throw SecretCipherCorruptException("密文认证失败", e)
        } catch (e: ShortBufferException) {
            throw SecretCipherCorruptException("密文长度无效", e)
        } catch (e: GeneralSecurityException) {
            throw SecretCipherUnavailableException("AES-GCM 解密失败", e)
        }
    }

    companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128

        private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    }
}

/** Fail-closed cipher used when no platform cipher was provided. */
object UnavailableSecretCipher : PluginSecretCipher {
    override fun encrypt(aad: ByteArray, plaintext: ByteArray): SealedSecret =
        throw SecretCipherUnavailableException("密钥库不可用")

    override fun decrypt(aad: ByteArray, sealed: SealedSecret): ByteArray =
        throw SecretCipherUnavailableException("密钥库不可用")
}

/**
 * Encrypted secret vault at `<dataDir>/plugin-config/<plugin_id>.secrets.json`.
 *
 * File format: `{"version":1,"entries":{"<key>":{"nonce":"b64","ciphertext":"b64"}}}`.
 * AAD binds ciphertext to `<plugin_id>:<key>`. Plaintext is never written to
 * disk; corrupt files are moved aside to `.corrupt` and treated as unset.
 */
class PluginSecretVault(
    dataDir: File,
    private val cipher: PluginSecretCipher,
) {
    private val dir = File(dataDir.absoluteFile, "plugin-config")
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    fun secretsPath(pluginId: String): File = File(dir, "$pluginId.secrets.json")

    /** Keys with a stored (encrypted) value for [pluginId]. */
    fun storedKeys(pluginId: String): List<String> = loadEntries(pluginId).keys.sorted()

    fun isConfigured(pluginId: String, key: String): Boolean = loadEntries(pluginId).containsKey(key)

    /**
     * Read and decrypt a secret. Returns null when not stored. Corrupt file or
     * authentication failure backs the file up to `.corrupt` and returns null;
     * an unavailable keystore throws [SecretCipherUnavailableException].
     */
    fun get(pluginId: String, key: String): String? {
        val entries = loadEntries(pluginId)
        val sealed = entries[key] ?: return null
        return try {
            val plain = cipher.decrypt(aad(pluginId, key), sealed)
            String(plain, StandardCharsets.UTF_8)
        } catch (e: SecretCipherUnavailableException) {
            throw e
        } catch (e: SecretCipherCorruptException) {
            backupCorrupt(pluginId)
            null
        } catch (e: AEADBadTagException) {
            backupCorrupt(pluginId)
            null
        } catch (e: IllegalArgumentException) {
            backupCorrupt(pluginId)
            null
        } catch (e: Exception) {
            // Unexpected platform/cipher failure: fail closed, keep ciphertext intact.
            throw SecretCipherUnavailableException(e.message ?: "密钥解密不可用", e)
        }
    }

    /** Encrypt and store a secret value (atomic write). */
    fun put(pluginId: String, key: String, value: String) {
        val sealed = try {
            cipher.encrypt(aad(pluginId, key), value.toByteArray(StandardCharsets.UTF_8))
        } catch (e: SecretCipherUnavailableException) {
            throw e
        } catch (e: Exception) {
            throw SecretCipherUnavailableException(e.message ?: "密钥加密失败", e)
        }
        synchronized(lockFor(pluginId)) {
            val entries = loadEntriesLocked(pluginId).toMutableMap()
            entries[key] = sealed
            writeEntriesLocked(pluginId, entries)
        }
    }

    fun remove(pluginId: String, key: String) {
        synchronized(lockFor(pluginId)) {
            val entries = loadEntriesLocked(pluginId).toMutableMap()
            if (entries.remove(key) != null) {
                if (entries.isEmpty()) secretsPath(pluginId).delete() else writeEntriesLocked(pluginId, entries)
            }
        }
    }

    fun clear(pluginId: String) {
        synchronized(lockFor(pluginId)) {
            val path = secretsPath(pluginId)
            path.delete()
            // Also remove stale `.corrupt` backups for this plugin.
            dir.listFiles()?.forEach { f ->
                if (f.name == "${path.name}.corrupt" || f.name.startsWith("${path.name}.corrupt.")) f.delete()
            }
        }
    }

    private fun aad(pluginId: String, key: String): ByteArray =
        "$pluginId:$key".toByteArray(StandardCharsets.UTF_8)

    private fun loadEntries(pluginId: String): Map<String, SealedSecret> =
        synchronized(lockFor(pluginId)) { loadEntriesLocked(pluginId) }

    private fun loadEntriesLocked(pluginId: String): Map<String, SealedSecret> {
        val path = secretsPath(pluginId)
        if (!path.isFile) return emptyMap()
        return try {
            val root = Json.parseToJsonElement(String(Files.readAllBytes(path.toPath()), StandardCharsets.UTF_8)) as? JsonObject
                ?: run { backupCorruptLocked(pluginId); return emptyMap() }
            val entriesEl = root["entries"] as? JsonObject ?: return emptyMap()
            val out = LinkedHashMap<String, SealedSecret>()
            for ((k, v) in entriesEl) {
                val o = v as? JsonObject ?: continue
                val nonce = (o["nonce"] as? JsonPrimitive)?.contentOrNull ?: continue
                val ct = (o["ciphertext"] as? JsonPrimitive)?.contentOrNull ?: continue
                out[k] = SealedSecret(nonce, ct)
            }
            out
        } catch (_: Exception) {
            backupCorruptLocked(pluginId)
            emptyMap()
        }
    }

    private fun writeEntriesLocked(pluginId: String, entries: Map<String, SealedSecret>) {
        val root = buildJsonObject {
            put("version", 1)
            put(
                "entries",
                JsonObject(entries.mapValues { (_, s) ->
                    buildJsonObject {
                        put("nonce", s.nonce)
                        put("ciphertext", s.ciphertext)
                    }
                }),
            )
        }
        try {
            Files.createDirectories(dir.toPath())
            val tmp = File(dir, ".${pluginId}.secrets.json.tmp-${System.nanoTime()}")
            val bytes = Json.encodeToString(JsonElement.serializer(), root as JsonElement).toByteArray(StandardCharsets.UTF_8)
            val tmpPath = tmp.toPath()
            val targetPath = secretsPath(pluginId).toPath()
            try {
                Files.write(tmpPath, bytes)
                FileChannel.open(tmpPath, StandardOpenOption.WRITE).use { it.force(true) }
                try {
                    Files.move(tmpPath, targetPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tmpPath, targetPath, StandardCopyOption.REPLACE_EXISTING)
                }
            } catch (e: Exception) {
                runCatching { Files.deleteIfExists(tmpPath) }
                throw e
            }
        } catch (e: Exception) {
            throw CoreError.io(e)
        }
    }

    private fun backupCorrupt(pluginId: String) = synchronized(lockFor(pluginId)) { backupCorruptLocked(pluginId) }

    private fun backupCorruptLocked(pluginId: String) {
        val path = secretsPath(pluginId)
        if (!path.isFile) return
        val target = File(dir, "${path.name}.corrupt")
        var candidate = target
        var serial = 2
        while (candidate.exists() && serial < 10_000) {
            candidate = File(dir, "${path.name}.corrupt.$serial")
            serial++
        }
        try {
            Files.move(path.toPath(), candidate.toPath())
        } catch (_: Exception) {
        }
    }

    private fun lockFor(pluginId: String): Any =
        locks.computeIfAbsent(pluginId) { Any() }
}
