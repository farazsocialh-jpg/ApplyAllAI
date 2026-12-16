package com.jobradar.core.match

import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchScoringTest {

    private fun signals(
        rerank: Double = 0.8,
        skill: Double = 0.6,
        hours: Double = 0.0,
        preference: Double = 0.7,
    ) = MatchSignals(rerank, skill, hours, preference)

    @Test
    fun `blocked listing keeps its suitability score`() {
        val gates = HardGates(clearanceRequirementMet = false)
        val result = MatchScorer.score(gates, signals())
        assertFalse(result.eligible)
        // Gates are reported separately; the blended suitability score is preserved.
        val expected = 0.45 * 0.8 + 0.25 * 0.6 + 0.20 * 1.0 + 0.10 * 0.7
        assertEquals(expected, result.score, 1e-9)
        assertEquals((expected * 100).roundToInt(), result.percent)
        assertEquals(listOf("Security clearance not held"), result.blockers)
        assertEquals("Blocked: Security clearance not held", result.blockedBadge)
    }

    @Test
    fun `multiple blockers are named in the blocked badge`() {
        val gates = HardGates(
            eligibilityMet = false,
            eligibilityBlockers = listOf("sponsorship_not_provided"),
            languageRequirementMet = false,
        )
        val result = MatchScorer.score(gates, signals())
        assertFalse(result.eligible)
        assertEquals(
            "Blocked: No visa sponsorship, Language requirement not met",
            result.blockedBadge,
        )
        assertTrue(result.score > 0.0)
    }

    @Test
    fun `eligibility badge shows the backend reason code`() {
        val gates = HardGates(
            eligibilityMet = false,
            eligibilityBlockers = listOf("existing_work_authorisation_required"),
        )
        val result = MatchScorer.score(gates, signals())
        assertEquals(
            listOf("Existing work authorisation required"),
            result.blockers,
        )
        assertEquals("Blocked: Existing work authorisation required", result.blockedBadge)
    }

    @Test
    fun `eligibility badge joins several reason codes without duplicates`() {
        val gates = HardGates(
            eligibilityMet = false,
            eligibilityBlockers = listOf(
                "sponsorship_not_provided",
                "location_not_authorised",
                "sponsorship_not_provided",
            ),
        )
        assertEquals(
            listOf("No visa sponsorship, Location not authorised for you"),
            MatchScorer.score(gates, signals()).blockers,
        )
    }

    @Test
    fun `eligibility badge does not claim work authorisation when the reason differs`() {
        val gates = HardGates(
            eligibilityMet = false,
            eligibilityBlockers = listOf("below_salary_floor"),
        )
        val badge = MatchScorer.score(gates, signals()).blockedBadge
        assertEquals("Blocked: Salary below your floor", badge)
        assertFalse("badge must not mention work authorisation", badge!!.contains("authorisation"))
    }

    @Test
    fun `eligibility badge falls back when no reason code is stored`() {
        val result = MatchScorer.score(HardGates(eligibilityMet = false), signals())
        assertEquals(listOf("Eligibility rule not met"), result.blockers)
    }

    @Test
    fun `unknown reason code is shown readably and exclusion keeps its text`() {
        assertEquals("New rule", eligibilityReasonText("new_rule"))
        assertEquals("Excluded: php", eligibilityReasonText("excluded:php"))
        assertEquals("No visa sponsorship", eligibilityReasonText("SPONSORSHIP_NOT_PROVIDED"))
    }

    @Test
    fun `reason labels translate every code once and keep order`() {
        assertEquals(
            listOf("Work authorisation unknown", "Remote scope unknown", "New rule"),
            eligibilityReasonLabels(
                listOf(
                    "work_authorisation_unknown",
                    "remote_scope_unknown",
                    "work_authorisation_unknown",
                    " ",
                    "new_rule",
                ),
            ),
        )
    }

    @Test
    fun `unclear eligibility is not blocked`() {
        val gates = HardGates(
            eligibilityMet = true,
            eligibilityBlockers = listOf("work_authorisation_unknown"),
        )
        val result = MatchScorer.score(gates, signals())
        assertTrue(result.eligible)
        assertTrue(result.blockers.isEmpty())
        assertEquals(null, result.blockedBadge)
    }

    @Test
    fun `blend matches the calibrated formula`() {
        val weights = BlendWeights()
        val result = MatchScorer.score(HardGates(), signals(), weights)
        val expected = 0.45 * 0.8 + 0.25 * 0.6 + 0.20 * 1.0 + 0.10 * 0.7
        assertEquals(expected, result.score, 1e-9)
        assertEquals((expected * 100).roundToInt(), result.percent)
    }

    @Test
    fun `recency halves after fourteen days`() {
        assertEquals(336.0, MatchScorer.RECENCY_HALF_LIFE_HOURS, 1e-9)
        assertEquals(0.5, MatchScorer.recency(336.0), 1e-9)
        assertEquals(0.25, MatchScorer.recency(672.0), 1e-9)
        assertEquals(1.0, MatchScorer.recency(-5.0), 1e-9)
    }

    @Test
    fun `eligible listings have no blocked badge`() {
        val result = MatchScorer.score(HardGates(), signals())
        assertTrue(result.eligible)
        assertTrue(result.blockers.isEmpty())
        assertEquals(null, result.blockedBadge)
    }

    @Test
    fun `weights must sum to one`() {
        assertThrows(IllegalArgumentException::class.java) {
            BlendWeights(alpha = 0.50, beta = 0.25, gamma = 0.20, delta = 0.10)
        }
    }

    @Test
    fun `scores are clamped into the unit interval`() {
        val result = MatchScorer.score(HardGates(), signals(rerank = 4.0, skill = -1.0))
        assertTrue(result.score in 0.0..1.0)
        assertEquals(1.0, result.breakdown.rerank, 1e-9)
        assertEquals(0.0, result.breakdown.skill, 1e-9)
    }

    @Test
    fun `match dna bars stay in range`() {
        val dna = MatchDna(skills = 1.4, experience = 0.3, domain = -0.2)
        assertEquals(1f, dna.skillBar)
        assertEquals(0f, dna.domainBar)
    }
}
