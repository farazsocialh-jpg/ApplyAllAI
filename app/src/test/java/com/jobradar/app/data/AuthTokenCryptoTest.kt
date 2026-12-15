package com.jobradar.app.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AuthTokenCryptoTest {

    private lateinit var app: Application
    private var key: SecretKey? = null
    private var failKeyGeneration = false

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        failKeyGeneration = false
        AuthTokenCrypto.keyProvider = object : AuthTokenCrypto.KeyProvider {
            override fun getOrCreateKey(): SecretKey {
                if (failKeyGeneration) error("Keystore unavailable")
                return key ?: KeyGenerator.getInstance("AES")
                    .apply { init(256) }
                    .generateKey()
                    .also { key = it }
            }

            override fun getKey(): SecretKey? = key

            override fun deleteKey() {
                key = null
            }
        }
    }

    @After
    fun tearDown() {
        app.getSharedPreferences("radar", Context.MODE_PRIVATE).edit().clear().apply()
    }

    @Test
    fun `encrypt and decrypt round-trip hides the plaintext`() {
        val encrypted = AuthTokenCrypto.encrypt("jwt-access-123")
        assertTrue(encrypted.startsWith("enc:v1:"))
        assertFalse(encrypted.contains("jwt-access-123"))
        assertEquals("jwt-access-123", AuthTokenCrypto.decrypt(encrypted))
    }

    @Test
    fun `encrypt fails closed when the keystore fails`() {
        failKeyGeneration = true
        try {
            AuthTokenCrypto.encrypt("jwt-access-123")
            fail("Expected SecurityException")
        } catch (_: SecurityException) {
            // expected: never store plaintext
        }
    }

    @Test
    fun `decrypt fails closed on tampered ciphertext or a missing key`() {
        val encrypted = AuthTokenCrypto.encrypt("jwt-access-123")
        val tampered = encrypted.dropLast(2) + "AA"
        try {
            AuthTokenCrypto.decrypt(tampered)
            fail("Expected SecurityException on tampered ciphertext")
        } catch (_: SecurityException) {
            // expected
        }

        key = null
        try {
            AuthTokenCrypto.decrypt(encrypted)
            fail("Expected SecurityException when the key is missing")
        } catch (_: SecurityException) {
            // expected
        }
    }

    @Test
    fun `readAndMigrate upgrades a legacy plaintext token in place`() {
        val prefs = app.getSharedPreferences("radar", Context.MODE_PRIVATE)
        prefs.edit().putString(CvImportClient.TOKEN_PREFS_KEY, "legacy-plain-token").apply()

        val resolved = AuthTokenCrypto.readAndMigrate(prefs, CvImportClient.TOKEN_PREFS_KEY)
        assertEquals("legacy-plain-token", resolved)

        val storedAfter = prefs.getString(CvImportClient.TOKEN_PREFS_KEY, null)
        assertTrue(AuthTokenCrypto.isEncrypted(storedAfter))
        assertEquals("legacy-plain-token", AuthTokenCrypto.decrypt(storedAfter))
    }

    @Test
    fun `readAndMigrate clears legacy plaintext when encryption fails`() {
        val prefs = app.getSharedPreferences("radar", Context.MODE_PRIVATE)
        prefs.edit().putString(CvImportClient.TOKEN_PREFS_KEY, "legacy-plain-token").commit()
        failKeyGeneration = true

        val resolved = AuthTokenCrypto.readAndMigrate(prefs, CvImportClient.TOKEN_PREFS_KEY)

        assertEquals("", resolved)
        assertNull(prefs.getString(CvImportClient.TOKEN_PREFS_KEY, null))
    }

    @Test
    fun `readAndMigrate clears corrupted ciphertext and requires reauth`() {
        val prefs = app.getSharedPreferences("radar", Context.MODE_PRIVATE)
        prefs.edit().putString(CvImportClient.TOKEN_PREFS_KEY, "enc:v1:not-base64:also-bad").commit()

        val resolved = AuthTokenCrypto.readAndMigrate(prefs, CvImportClient.TOKEN_PREFS_KEY)

        assertEquals("", resolved)
        assertNull(prefs.getString(CvImportClient.TOKEN_PREFS_KEY, null))
    }

    @Test
    fun `readAndMigrate clears encrypted token when keystore key is missing`() {
        val prefs = app.getSharedPreferences("radar", Context.MODE_PRIVATE)
        prefs.edit()
            .putString(CvImportClient.TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt("access-1"))
            .putString(AuthClient.REFRESH_TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt("refresh-1"))
            .commit()
        key = null

        val access = AuthTokenCrypto.readAndMigrate(prefs, CvImportClient.TOKEN_PREFS_KEY)
        val refresh = AuthTokenCrypto.readAndMigrate(prefs, AuthClient.REFRESH_TOKEN_PREFS_KEY)

        assertEquals("", access)
        assertEquals("", refresh)
        assertNull(prefs.getString(CvImportClient.TOKEN_PREFS_KEY, null))
        assertNull(prefs.getString(AuthClient.REFRESH_TOKEN_PREFS_KEY, null))
    }

    @Test
    fun `rotated access and refresh tokens stay encrypted and decrypt to the new values`() {
        val prefs = app.getSharedPreferences("radar", Context.MODE_PRIVATE)
        val firstAccess = AuthTokenCrypto.encrypt("access-1")
        val firstRefresh = AuthTokenCrypto.encrypt("refresh-1")
        prefs.edit()
            .putString(CvImportClient.TOKEN_PREFS_KEY, firstAccess)
            .putString(AuthClient.REFRESH_TOKEN_PREFS_KEY, firstRefresh)
            .commit()

        prefs.edit()
            .putString(CvImportClient.TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt("access-2"))
            .putString(AuthClient.REFRESH_TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt("refresh-2"))
            .commit()

        val storedAccess = prefs.getString(CvImportClient.TOKEN_PREFS_KEY, null)
        val storedRefresh = prefs.getString(AuthClient.REFRESH_TOKEN_PREFS_KEY, null)
        assertTrue(AuthTokenCrypto.isEncrypted(storedAccess))
        assertTrue(AuthTokenCrypto.isEncrypted(storedRefresh))
        assertEquals("access-2", AuthTokenCrypto.readAndMigrate(prefs, CvImportClient.TOKEN_PREFS_KEY))
        assertEquals("refresh-2", AuthTokenCrypto.readAndMigrate(prefs, AuthClient.REFRESH_TOKEN_PREFS_KEY))
    }

    @Test
    fun `delete removes stored tokens and the keystore key`() {
        val prefs = app.getSharedPreferences("radar", Context.MODE_PRIVATE)
        prefs.edit()
            .putString(CvImportClient.TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt("access-1"))
            .putString(AuthClient.REFRESH_TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt("refresh-1"))
            .apply()

        AuthTokenCrypto.delete(app)

        assertFalse(prefs.contains(CvImportClient.TOKEN_PREFS_KEY))
        assertFalse(prefs.contains(AuthClient.REFRESH_TOKEN_PREFS_KEY))
        assertNull(AuthTokenCrypto.keyProvider.getKey())
    }
}
