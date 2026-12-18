package com.jobradar.app.data

import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.contracts.RemoteScope
import com.jobradar.core.contracts.SponsorLicence
import com.jobradar.core.contracts.SponsorshipState
import com.jobradar.core.trust.EmployerLegitimacy
import com.jobradar.core.trust.ListingAuthenticity
import com.jobradar.core.trust.RecruitmentActivity
import com.jobradar.core.trust.TrustDraft
import org.junit.Assert.assertEquals
import org.junit.Test

/** Contract fields must survive the Room cache round trip. */
class ListingContractPersistenceTest {

    private fun sample() = Listing(
        id = "job-1",
        title = "Senior Data Engineer",
        employer = "Acme",
        location = "London",
        remote = true,
        workMode = "remote",
        employmentType = "Full-Time",
        salaryMin = 70_000,
        salaryMax = 90_000,
        salaryCurrency = "GBP",
        description = "Build pipelines",
        skills = listOf("python", "sql"),
        postedHoursAgo = 3.0,
        sourceTier = 1,
        sourceLabel = "ats_greenhouse",
        applyUrl = "https://example.com/jobs/1",
        trust = TrustDraft(
            employer = EmployerLegitimacy.CONFIRMED,
            listing = ListingAuthenticity.OFFICIAL_DIRECT,
            activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
        ),
        sponsorship = SponsorshipState.PROVIDED,
        sponsorLicence = SponsorLicence.LICENSED,
        remoteScope = RemoteScope.COUNTRY,
        remoteCountries = listOf("GB", "IE"),
        eligibility = EligibilityState.ELIGIBLE,
        eligibilityEvidence = listOf("posting states visa support", "country GB"),
        eligibilityBlockers = listOf("remote_scope_unknown"),
        firstSeenAt = "2026-12-01T10:00:00Z",
        lastVerifiedAt = "2026-12-10T10:00:00Z",
    )

    @Test
    fun `contract fields survive cache round trip`() {
        val original = sample()
        val restored = ListingCacheEntity.fromListing(original).toListing()

        assertEquals(original.salaryCurrency, restored.salaryCurrency)
        assertEquals(original.sponsorship, restored.sponsorship)
        assertEquals(original.sponsorLicence, restored.sponsorLicence)
        assertEquals(original.remoteScope, restored.remoteScope)
        assertEquals(original.remoteCountries, restored.remoteCountries)
        assertEquals(original.eligibility, restored.eligibility)
        assertEquals(original.eligibilityEvidence, restored.eligibilityEvidence)
        assertEquals(original.eligibilityBlockers, restored.eligibilityBlockers)
        assertEquals(original.firstSeenAt, restored.firstSeenAt)
        assertEquals(original.lastVerifiedAt, restored.lastVerifiedAt)
    }

    @Test
    fun `unknown stored values fall back to neutral states`() {
        val entity = ListingCacheEntity(
            id = "job-2",
            title = "Analyst",
            employer = "Acme",
            location = "Remote",
            remote = true,
            employmentType = "Full-Time",
            description = "desc",
            applyUrl = "https://example.com/jobs/2",
            sponsorshipState = "YES_PLEASE",
            remoteScope = "PLANET",
            eligibilityState = "PROBABLY",
        )
        val listing = entity.toListing()

        assertEquals(SponsorshipState.UNKNOWN, listing.sponsorship)
        assertEquals(RemoteScope.UNCLEAR, listing.remoteScope)
        assertEquals(EligibilityState.UNCLEAR, listing.eligibility)
    }

    @Test
    fun `defaults stay neutral`() {
        val entity = ListingCacheEntity(
            id = "job-3",
            title = "Analyst",
            employer = "Acme",
            location = "Remote",
            remote = true,
            employmentType = "Full-Time",
            description = "desc",
            applyUrl = "https://example.com/jobs/3",
        )
        val listing = entity.toListing()

        assertEquals(SponsorshipState.UNKNOWN, listing.sponsorship)
        assertEquals(EligibilityState.UNCLEAR, listing.eligibility)
        assertEquals(null, listing.firstSeenAt)
        assertEquals(null, listing.lastVerifiedAt)
    }
}
