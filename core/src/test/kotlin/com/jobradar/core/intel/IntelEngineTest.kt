package com.jobradar.core.intel

import org.junit.Assert.assertEquals
import org.junit.Test

class IntelEngineTest {

    @Test
    fun `quantiles of an empty sample are zero`() {
        assertEquals(SalaryQuantiles(0, 0, 0, 0), IntelEngine.quantiles(emptyList()))
    }

    @Test
    fun `quantiles ignore non-positive salaries and use nearest rank`() {
        val q = IntelEngine.quantiles(listOf(0, -10, 500, 100, 400, 200, 300))
        assertEquals(5, q.sampleSize)
        assertEquals(200, q.p25)
        assertEquals(300, q.p50)
        assertEquals(400, q.p75)
    }

    @Test
    fun `quantiles of a single salary repeat it`() {
        assertEquals(SalaryQuantiles(1, 120, 120, 120), IntelEngine.quantiles(listOf(120)))
    }

    @Test
    fun `skill ROI counts newly unlocked jobs and median lift`() {
        val jobs = listOf(
            setOf("SQL") to 100,
            setOf("SQL", "Python") to 200,
            setOf("Java") to 300,
        )
        val result = IntelEngine.skillRoi(
            ownedSkills = emptySet(),
            jobSkillsAndSalaries = jobs,
            candidateSkill = " sql ",
        )
        assertEquals(" sql ", result.skill)
        assertEquals(1, result.unlockedJobs)
        assertEquals(100, result.deltaMedianSalary)
    }

    @Test
    fun `skill ROI is case insensitive and respects owned skills`() {
        val jobs = listOf(
            setOf("Python") to 100,
            setOf("Python", "SQL") to 300,
            setOf("SQL") to 200,
        )
        val result = IntelEngine.skillRoi(
            ownedSkills = setOf("PYTHON"),
            jobSkillsAndSalaries = jobs,
            candidateSkill = "SQL",
        )
        assertEquals(2, result.unlockedJobs)
        assertEquals(100, result.deltaMedianSalary)
    }

    @Test
    fun `skill ROI with no matching jobs reports no lift`() {
        val result = IntelEngine.skillRoi(
            ownedSkills = emptySet(),
            jobSkillsAndSalaries = listOf(setOf("Rust") to 150),
            candidateSkill = "Kotlin",
        )
        assertEquals(0, result.unlockedJobs)
        assertEquals(0, result.deltaMedianSalary)
    }
}
