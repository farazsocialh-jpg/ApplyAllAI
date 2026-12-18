package com.jobradar.app.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.contracts.RemoteScope
import com.jobradar.core.contracts.SponsorLicence
import com.jobradar.core.contracts.SponsorshipState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DiscoveryClientEligibilityTest {

    private lateinit var app: Application
    private lateinit var prefs: android.content.SharedPreferences
    private var server: ServerSocket? = null

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        prefs = app.getSharedPreferences("radar", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    @After
    fun tearDown() {
        runCatching { server?.close() }
        prefs.edit().clear().commit()
    }

    @Test
    fun `residence country is derived only from a clear stated location`() {
        assertEquals("QA", DiscoveryClient.residenceCountryFromLocation("Doha, Qatar"))
        assertEquals("GB", DiscoveryClient.residenceCountryFromLocation("London, UK"))
        assertEquals("DE", DiscoveryClient.residenceCountryFromLocation("Berlin, Germany"))
        assertEquals("IE", DiscoveryClient.residenceCountryFromLocation("ie"))
        assertNull(DiscoveryClient.residenceCountryFromLocation("Remote"))
        assertNull(DiscoveryClient.residenceCountryFromLocation(""))
        assertNull(DiscoveryClient.residenceCountryFromLocation(null))
    }

    @Test
    fun `search sends residence country and parses backend eligibility fields`() = runBlocking {
        val requestBody = AtomicReference("")
        val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        server = socket
        val serverThread = thread(isDaemon = true) {
            runCatching {
                socket.accept().use { client ->
                    val input = client.getInputStream()
                    val headers = StringBuilder()
                    while (!headers.endsWith("\r\n\r\n")) {
                        val b = input.read()
                        if (b < 0) break
                        headers.append(b.toChar())
                    }
                    val length = Regex("(?i)content-length:\\s*(\\d+)")
                        .find(headers.toString())?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    val body = ByteArray(length)
                    var read = 0
                    while (read < length) {
                        val n = input.read(body, read, length - read)
                        if (n < 0) break
                        read += n
                    }
                    requestBody.set(String(body, Charsets.UTF_8))
                    val response = """
                        {"listings":[{
                          "id":"job-9","title":"Data Engineer","job_url":"https://example.com/9",
                          "company":"Acme","location_text":"Remote - EMEA","work_mode":"remote",
                          "description":"Remote within EMEA. No visa sponsorship.",
                          "sponsorship":"NOT_PROVIDED","sponsor_licence":"LICENSED",
                          "remote_scope":"REGION","remote_countries":["gb","de"],"remote_region":"EMEA",
                          "eligibility":"NOT_ELIGIBLE",
                          "eligibility_evidence":[{"source":"posting_text","location":"description","quote":"no visa sponsorship"}],
                          "eligibility_blockers":["sponsorship_not_provided"]
                        }],"total":1}
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                    client.getOutputStream().write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                            "Content-Length: ${response.size}\r\nConnection: close\r\n\r\n").toByteArray(),
                    )
                    client.getOutputStream().write(response)
                    client.getOutputStream().flush()
                }
            }
        }

        prefs.edit()
            .putString(CvImportClient.PREFS_KEY, "http://127.0.0.1:${socket.localPort}")
            .commit()

        val result = DiscoveryClient.searchJobs(
            preferences = prefs,
            roles = listOf("Data Engineer"),
            country = "GB",
            needsSponsorship = true,
            allowHttp = true,
            residenceCountry = "QA",
        )
        serverThread.join(2_000)

        assertTrue("expected success, got $result", result is DiscoveryResult.Success)
        val listing = (result as DiscoveryResult.Success).listings.single()
        assertTrue(requestBody.get().contains("\"needs_sponsorship\":true"))
        assertTrue(requestBody.get().contains("\"residence_country\":\"QA\""))

        assertEquals(SponsorshipState.NOT_PROVIDED, listing.sponsorship)
        assertEquals(SponsorLicence.LICENSED, listing.sponsorLicence)
        assertEquals(RemoteScope.REGION, listing.remoteScope)
        assertEquals("EMEA", listing.remoteRegion)
        assertEquals(listOf("GB", "DE"), listing.remoteCountries)
        assertEquals(EligibilityState.NOT_ELIGIBLE, listing.eligibility)
        assertEquals(listOf("sponsorship_not_provided"), listing.eligibilityBlockers)
        assertTrue(listing.eligibilityEvidence.any { it.contains("no visa sponsorship") })
    }
}
