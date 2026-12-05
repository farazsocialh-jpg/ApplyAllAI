package com.jobradar.core.audit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ExperienceMathTest {

    @Test
    fun `parse interval keeps month precision`() {
        val interval = ExperienceMath.parseInterval("2021-04", "2024-06")
        assertNotNull(interval)
        assertEquals(MonthIndex(2021, 4), interval!!.start)
        assertEquals(MonthIndex(2024, 6), interval.end)
    }

    @Test
    fun `overlapping roles are merged before counting months`() {
        val summary = ExperienceMath.summarize(
            listOf(
                ExperienceInterval(MonthIndex(2020, 1), MonthIndex(2021, 6)),
                ExperienceInterval(MonthIndex(2021, 3), MonthIndex(2022, 2)),
            ),
        )
        assertEquals(26, summary.totalMonths)
        assertEquals(1, summary.mergedIntervals.size)
    }

    @Test
    fun `gaps longer than six months are reported`() {
        val gaps = ExperienceMath.gaps(
            listOf(
                ExperienceInterval(MonthIndex(2018, 1), MonthIndex(2019, 1)),
                ExperienceInterval(MonthIndex(2020, 6), MonthIndex(2021, 6)),
            ),
        )
        assertEquals(1, gaps.size)
        assertEquals(16, gaps.first().months)
    }

    @Test
    fun `summarize exposes gaps as context not as a score penalty`() {
        val summary = ExperienceMath.summarize(
            listOf(
                ExperienceInterval(MonthIndex(2018, 1), MonthIndex(2019, 1)),
                ExperienceInterval(MonthIndex(2020, 6), MonthIndex(2021, 6)),
            ),
        )
        assertEquals(1, summary.gaps.size)
        assertEquals(16, summary.gaps.single().months)
        // The summary is informational; it carries no deduction or penalty field.
        assertEquals(2, summary.mergedIntervals.size)
    }

    @Test
    fun `short gaps are ignored`() {
        val gaps = ExperienceMath.gaps(
            listOf(
                ExperienceInterval(MonthIndex(2018, 1), MonthIndex(2019, 1)),
                ExperienceInterval(MonthIndex(2019, 4), MonthIndex(2020, 4)),
            ),
        )
        assertEquals(0, gaps.size)
    }
}
