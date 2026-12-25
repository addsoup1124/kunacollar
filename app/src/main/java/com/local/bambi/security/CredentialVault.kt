package com.local.bambi.security

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 加密信封格式（纯 JVM，可单测）：`v1:<base64url(iv)>:<base64url(ciphertext)>`。 */
object CredentialEnvelope {
    const val VERSION = "v1"
    const val IV_BYTES = 12

    private fun b64(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun seal(iv: ByteArray, ciphertext: ByteArray): String {
        require(iv.size == IV_BYTES) { "GCM IV must be 12 bytes" }
        require(ciphertext.isNotEmpty()) { "ciphertext must not be empty" }
        return "$VERSION:${b64(iv)}:${b64(ciphertext)}"
    }

    /** 解析信封；版本不对、格式不对、base64 损坏或 IV 长度不对都返回 null。 */
    fun parse(token: String): Pair<ByteArray, ByteArray>? {
        val parts = token.split(':')
        if (parts.size != 3 || parts[0] != VERSION) return null
        return runCatching {
            val iv = Base64.getUrlDecoder().decode(parts[1])
            val ct = Base64.getUrlDecoder().decode(parts[2])
            if (iv.size != IV_BYTES || ct.isEmpty()) return null
            iv to ct
        }.getOrNull()
    }
}

/** 凭据读取的三种明确结果：可用值（可能刚从旧明文迁移）/没有值/有密文但解不开。 */
sealed interface SecretRead {
    data class Value(val value: String, val migrated: Boolean = false) : SecretRead
    data object Missing : SecretRead
    data object Unreadable : SecretRead
}

/**
 * Android Keystore AES-256-GCM 凭据封装。
 *
 * - 密钥只存在 AndroidKeyStore（别名固定，不要求生物识别，后台任务仍可解密）；
 * - SharedPreferences 只存 `v1:iv:ciphertext`，旧明文键在同一次读中迁移，**验证新密文能解回原文后才删除旧值**；
 * - 迁移失败时不会删除旧值，也不会生成新 ADB 密钥（调用方根据 [SecretRead] 决定报错）。
 * - Keystore 密钥丢失（例如换机/清数据/被系统清除）时密文解不开 → [SecretRead.Unreadable]，由调用方提示重新配对/重新填写。
 */
object CredentialVault {
    private const val TAG = "CredentialVault"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "bambi.local.credentials.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val KEY_SIZE_BITS = 256
    private const val TAG_BITS = 128

    private fun encKey(key: String): String = "$key.enc"

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_SIZE_BITS)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return gen.generateKey()
    }

    private fun existingKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        ks.getKey(ALIAS, null) as? SecretKey
    }.getOrNull()

    fun encrypt(plaintext: String): String? = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        CredentialEnvelope.seal(cipher.iv, ct)
    }.onFailure { Log.w(TAG, "encrypt failed: ${it.javaClass.simpleName}") }.getOrNull()

    fun decrypt(token: String): String? = runCatching {
        val (iv, ct) = CredentialEnvelope.parse(token) ?: return null
        val key = existingKey() ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        String(cipher.doFinal(ct), Charsets.UTF_8)
    }.onFailure { Log.w(TAG, "decrypt failed: ${it.javaClass.simpleName}") }.getOrNull()

    /**
     * 读取凭据。若只有旧明文键（[key]）：加密→解密回读验证→commit 写入新键并移除旧键；
     * 任一步失败都保留旧明文并返回它的值（不丢数据）。有密文但解不开且没有旧明文时返回 Unreadable。
     */
    fun read(sp: SharedPreferences, key: String): SecretRead {
        val stored = sp.getString(encKey(key), null)
        if (stored != null) {
            val plain = decrypt(stored)
            if (plain != null) {
                if (sp.contains(key)) runCatching { sp.edit().remove(key).commit() }
                return SecretRead.Value(plain)
            }
        }
        val legacy = sp.getString(key, null)
        if (legacy != null) {
            val sealed = encrypt(legacy)
            if (sealed != null && decrypt(sealed) == legacy) {
                val removed = sp.edit().putString(encKey(key), sealed).remove(key).commit()
                if (removed) return SecretRead.Value(legacy, migrated = true)
            }
            Log.w(TAG, "legacy credential migration deferred (keystore unavailable)")
            return SecretRead.Value(legacy, migrated = false)
        }
        return if (stored != null) SecretRead.Unreadable else SecretRead.Missing
    }

    fun write(sp: SharedPreferences, key: String, value: String, synchronous: Boolean = true): Boolean =
        writeAll(sp, mapOf(key to value), synchronous)

    /** 一次事务加密并校验多个值；全部成功才写入，旧明文键同时移除。 */
    fun writeAll(sp: SharedPreferences, values: Map<String, String>, synchronous: Boolean = true): Boolean {
        if (values.isEmpty()) return true
        val sealedMap = LinkedHashMap<String, String>()
        for ((k, v) in values) {
            val sealed = encrypt(v) ?: return false
            if (decrypt(sealed) != v) return false
            sealedMap[encKey(k)] = sealed
        }
        val ed = sp.edit()
        sealedMap.forEach { (k, v) -> ed.putString(k, v) }
        values.keys.forEach { k -> ed.remove(k) }
        return if (synchronous) ed.commit() else { ed.apply(); true }
    }

    fun remove(sp: SharedPreferences, key: String): Boolean =
        sp.edit().remove(key).remove(encKey(key)).commit()
}
