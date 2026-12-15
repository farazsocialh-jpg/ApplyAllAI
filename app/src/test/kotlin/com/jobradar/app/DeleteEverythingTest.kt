package com.jobradar.app

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.jobradar.app.data.AuthClient
import com.jobradar.app.data.AuthTokenCrypto
import com.jobradar.app.data.CvImportClient
import com.jobradar.app.data.OutboxSyncWorker
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Before
import org.junit.Test
import kotlin.concurrent.thread
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Real wipe behaviour: the unique `outbox_sync` work is cancelled, the
 * authenticated deletion request is posted, the Room/SQLCipher file and
 * Keystore-backed token are removed, and appearance resets to defaults.
 *
 * The database is deliberately left unavailable (no SQLCipher native library in
 * the JVM) so the test also proves one unavailable store cannot abort the rest
 * of the wipe.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DeleteEverythingTest {

    private lateinit var app: Application
    private lateinit var serverSocket: ServerSocket
    private val requestedPath = AtomicReference<String?>(null)
    private val authorization = AtomicReference<String?>(null)

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        // A one-shot socket server: this unit-test classpath has android.jar
        // instead of the JDK's com.sun.net.httpserver module.
        serverSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            runCatching {
                serverSocket.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    requestedPath.set(reader.readLine().orEmpty().split(" ").getOrNull(1))
                    var line = reader.readLine()
                    while (!line.isNullOrEmpty()) {
                        if (line.startsWith("Authorization:", ignoreCase = true)) {
                            authorization.set(line.substringAfter(":").trim())
                        }
                        line = reader.readLine()
                    }
                    socket.getOutputStream().write(
                        "HTTP/1.1 202 Accepted\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            .toByteArray(Charsets.UTF_8),
                    )
                    socket.getOutputStream().flush()
                }
            }
        }
        var key: SecretKey? = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        AuthTokenCrypto.keyProvider = object : AuthTokenCrypto.KeyProvider {
            override fun getOrCreateKey(): SecretKey = key ?: KeyGenerator.getInstance("AES")
                .apply { init(256) }
                .generateKey()
                .also { key = it }

            override fun getKey(): SecretKey? = key

            override fun deleteKey() {
                key = null
            }
        }
        workManager()
    }

    @After
    fun tearDown() {
        runCatching { serverSocket.close() }
    }

    private fun workManager(): WorkManager = runCatching { WorkManager.getInstance(app) }
        .getOrElse {
            WorkManager.initialize(
                app,
                Configuration.Builder()
                    .setExecutor(Executor { it.run() })
                    .setMinimumLoggingLevel(android.util.Log.DEBUG)
                    .build(),
            )
            WorkManager.getInstance(app)
        }

    @Test
    fun `deleteEverything cancels sync, wipes storage and requests server deletion`() {
        val prefs = app.getSharedPreferences("radar", Context.MODE_PRIVATE)
        prefs.edit()
            .putString(CvImportClient.PREFS_KEY, "http://127.0.0.1:${serverSocket.localPort}")
            .putString(CvImportClient.TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt("secret-token"))
            .putString(AuthClient.REFRESH_TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt("refresh-token"))
            .putBoolean("oled", true)
            .putString("timezone", "Asia/Tokyo")
            .apply()

        val dbFile = app.getDatabasePath("radar.db")
        dbFile.parentFile?.mkdirs()
        dbFile.writeText("SQLite format 3\u0000")

        val manager = workManager()
        manager.enqueueUniqueWork(
            "outbox_sync",
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<OutboxSyncWorker>().build(),
        )

        val vm = RadarViewModel(app)
        vm.deleteEverything()

        // viewModelScope runs on the Robolectric main looper; the wipe itself
        // hops to Dispatchers.IO, so drive both until the request lands.
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline &&
            (requestedPath.get() == null || prefs.contains(CvImportClient.TOKEN_PREFS_KEY))
        ) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        shadowOf(android.os.Looper.getMainLooper()).idle()

        assertEquals("/api/v1/privacy/deletion-request", requestedPath.get())
        assertEquals("Bearer secret-token", authorization.get())

        assertFalse(prefs.contains(CvImportClient.TOKEN_PREFS_KEY))
        assertFalse(prefs.contains(AuthClient.REFRESH_TOKEN_PREFS_KEY))
        assertNull(AuthTokenCrypto.keyProvider.getKey())
        assertFalse(prefs.getBoolean("oled", false))
        assertFalse(dbFile.exists())

        val infos = manager.getWorkInfosForUniqueWork("outbox_sync").get(10, TimeUnit.SECONDS)
        assertTrue(infos.all { it.state == WorkInfo.State.CANCELLED || it.state == WorkInfo.State.FAILED })

        assertEquals(Stage.ONBOARDING, vm.state.stage)
        assertEquals("", vm.state.apiAuthToken)
        assertEquals(ThemeChoice.SYSTEM, vm.state.theme)
    }
}
