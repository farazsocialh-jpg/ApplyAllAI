package com.jobradar.app.ui.feed

import com.jobradar.app.data.Listing
import com.jobradar.app.data.RankedListing
import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.match.MatchDna
import com.jobradar.core.match.MatchResult
import com.jobradar.core.match.MatchScore
import com.jobradar.core.match.MatchStatus
import com.jobradar.core.match.MatchTier
import com.jobradar.core.match.MatchBreakdown
import com.jobradar.core.trust.EmployerLegitimacy
import com.jobradar.core.trust.FeedVisibility
import com.jobradar.core.trust.ListingAuthenticity
import com.jobradar.core.trust.RecruitmentActivity
import com.jobradar.core.trust.TrustAssessment
import com.jobradar.core.trust.TrustDraft
import com.jobradar.core.trust.TrustStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchedTabMatchResultTest {

    private fun ranked(
        id: String,
        result: MatchResult,
        freshnessDays: Int = 1,
        skillHits: List<String> = emptyList(),
    ): RankedListing {
        val listing = Listing(
            id = id,
            title = "Data Analyst",
            employer = "Acme",
            location = "Doha",
            remote = false,
            employmentType = "Full-Time",
            salaryMin = null,
            salaryMax = null,
            description = "",
            skills = emptyList(),
            postedHoursAgo = freshnessDays * 24.0,
            sourceTier = 1,
            sourceLabel = "Greenhouse",
            sourceName = "Greenhouse",
            applyUrl = "https://example.com/$id",
            freshnessDays = freshnessDays,
            trust = TrustDraft(
                employer = EmployerLegitimacy.PROBABLE,
                listing = ListingAuthenticity.PLAUSIBLE,
                activity = RecruitmentActivity.PUBLISHED_ACTIVITY_UNKNOWN,
            ),
        )
        return RankedListing(
            listing = listing,
            score = MatchScore(0.5, true, emptyList(), MatchBreakdown(0.5, 0.5, 0.5, 0.5)),
            trust = TrustAssessment(
                status = TrustStatus.PLAUSIBLE,
                visibility = FeedVisibility.OPT_IN_WITH_CAUTION,
                requiresOptIn = true,
                evidence = emptyList(),
                blockers = emptyList(),
            ),
            dna = MatchDna(0.5, 0.5, 0.5),
            whyMatch = "",
            skillHits = skillHits,
            matchResult = result,
        )
    }

    private fun scored(
        score: Int?,
        status: MatchStatus = MatchStatus.SCORED,
        tier: MatchTier = if (score == null) MatchTier.SCORE_UNAVAILABLE else MatchTier.GOOD_FIT,
    ) = MatchResult(
        status = status,
        overallScore = score,
        tier = tier,
        skillsScore = score,
        experienceScore = score,
        domainScore = score,
        eligibility = EligibilityState.UNCLEAR,
    )

    @Test
    fun `low fit jobs stay out of matched`() {
        val feed = listOf(
            ranked("low", scored(27, tier = MatchTier.LOW_FIT)),
            ranked("possible", scored(55)),
        )
        val result = filterJobs(
            feed = feed,
            tab = JobsTab.MATCHED,
            filter = JobFilterState(),
            targetTitles = listOf("Data Analyst"),
            reviewedIds = emptySet(),
            strictEligibility = false,
            sort = JobsSort.BEST_MATCH,
        )
        assertEquals(listOf("possible"), result.map { it.listing.id })
    }

    @Test
    fun `unparsed jobs with skill evidence stay at the bottom of matched`() {
        val feed = listOf(
            ranked(
                "unparsed",
                scored(null, MatchStatus.UNPARSED),
                freshnessDays = 1,
                skillHits = listOf("sql"),
            ),
            ranked("low", scored(55), freshnessDays = 2),
            ranked("high", scored(88), freshnessDays = 2),
        )
        val result = filterJobs(
            feed = feed,
            tab = JobsTab.MATCHED,
            filter = JobFilterState(),
            targetTitles = listOf("Data Analyst"),
            reviewedIds = emptySet(),
            strictEligibility = false,
            sort = JobsSort.BEST_MATCH,
        )
        assertEquals(listOf("high", "low", "unparsed"), result.map { it.listing.id })
    }

    @Test
    fun `unparsed title-only match stays out of matched`() {
        val feed = listOf(
            ranked("title-only", scored(null, MatchStatus.UNPARSED)),
            ranked("high", scored(88)),
        )
        val result = filterJobs(
            feed = feed,
            tab = JobsTab.MATCHED,
            filter = JobFilterState(),
            targetTitles = listOf("Data Analyst"),
            reviewedIds = emptySet(),
            strictEligibility = false,
            sort = JobsSort.BEST_MATCH,
        )
        assertEquals(listOf("high"), result.map { it.listing.id })
    }

    @Test
    fun `weak match helper flags low fit and low score only`() {
        assertTrue(ranked("low", scored(27, tier = MatchTier.LOW_FIT)).isWeakMatch())
        assertTrue(ranked("forty", scored(39)).isWeakMatch())
        assertTrue(!ranked("good", scored(55)).isWeakMatch())
        assertTrue(!ranked("unparsed", scored(null, MatchStatus.UNPARSED)).isWeakMatch())
    }

    @Test
    fun `minimum match filter reads MatchResult and excludes unparsed`() {
        val feed = listOf(
            ranked("unparsed", scored(null, MatchStatus.UNPARSED)),
            ranked("fifty", scored(50)),
            ranked("eighty", scored(80)),
        )
        val result = filterJobs(
            feed = feed,
            tab = JobsTab.MATCHED,
            filter = JobFilterState(minMatch = 60),
            targetTitles = listOf("Data Analyst"),
            reviewedIds = emptySet(),
            strictEligibility = false,
            sort = JobsSort.BEST_MATCH,
        )
        assertEquals(listOf("eighty"), result.map { it.listing.id })
        assertTrue(result.all { !it.matchResult.isUnparsed })
    }
}
