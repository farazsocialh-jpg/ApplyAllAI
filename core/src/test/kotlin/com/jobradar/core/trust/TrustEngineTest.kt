package com.jobradar.core.trust

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustEngineTest {

    @Test
    fun `confirmed employer official listing and fresh activity is verified direct`() {
        val assessment = TrustEngine.evaluate(
            TrustDraft(
                employer = EmployerLegitimacy.CONFIRMED,
                listing = ListingAuthenticity.OFFICIAL_DIRECT,
                activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
                evidence = listOf("Careers page on the official domain", "ATS-issued posting ID"),
            ),
        )
        assertEquals(TrustStatus.VERIFIED_DIRECT, assessment.status)
        assertEquals(FeedVisibility.PROMINENT, assessment.visibility)
        assertTrue(assessment.inFeed)
        assertFalse(assessment.requiresOptIn)
    }

    @Test
    fun `corroborated board is verified board`() {
        val assessment = TrustEngine.evaluate(
            TrustDraft(
                employer = EmployerLegitimacy.PROBABLE,
                listing = ListingAuthenticity.CORROBORATED_BOARD,
                activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
            ),
        )
        assertEquals(TrustStatus.VERIFIED_BOARD_AGENCY, assessment.status)
        assertTrue(assessment.inFeed)
    }

    @Test
    fun `scam signal quarantines the listing`() {
        val assessment = TrustEngine.evaluate(
            TrustDraft(
                employer = EmployerLegitimacy.CONFIRMED,
                listing = ListingAuthenticity.OFFICIAL_DIRECT,
                activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
                scamSignals = setOf(ScamSignal.UPFRONT_FEE),
            ),
        )
        assertEquals(TrustStatus.QUARANTINED, assessment.status)
        assertEquals(FeedVisibility.HIDDEN_PENDING_REVIEW, assessment.visibility)
        assertFalse(assessment.inFeed)
    }

    @Test
    fun `closed listing stays in the tracker only`() {
        val assessment = TrustEngine.evaluate(
            TrustDraft(
                employer = EmployerLegitimacy.CONFIRMED,
                listing = ListingAuthenticity.OFFICIAL_DIRECT,
                activity = RecruitmentActivity.CLOSED,
            ),
        )
        assertEquals(TrustStatus.CLOSED_OR_REMOVED, assessment.status)
        assertEquals(FeedVisibility.TRACKER_ONLY, assessment.visibility)
        assertFalse(assessment.inFeed)
    }

    @Test
    fun `plausible listing needs an explicit opt in`() {
        val assessment = TrustEngine.evaluate(
            TrustDraft(
                employer = EmployerLegitimacy.PROBABLE,
                listing = ListingAuthenticity.PLAUSIBLE,
                activity = RecruitmentActivity.PUBLISHED_ACTIVITY_UNKNOWN,
            ),
        )
        assertEquals(TrustStatus.PLAUSIBLE, assessment.status)
        assertEquals(FeedVisibility.OPT_IN_WITH_CAUTION, assessment.visibility)
        assertTrue(assessment.requiresOptIn)
    }

    @Test
    fun `all three trust axes combine deterministically`() {
        val base = TrustDraft(
            employer = EmployerLegitimacy.CONFIRMED,
            listing = ListingAuthenticity.OFFICIAL_DIRECT,
            activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
        )
        assertEquals(TrustStatus.VERIFIED_DIRECT, TrustEngine.evaluate(base).status)

        val staleActivity = TrustEngine.evaluate(base.copy(activity = RecruitmentActivity.STALE))
        assertEquals(TrustStatus.UNCERTAIN, staleActivity.status)
        assertEquals(FeedVisibility.RESTRICTED, staleActivity.visibility)

        val unverifiedListing = TrustEngine.evaluate(base.copy(listing = ListingAuthenticity.UNVERIFIED))
        assertEquals(TrustStatus.UNCERTAIN, unverifiedListing.status)

        val unknownEmployer = TrustEngine.evaluate(base.copy(employer = EmployerLegitimacy.UNKNOWN))
        assertEquals(TrustStatus.UNCERTAIN, unknownEmployer.status)
    }

    @Test
    fun `unknown signals stay restricted`() {
        val assessment = TrustEngine.evaluate(
            TrustDraft(
                employer = EmployerLegitimacy.UNKNOWN,
                listing = ListingAuthenticity.UNVERIFIED,
                activity = RecruitmentActivity.STALE,
            ),
        )
        assertEquals(TrustStatus.UNCERTAIN, assessment.status)
        assertEquals(FeedVisibility.RESTRICTED, assessment.visibility)
        assertFalse(assessment.inFeed)
    }
}
