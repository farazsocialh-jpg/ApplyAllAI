package com.jobradar.core.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasonScopedFeedbackTest {

    private val weights = mapOf(
        "kotlin" to 0.4,
        "salary" to 0.1,
        "location" to -0.2,
        "remote" to 0.3,
    )

    @Test
    fun `positive feedback adjusts only tokens tied to the reason`() {
        val updated = ReasonScopedFeedback.update(
            weights,
            reason = "Salary",
            tokens = listOf("salary", "compensation", "kotlin"),
            positive = true,
        )
        assertEquals(0.3, updated["salary"]!!, 1e-9)
        assertEquals(0.2, updated["compensation"]!!, 1e-9)
        assertEquals(0.4, updated["kotlin"]!!, 1e-9)
        assertEquals(-0.2, updated["location"]!!, 1e-9)
        assertEquals(0.3, updated["remote"]!!, 1e-9)
    }

    @Test
    fun `negative feedback decreases only reason scoped tokens`() {
        val updated = ReasonScopedFeedback.update(
            weights,
            reason = "Location",
            tokens = listOf("location", "remote", "kotlin"),
            positive = false,
        )
        assertEquals(-0.4, updated["location"]!!, 1e-9)
        assertEquals(0.1, updated["remote"]!!, 1e-9)
        assertEquals(0.4, updated["kotlin"]!!, 1e-9)
        assertEquals(0.1, updated["salary"]!!, 1e-9)
    }

    @Test
    fun `weights stay bounded after repeated feedback`() {
        val lifted = ReasonScopedFeedback.update(
            mapOf("salary" to ReasonScopedFeedback.MAX_WEIGHT),
            "Salary",
            listOf("salary"),
            positive = true,
        )
        assertEquals(ReasonScopedFeedback.MAX_WEIGHT, lifted["salary"]!!, 1e-9)

        val dropped = ReasonScopedFeedback.update(
            mapOf("salary" to ReasonScopedFeedback.MIN_WEIGHT),
            "Salary",
            listOf("salary"),
            positive = false,
        )
        assertEquals(ReasonScopedFeedback.MIN_WEIGHT, dropped["salary"]!!, 1e-9)
    }

    @Test
    fun `an unrelated or empty reason is a no-op`() {
        val unrelated = ReasonScopedFeedback.update(weights, "Duplicate", listOf("kotlin", "salary"), true)
        assertEquals(weights, unrelated)

        val empty = ReasonScopedFeedback.update(weights, "", listOf("kotlin", "salary"), true)
        assertEquals(weights, empty)
        assertNotEquals(weights, ReasonScopedFeedback.update(weights, "Salary", listOf("salary"), true))
    }

    @Test
    fun `reason vocabulary handles case and multi word variants`() {
        assertEquals(
            setOf("work", "mode", "remote", "hybrid", "onsite", "on-site"),
            ReasonScopedFeedback.reasonTokens("WORK MODE"),
        )
        val updated = ReasonScopedFeedback.update(
            weights,
            reason = "Work mode",
            tokens = listOf("Remote", "Hybrid", "kotlin"),
            positive = false,
        )
        assertEquals(0.1, updated["remote"]!!, 1e-9)
        assertEquals(-0.2, updated["hybrid"]!!, 1e-9)
        assertEquals(0.4, updated["kotlin"]!!, 1e-9)
    }

    @Test
    fun `several feedbacks fold in order`() {
        val start = mapOf("salary" to 0.0)
        val feedbacks = listOf(
            ReasonScopedFeedback.Feedback("Salary", setOf("salary"), true),
            ReasonScopedFeedback.Feedback("Salary", setOf("salary"), false),
        )
        assertEquals(start, ReasonScopedFeedback.apply(start, feedbacks))
        assertTrue(ReasonScopedFeedback.apply(start, feedbacks.take(1))["salary"]!! > 0.0)
    }
}
