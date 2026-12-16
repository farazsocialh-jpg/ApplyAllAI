package com.jobradar.app.data

import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.contracts.SponsorshipState
import com.jobradar.core.trust.EmployerLegitimacy
import com.jobradar.core.trust.ListingAuthenticity
import com.jobradar.core.trust.RecruitmentActivity
import com.jobradar.core.trust.TrustDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Android ranker must consume the backend eligibility decision, not guess. */
class RadarRankerEligibilityTest {

    private val persona = Persona(
        id = "p-1",
        name = "Data",
        targetTitles = listOf("Data Engineer"),
        seniority = "senior",
        location = "Doha",
        workMode = "remote",
        employmentTypes = setOf("Full-Time"),
        salaryFloor = null,
        demandSkills = listOf("SQL", "Python"),
    )

    private val profile = Profile(
        fullName = "Jane Doe",
        contactEmail = "jane@example.com",
        bullets = listOf("Built SQL pipelines with Python"),
        persona = persona,
        skills = listOf("SQL", "Python"),
        languages = listOf("English"),
        needsSponsorship = true,
        holdsLicense = false,
        holdsClearance = false,
    )

    private fun listing(
        eligibility: EligibilityState,
        blockers: List<String>,
    ) = Listing(
        id = "job-1",
        title = "Senior Data Engineer",
        employer = "Acme",
        location = "Remote",
        remote = true,
        workMode = "remote",
        employmentType = "Full-Time",
        salaryMin = null,
        salaryMax = null,
        description = "Build SQL pipelines with Python.",
        skills = listOf("SQL", "Python"),
        postedHoursAgo = 1.0,
        sourceTier = 1,
        sourceLabel = "ats_greenhouse",
        applyUrl = "https://example.com/jobs/1",
        trust = TrustDraft(
            employer = EmployerLegitimacy.CONFIRMED,
            listing = ListingAuthenticity.OFFICIAL_DIRECT,
            activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
        ),
        sponsorship = SponsorshipState.NOT_PROVIDED,
        eligibility = eligibility,
        eligibilityBlockers = blockers,
    )

    private fun rankOne(listing: Listing) = RadarRanker.rank(
        listings = listOf(listing),
        persona = persona,
        profile = profile,
        search = "",
        filter = FeedFilter.ALL,
        showPlausible = true,
    ).single()

    @Test
    fun `not eligible listing is blocked with the backend reason`() {
        val ranked = rankOne(listing(EligibilityState.NOT_ELIGIBLE, listOf("sponsorship_not_provided")))
        assertFalse(ranked.score.eligible)
        assertEquals(listOf("No visa sponsorship"), ranked.score.blockers)
        assertEquals("Blocked: No visa sponsorship", ranked.score.blockedBadge)
        assertTrue(ranked.whyMatch.contains("Blocked: No visa sponsorship"))
    }

    @Test
    fun `unclear eligibility stays unblocked`() {
        val ranked = rankOne(listing(EligibilityState.UNCLEAR, listOf("work_authorisation_unknown")))
        assertTrue(ranked.score.eligible)
        assertTrue(ranked.score.blockers.isEmpty())
        assertEquals(null, ranked.score.blockedBadge)
    }

    @Test
    fun `eligible listing has no blocked badge`() {
        val ranked = rankOne(listing(EligibilityState.ELIGIBLE, emptyList()))
        assertTrue(ranked.score.eligible)
        assertEquals(null, ranked.score.blockedBadge)
    }
}
