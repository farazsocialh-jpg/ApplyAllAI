package com.jobradar.app.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Fail-closed AES-256-GCM token encryption backed by the Android Keystore.
 * Values are persisted as `enc:v1:<iv>:<ct>`; a Keystore or Cipher failure
 * raises [SecurityException] instead of storing a raw token.
 */
object AuthTokenCrypto {

    private const val KEY_ALIAS = "radar_auth_token_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val PREFIX = "enc:v1:"
    private const val PREFS_RADAR = "radar"

    internal interface KeyProvider {
        fun getOrCreateKey(): SecretKey
        fun getKey(): SecretKey?
        fun deleteKey()
    }

    private val defaultKeyProvider = object : KeyProvider {
        override fun getOrCreateKey(): SecretKey {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return generator.generateKey()
        }

        override fun getKey(): SecretKey? =
            runCatching {
                val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
            }.getOrNull()

        override fun deleteKey() {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
        }
    }

    @Volatile
    internal var keyProvider: KeyProvider = defaultKeyProvider

    fun isEncrypted(stored: String?): Boolean =
        stored?.trim()?.startsWith(PREFIX) == true

    /** Fail-closed encryption. Throws [SecurityException] on a Keystore/Cipher failure. */
    fun encrypt(plaintext: String): String {
        if (plaintext.isBlank()) return ""
        try {
            val key = keyProvider.getOrCreateKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            val ct = Base64.encodeToString(
                cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8)),
                Base64.NO_WRAP,
            )
            return "$PREFIX$iv:$ct"
        } catch (e: Exception) {
            throw SecurityException("Failed to encrypt auth token", e)
        }
    }

    /**
     * Fail-closed decryption of `enc:v1:<iv>:<ct>` values. Throws
     * [SecurityException] when the payload is malformed, the key is missing or
     * the GCM tag does not verify. Returns "" for an empty value.
     */
    fun decrypt(stored: String?): String {
        val value = stored?.trim().orEmpty()
        if (value.isBlank()) return ""
        if (!value.startsWith(PREFIX)) {
            throw SecurityException("Unencrypted token format; migration required")
        }
        try {
            val body = value.removePrefix(PREFIX)
            val parts = body.split(":", limit = 2)
            if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                throw SecurityException("Malformed encrypted token payload")
            }
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            val key = keyProvider.getKey()
                ?: throw SecurityException("Auth token Keystore key is missing")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: SecurityException) {
            throw e
        } catch (e: GeneralSecurityException) {
            throw SecurityException("Failed to decrypt auth token", e)
        } catch (e: IllegalArgumentException) {
            throw SecurityException("Corrupted base64 token payload", e)
        }
    }

    /**
     * Reads a token and upgrades a legacy plaintext value to `enc:v1:` in place.
     * Fail-closed: a malformed/corrupted encrypted value, a missing Keystore key
     * or a failed migration clears the unsafe stored value and returns "", which
     * forces the caller to reauthenticate. A legacy plaintext credential is
     * never returned after encryption failed.
     */
    fun readAndMigrate(preferences: SharedPreferences, prefKey: String): String {
        val raw = preferences.getString(prefKey, null)?.trim().orEmpty()
        if (raw.isBlank()) return ""
        if (raw.startsWith(PREFIX)) {
            return runCatching { decrypt(raw) }.getOrElse {
                preferences.edit().remove(prefKey).commit()
                ""
            }
        }
        return try {
            val encrypted = encrypt(raw)
            val saved = preferences.edit().putString(prefKey, encrypted).commit()
            if (!saved) {
                preferences.edit().remove(prefKey).commit()
                ""
            } else {
                raw
            }
        } catch (_: Exception) {
            // Never keep or return a plaintext credential after a failed
            // migration; the user signs in again and gets a fresh token.
            preferences.edit().remove(prefKey).commit()
            ""
        }
    }

    /** Removes the stored access/refresh tokens and the Keystore key. */
    fun delete(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_RADAR, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(CvImportClient.TOKEN_PREFS_KEY)
            .remove(AuthClient.REFRESH_TOKEN_PREFS_KEY)
            .apply()
        runCatching { keyProvider.deleteKey() }
    }
}
