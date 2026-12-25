package com.jobradar.app.data

import com.jobradar.core.contracts.EligibilityState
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

    @Test
    fun `gcc nationalization eligibility tags reach the listing`() {
        val row = Json.parseToJsonElement(
            """{"id":"gcc-1","title":"HSE Engineer","company":"QatarEnergy","job_url":"https://example.invalid/gcc-1","location_text":"Doha, Qatar","eligibility":"UNCLEAR","eligibility_evidence":[{"source":"Qatarisation","quote":"Qatari nationals"}],"eligibility_blockers":["national_only:qatarisation"]}""",
        ).jsonObject

        val listing = DiscoveryClient.parseSearchListing(row)

        assertEquals(EligibilityState.UNCLEAR, listing?.eligibility)
        assertEquals(listOf("Qatarisation: \"Qatari nationals\""), listing?.eligibilityEvidence)
        assertEquals(listOf("national_only:qatarisation"), listing?.eligibilityBlockers)
    }

    @Test
    fun `linkedin guest html cards become listings`() {
        val html = """
            <li>
              <div class="base-card base-search-card job-search-card" data-entity-urn="urn:li:jobPosting:4367720525">
                <a class="base-card__full-link" href="https://qa.linkedin.com/jobs/view/data-analyst-at-qatarenergy-4367720525?refId=x&amp;trackingId=y"></a>
                <div class="base-search-card__info">
                  <h3 class="base-search-card__title">
                    Petroleum Data Analyst
                  </h3>
                  <h4 class="base-search-card__subtitle"><a>QatarEnergy</a></h4>
                  <span class="job-search-card__location">Doha, Qatar</span>
                  <time datetime="2026-12-24"></time>
                </div>
              </div>
            </li>
        """.trimIndent()

        val listings = DiscoveryClient.parseLinkedInGuestHtml(html, "Qatar")

        assertEquals(1, listings.size)
        val listing = listings.single()
        assertEquals("linkedin-guest-4367720525", listing.id)
        assertEquals("Petroleum Data Analyst", listing.title)
        assertEquals("QatarEnergy", listing.employer)
        assertEquals("Doha, Qatar", listing.location)
        assertTrue(listing.applyUrl.contains("refId=x&trackingId=y"))
        assertEquals("LinkedIn", listing.sourceName)
    }

    @Test
    fun `merge dedups by normalized url and employer title fingerprint`() {
        val primary = listing("hf-1", "Doha, Qatar", "Data Analyst").copy(
            employer = "QatarEnergy",
            applyUrl = "https://example.invalid/jobs/1?utm_source=hf",
        )
        val sameUrl = listing("li-1", "Doha, Qatar", "Data Analyst").copy(
            employer = "QatarEnergy",
            applyUrl = "https://example.invalid/jobs/1?refId=li",
        )
        val sameFingerprint = listing("li-2", "Doha, Qatar", "Data Analyst").copy(
            employer = "QatarEnergy",
            applyUrl = "https://other.invalid/jobs/2",
        )
        val fresh = listing("li-3", "Doha, Qatar", "HSE Engineer").copy(
            employer = "QatarEnergy",
            applyUrl = "https://other.invalid/jobs/3",
        )

        val merged = DiscoveryClient.mergeAndDedupListings(listOf(primary), listOf(sameUrl, sameFingerprint, fresh))

        assertEquals(listOf("hf-1", "li-3"), merged.map { it.id })
    }

    @Test
    fun `gcc remote targeting keeps qatar roles and hides unrelated ones`() {
        val qatarRemote = listing("r1", "Remote - Doha, Qatar", "Data Analyst").copy(remote = true, workMode = "remote")
        val berlinRemote = listing("r2", "Remote - Berlin, Germany", "Data Analyst").copy(remote = true, workMode = "remote")

        assertTrue(DiscoveryClient.targetsGccRemote(qatarRemote, "QA"))
        assertTrue(!DiscoveryClient.targetsGccRemote(berlinRemote, "QA"))
    }
}
