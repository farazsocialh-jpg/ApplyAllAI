package com.jobradar.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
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
        if (stored == null) {
            val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val hex = raw.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            prefs.edit()
                .putString(PREF_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString(PREF_CIPHER, Base64.encodeToString(cipher.doFinal(hex.toByteArray()), Base64.NO_WRAP))
                .apply()
            return hex
        }
        val iv = Base64.decode(prefs.getString(PREF_IV, ""), Base64.NO_WRAP)
        val encrypted = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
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
