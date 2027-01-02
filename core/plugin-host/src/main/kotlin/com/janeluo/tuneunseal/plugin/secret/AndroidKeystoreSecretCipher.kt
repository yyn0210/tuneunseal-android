package com.janeluo.tuneunseal.plugin.secret

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Production AES-256-GCM cipher backed by a non-exportable Android Keystore
 * master key. The key never leaves the keystore and is not included in Android
 * backups (`allowBackup="false"`); if the keystore is unavailable or the key
 * cannot be created, operations throw [SecretCipherUnavailableException]
 * (fail-closed: never falls back to plaintext or a disk key).
 */
class AndroidKeystoreSecretCipher(
    private val alias: String = DEFAULT_ALIAS,
    private val allowStrongBox: Boolean = false,
) : PluginSecretCipher {

    override fun encrypt(aad: ByteArray, plaintext: ByteArray): SealedSecret {
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, loadOrCreateKey())
            cipher.updateAAD(aad)
            val ct = cipher.doFinal(plaintext)
            return SealedSecret(b64(cipher.iv), b64(ct))
        } catch (e: SecretCipherUnavailableException) {
            throw e
        } catch (e: Exception) {
            throw SecretCipherUnavailableException("Android Keystore 加密失败：${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    override fun decrypt(aad: ByteArray, sealed: SealedSecret): ByteArray {
        try {
            val nonce = Base64.getDecoder().decode(sealed.nonce)
            if (nonce.size != AesGcmSecretCipher.NONCE_BYTES) throw IllegalArgumentException("invalid nonce")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val key = existingKey() ?: throw SecretCipherUnavailableException("Android Keystore 主密钥不存在")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(AesGcmSecretCipher.TAG_BITS, nonce))
            cipher.updateAAD(aad)
            return cipher.doFinal(Base64.getDecoder().decode(sealed.ciphertext))
        } catch (e: SecretCipherUnavailableException) {
            throw e
        } catch (e: Exception) {
            throw e
        }
    }

    private fun existingKey(): SecretKey? {
        val store = try {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }
        } catch (e: Exception) {
            throw SecretCipherUnavailableException("Android Keystore 不可用：${e.message}", e)
        }
        return store.getKey(alias, null) as? SecretKey
    }

    private fun loadOrCreateKey(): SecretKey {
        existingKey()?.let { return it }
        try {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
            val builder = KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
            if (allowStrongBox) {
                try {
                    builder.setIsStrongBoxBacked(true)
                } catch (_: Throwable) {
                }
            }
            generator.init(builder.build())
            return generator.generateKey()
        } catch (e: Exception) {
            throw SecretCipherUnavailableException("Android Keystore 主密钥创建失败：${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    companion object {
        const val DEFAULT_ALIAS = "tuneunseal.plugin.secrets.master.v1"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
