package com.jobradar.app.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Derives the SQLCipher passphrase from a random secret that is itself encrypted
 * with an AES-256-GCM key held in the Android Keystore. The passphrase never
 * appears in plaintext on disk, and the Keystore key is non-exportable.
 */
object DbKeyStore {

    private const val PREFS = "radar_db_key"
    private const val PREF_IV = "iv"
    private const val PREF_CIPHER = "passphrase"
    private const val KEY_ALIAS = "radar_db_passphrase_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    /** Hex-encoded passphrase. Hex keeps it usable in an SQLCipher ATTACH KEY clause. */
    fun passphrase(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = getOrCreateKey()
        val stored = prefs.getString(PREF_CIPHER, null)
        if (stored == null) return generatePassphrase(prefs, key)

        val iv = Base64.decode(prefs.getString(PREF_IV, ""), Base64.NO_WRAP)
        val encrypted = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        return try {
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            // The Keystore key can be invalidated (lock screen change, restore,
            // backup). Never silently replace a key that still guards a database:
            // that would make the existing ciphertext permanently unreadable.
            if (context.getDatabasePath("radar.db").exists()) {
                throw IllegalStateException(
                    "Database encryption key cannot be decrypted. " +
                        "Export/clear app data or restore key.",
                    e,
                )
            }
            // No database exists yet, so a fresh secret is safe. Drop the stale
            // IV/ciphertext pair before writing the replacement.
            prefs.edit().remove(PREF_IV).remove(PREF_CIPHER).apply()
            generatePassphrase(prefs, key)
        }
    }

    private fun generatePassphrase(prefs: SharedPreferences, key: SecretKey): String {
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val hex = raw.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        prefs.edit()
            .putString(PREF_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(
                PREF_CIPHER,
                Base64.encodeToString(cipher.doFinal(hex.toByteArray()), Base64.NO_WRAP),
            )
            .apply()
        return hex
    }

    /** Remove the non-exportable Keystore key and the encrypted passphrase. */
    fun delete(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().remove(PREF_IV).remove(PREF_CIPHER).apply()
        runCatching {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
        }
    }

    private fun getOrCreateKey(): SecretKey {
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
}
