package com.jobradar.app.data

import com.jobradar.core.contracts.RemoteScope
import com.jobradar.core.trust.EmployerLegitimacy
import com.jobradar.core.trust.ListingAuthenticity
import com.jobradar.core.trust.RecruitmentActivity
import com.jobradar.core.trust.TrustDraft
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/**
 * Pure parsing and derivation tests for [DiscoveryClient]. The network calls
 * (shard GET, public feeds) are not exercised here.
 */
class DiscoveryClientTest {

    private fun gzip(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return out.toByteArray()
    }

    private fun listing(id: String, location: String, title: String = "Data Analyst") = Listing(
        id = id,
        title = title,
        employer = "Acme",
        location = location,
        remote = false,
        employmentType = "Full-Time",
        salaryMin = null,
        salaryMax = null,
        description = "$title at Acme",
        skills = emptyList(),
        postedHoursAgo = 2.0,
        sourceTier = 2,
        sourceLabel = "hf_catalog",
        applyUrl = "https://example.invalid/$id",
        trust = TrustDraft(
            employer = EmployerLegitimacy.PROBABLE,
            listing = ListingAuthenticity.PLAUSIBLE,
            activity = RecruitmentActivity.PUBLISHED_ACTIVITY_UNKNOWN,
            evidence = listOf("test"),
        ),
    )

    @Test
    fun `gzip shard parses listings, dedupes ids and keeps the stated total`() {
        val body = """
            {"total":2,"listings":[
              {"id":"a","title":"Data Analyst","company":"Acme","job_url":"https://example.invalid/a","location_text":"Doha, Qatar"},
              {"id":"a","title":"Data Analyst","company":"Acme","job_url":"https://example.invalid/a","location_text":"Doha, Qatar"},
              {"id":"b","title":"No URL row","company":"Acme","location_text":"Doha, Qatar"}
            ]}
        """.trimIndent()

        val (listings, total) = DiscoveryClient.parseGzipShard(gzip(body))

        assertEquals(1, listings.size)
        assertEquals(2, total)
        assertEquals("Doha, Qatar", listings.single().location)
    }

    @Test
    fun `shard row without a total falls back to the listing count`() {
        val body = """
            {"listings":[{"id":"a","title":"Data Analyst","company":"Acme","job_url":"https://example.invalid/a","location_text":"Berlin"}]}
        """.trimIndent()

        val (listings, total) = DiscoveryClient.parseGzipShard(gzip(body))

        assertEquals(1, listings.size)
        assertEquals(1, total)
    }

    @Test
    fun `search row maps work mode from the location text`() {
        val row = Json.parseToJsonElement(
            """{"id":"a","title":"Data Analyst","company":"Acme","job_url":"https://example.invalid/a","location_text":"Remote - Europe"}""",
        ).jsonObject

        val listing = DiscoveryClient.parseSearchListing(row)

        assertEquals("remote", listing?.workMode)
        assertTrue(listing?.remote == true)
    }

    @Test
    fun `search row without a job url is rejected`() {
        val row = Json.parseToJsonElement(
            """{"id":"a","title":"Data Analyst","company":"Acme","location_text":"Doha"}""",
        ).jsonObject

        assertNull(DiscoveryClient.parseSearchListing(row))
    }

    @Test
    fun `explore row with worldwide wording is worldwide remote`() {
        val row = Json.parseToJsonElement(
            """{"title":"Engineer","apply_url":"https://example.invalid/e","company":"Acme","location":"Remote - Worldwide","remote":true}""",
        ).jsonObject

        val listing = DiscoveryClient.parseExploreListing(row)

        assertEquals(RemoteScope.WORLDWIDE, listing?.remoteScope)
        assertEquals("Acme", listing?.employer)
    }

    @Test
    fun `residence country comes from the stated location`() {
        assertEquals("GB", DiscoveryClient.residenceCountryFromLocation("London, United Kingdom"))
        assertEquals("QA", DiscoveryClient.residenceCountryFromLocation("Doha, QA"))
        assertNull(DiscoveryClient.residenceCountryFromLocation("Remote"))
    }

    @Test
    fun `cities come from the shard locations, not a fixed list`() {
        val rows = listOf(
            listing("a", "Doha, Qatar"),
            listing("b", "Doha"),
            listing("c", "Al Wakrah, Qatar"),
            listing("d", "Remote"),
            listing("e", "Qatar"),
        )

        val cities = DiscoveryClient.citiesFromListings(rows, "QA")

        assertEquals(listOf("Al Wakrah", "Doha"), cities.map { it.name })
        assertEquals("QA", cities.first().countryCode)
        assertEquals("Qatar", cities.first().countryName)
    }

    @Test
    fun `city query filters the derived names`() {
        val rows = listOf(listing("a", "Doha, Qatar"), listing("b", "Al Wakrah, Qatar"))

        assertEquals(
            listOf("Al Wakrah"),
            DiscoveryClient.citiesFromListings(rows, "QA", "wak").map { it.name },
        )
    }

    @Test
    fun `city derivation needs a country code`() {
        assertTrue(DiscoveryClient.citiesFromListings(listOf(listing("a", "Doha")), "").isEmpty())
    }

    @Test
    fun `discovery client decodes native and stringified skill arrays`() {
        val nativeRow = Json.parseToJsonElement(
            """{"id":"a","title":"Data Analyst","company":"Acme","job_url":"https://example.invalid/a","location_text":"Berlin","required_skills_json":["excel","sql"],"preferred_skills_json":["tableau"],"domain_tags_json":["finance"]}""",
        ).jsonObject
        val nativeListing = DiscoveryClient.parseSearchListing(nativeRow)

        assertEquals(listOf("excel", "sql"), nativeListing?.requiredSkills)
        assertEquals(listOf("tableau"), nativeListing?.preferredSkills)
        assertEquals(listOf("finance"), nativeListing?.domainTags)

        val stringifiedRow = Json.parseToJsonElement(
            """{"id":"b","title":"Data Analyst","company":"Acme","job_url":"https://example.invalid/b","location_text":"Berlin","required_skills_json":"[\"excel\",\"sql\"]","preferred_skills_json":"[\"tableau\"]","domain_tags_json":"[\"finance\"]"}""",
        ).jsonObject
        val stringifiedListing = DiscoveryClient.parseSearchListing(stringifiedRow)

        assertEquals(listOf("excel", "sql"), stringifiedListing?.requiredSkills)
        assertEquals(listOf("tableau"), stringifiedListing?.preferredSkills)
        assertEquals(listOf("finance"), stringifiedListing?.domainTags)
    }
}
