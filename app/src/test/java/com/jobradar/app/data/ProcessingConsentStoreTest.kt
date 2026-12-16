package com.jobradar.app.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jobradar.core.contracts.ProcessingConsent
import com.jobradar.core.contracts.ProcessingMode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ProcessingConsentStoreTest {

    private lateinit var app: Application
    private lateinit var prefs: android.content.SharedPreferences
    private var server: ServerSocket? = null

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        prefs = app.getSharedPreferences("radar", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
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
    }

    @After
    fun tearDown() {
        runCatching { server?.close() }
        prefs.edit().clear().commit()
    }

    @Test
    fun `consent store starts denied and persists per-purpose grants`() {
        assertEquals(ProcessingConsent.DENY_ALL, ProcessingConsentStore.load(prefs))

        ProcessingConsentStore.grant(prefs, ProcessingMode.REMOTE_TAILORING)
        val loaded = ProcessingConsentStore.load(prefs)
        assertTrue(loaded.allows(ProcessingMode.REMOTE_TAILORING))
        assertFalse(loaded.allows(ProcessingMode.REMOTE_COVER_LETTER))

        ProcessingConsentStore.revoke(prefs, ProcessingMode.REMOTE_TAILORING)
        assertEquals(ProcessingConsent.DENY_ALL, ProcessingConsentStore.load(prefs))
    }

    @Test
    fun `remote processing switch grants every remote purpose and turning it off clears all`() {
        val on = ProcessingConsentStore.setRemoteProcessing(prefs, true)
        assertTrue(on.granted.containsAll(
            ProcessingMode.entries.filter { it != ProcessingMode.ON_DEVICE },
        ))
        assertTrue(ProcessingConsentStore.load(prefs).allows(ProcessingMode.REMOTE_CV_EXPORT))
        assertTrue(ProcessingConsentStore.load(prefs).allows(ProcessingMode.REMOTE_TAILORING))

        val off = ProcessingConsentStore.setRemoteProcessing(prefs, false)
        assertEquals(ProcessingConsent.DENY_ALL, off)
        assertEquals(ProcessingConsent.DENY_ALL, ProcessingConsentStore.load(prefs))
    }

    @Test
    fun `consent store ignores tampered values and on-device`() {
        prefs.edit()
            .putStringSet(
                ProcessingConsentStore.KEY,
                setOf("ON_DEVICE", "REMOTE_RESEARCH", "made-up"),
            )
            .commit()

        val loaded = ProcessingConsentStore.load(prefs)
        assertEquals(setOf(ProcessingMode.REMOTE_RESEARCH), loaded.granted)
        assertFalse(loaded.allows(ProcessingMode.REMOTE_CV_EXPORT))
        assertTrue(loaded.allows(ProcessingMode.ON_DEVICE))
    }

    @Test
    fun `remote calls fail closed without consent and send no network request`() = runBlocking {
        val accepted = AtomicBoolean(false)
        val socket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        server = socket
        socket.soTimeout = 600
        val serverThread = thread(isDaemon = true) {
            runCatching {
                socket.accept().use { client ->
                    accepted.set(true)
                    val reader = client.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    client.getOutputStream().write(
                        "HTTP/1.1 500 Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            .toByteArray(Charsets.UTF_8),
                    )
                    client.getOutputStream().flush()
                }
            }
        }

        prefs.edit()
            .putString(CvImportClient.PREFS_KEY, "http://127.0.0.1:${socket.localPort}")
            .putString(CvImportClient.TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt("token"))
            .commit()

        val deny = ProcessingConsent.DENY_ALL
        val tailoring = RemoteRadarClient.tailor(
            preferences = prefs,
            jobId = "job-1",
            jobDescription = "Looking for a data engineer",
            masterFacts = listOf("Built SQL reports"),
            allowHttp = true,
            consent = deny,
        )
        val export = RemoteRadarClient.cvExportPdf(
            preferences = prefs,
            resume = buildJsonObject { put("full_name", "Jane Doe") },
            templateId = "technical",
            allowHttp = true,
            consent = deny,
        )
        val cover = RemoteRadarClient.coverPdf(
            preferences = prefs,
            fullName = "Jane Doe",
            company = "Acme",
            role = "Data Engineer",
            paragraphs = listOf("Hello"),
            allowHttp = true,
            consent = deny,
        )
        val research = RemoteRadarClient.research(
            preferences = prefs,
            jobId = "job-1",
            companyDomain = "acme.com",
            contactName = "",
            contactRole = "",
            allowHttp = true,
            consent = deny,
        )
        val preferences = RemoteRadarClient.patchPreferences(
            preferences = prefs,
            patch = buildJsonObject { put("timezone", "UTC") },
            allowHttp = true,
            consent = deny,
        )

        listOf(tailoring, export, cover, research, preferences).forEach { outcome ->
            assertTrue("expected consent denial, got $outcome", outcome is RemoteOutcome.Error)
            assertTrue(
                "denial must name consent, got ${(outcome as RemoteOutcome.Error).message}",
                outcome.message.contains("consent"),
            )
        }
        serverThread.join(800)
        assertFalse("network must not be touched without consent", accepted.get())
    }
}
