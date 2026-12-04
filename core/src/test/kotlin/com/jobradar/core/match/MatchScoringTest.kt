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
    fun `blocked listing is gated to zero score`() {
        val gates = HardGates(clearanceRequirementMet = false)
        val result = MatchScorer.score(gates, signals())
        assertFalse(result.eligible)
        // Spec 1.5: Score = G_elig * [...] so blocked listings score 0.
        assertEquals(0.0, result.score, 1e-9)
        assertEquals(0, result.percent)
        assertEquals(listOf("Security clearance not held"), result.blockers)
        assertEquals("Blocked: Security clearance not held", result.blockedBadge)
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
    fun `recency halves after 72 hours`() {
        // Spec 1.5: gamma * exp(-ln(2)/72 * delta_t_hrs)
        assertEquals(0.5, MatchScorer.recency(72.0), 1e-9)
        assertEquals(0.25, MatchScorer.recency(144.0), 1e-9)
        assertEquals(1.0, MatchScorer.recency(-5.0), 1e-9)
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
