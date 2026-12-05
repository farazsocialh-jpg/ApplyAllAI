package com.jobradar.core.fractional

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FractionalEngineTest {

    private fun engagement(
        id: String = "e1",
        hours: Double = 10.0,
        industry: String = "",
        product: String = "",
        exclusive: Boolean = false,
    ) = FractionalEngagement(
        id = id,
        clientName = "Client $id",
        weeklyHours = hours,
        industry = industry,
        product = product,
        exclusive = exclusive,
    )

    @Test
    fun `capacity applies the fifteen percent buffer`() {
        val summary = FractionalEngine.capacity(
            budgetHours = 40.0,
            engagements = listOf(
                engagement(id = "a", hours = 10.0),
                engagement(id = "b", hours = 20.0),
            ),
        )
        assertEquals(1.15, FractionalEngine.BUFFER_MULTIPLIER, 0.0)
        assertEquals(40.0, summary.budgetHours, 0.0)
        assertEquals(34.5, summary.bufferedCommittedHours, 0.0001)
        assertEquals(5.5, summary.remainingHours, 0.0001)
        assertFalse(summary.overCapacity)
    }

    @Test
    fun `capacity flags over capacity and ignores negative hours`() {
        val summary = FractionalEngine.capacity(
            budgetHours = 10.0,
            engagements = listOf(
                engagement(id = "negative", hours = -5.0),
                engagement(id = "real", hours = 9.0),
            ),
        )
        assertEquals(9.0 * FractionalEngine.BUFFER_MULTIPLIER, summary.bufferedCommittedHours, 0.0001)
        assertEquals(10.0 - 9.0 * FractionalEngine.BUFFER_MULTIPLIER, summary.remainingHours, 0.0001)
        assertTrue(summary.overCapacity)
    }

    @Test
    fun `capacity with no engagements leaves the whole budget`() {
        val summary = FractionalEngine.capacity(budgetHours = 25.0, engagements = emptyList())
        assertEquals(0.0, summary.bufferedCommittedHours, 0.0)
        assertEquals(25.0, summary.remainingHours, 0.0)
        assertFalse(summary.overCapacity)
    }

    @Test
    fun `reviewConflict reports no conflict when nothing overlaps`() {
        val verdict = FractionalEngine.reviewConflict(
            candidate = engagement(industry = "Fintech", product = "Payments"),
            active = listOf(engagement(industry = "Health", product = "Scheduling")),
        )
        assertEquals(ConflictVerdict.NO_CONFLICT, verdict)
    }

    @Test
    fun `reviewConflict flags a matching industry and product for review`() {
        val verdict = FractionalEngine.reviewConflict(
            candidate = engagement(industry = "Fintech", product = "Payments"),
            active = listOf(engagement(industry = "fintech", product = "payments")),
        )
        assertEquals(ConflictVerdict.POTENTIAL_REVIEW, verdict)
    }

    @Test
    fun `reviewConflict needs both industry and product to match`() {
        assertEquals(
            ConflictVerdict.NO_CONFLICT,
            FractionalEngine.reviewConflict(
                candidate = engagement(industry = "Fintech", product = "Payments"),
                active = listOf(engagement(industry = "Fintech", product = "Lending")),
            ),
        )
        assertEquals(
            ConflictVerdict.NO_CONFLICT,
            FractionalEngine.reviewConflict(
                candidate = engagement(industry = "", product = "Payments"),
                active = listOf(engagement(industry = "", product = "Payments")),
            ),
        )
    }

    @Test
    fun `reviewConflict is explicit when either side is exclusive`() {
        assertEquals(
            ConflictVerdict.EXPLICIT_CONFLICT,
            FractionalEngine.reviewConflict(
                candidate = engagement(exclusive = true),
                active = emptyList(),
            ),
        )
        assertEquals(
            ConflictVerdict.EXPLICIT_CONFLICT,
            FractionalEngine.reviewConflict(
                candidate = engagement(),
                active = listOf(engagement(exclusive = true)),
            ),
        )
    }
}
