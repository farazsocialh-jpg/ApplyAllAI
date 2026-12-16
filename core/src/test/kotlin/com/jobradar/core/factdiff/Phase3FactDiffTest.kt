package com.jobradar.core.factdiff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3FactDiffTest {

    private val source = listOf(
        "Reduced checkout latency by 40% for 2M sessions",
        "Migrated billing to Kafka in 2023",
        "Led a team of 6 engineers across two squads",
    )

    @Test
    fun `the contract has eighteen claim categories and four statuses`() {
        assertEquals(18, ClaimCategory.entries.size)
        assertEquals(18, ClaimCategory.entries.map { it.label }.distinct().size)
        assertEquals(
            setOf("SUPPORTED", "UNSUPPORTED", "AMBIGUOUS", "CONTRADICTED"),
            ClaimStatus.entries.map { it.name }.toSet(),
        )
    }

    @Test
    fun `claims are classified into the strategic categories`() {
        fun categoryOf(text: String, value: String): ClaimCategory =
            ClaimExtractor.claims(text).first { it.value == value }.category

        assertEquals(ClaimCategory.PERCENTAGE, categoryOf("Reduced latency by 40%", "40%"))
        assertEquals(ClaimCategory.SCOPE_SCALE, categoryOf("Served 2M sessions", "2M"))
        assertEquals(ClaimCategory.FINANCIAL_VALUE, categoryOf("Managed a $2M budget", "$2M"))
        assertEquals(ClaimCategory.TEAM_SIZE, categoryOf("Led a team of 6 engineers", "6"))
        assertEquals(ClaimCategory.EMPLOYMENT_PERIOD, categoryOf("Worked 2021–2023", "2021"))
        assertEquals(ClaimCategory.TECHNICAL_SKILL, categoryOf("Built services in Kotlin", "Kotlin"))
        assertEquals(ClaimCategory.TOOL, categoryOf("Deployed on AWS", "AWS"))
        assertEquals(ClaimCategory.EMPLOYER_NAME, categoryOf("Worked at Globex", "Globex"))
        assertEquals(ClaimCategory.EDUCATION, categoryOf("BSc Computer Science", "BSc"))
        assertEquals(ClaimCategory.CERTIFICATION, categoryOf("PMP certification", "PMP"))
        assertEquals(ClaimCategory.JOB_TITLE, categoryOf("Senior Engineer", "Engineer"))
        assertEquals(ClaimCategory.LEADERSHIP, categoryOf("Led the billing migration", "Led"))
        assertEquals(ClaimCategory.BUSINESS_IMPACT, categoryOf("Cut latency by 30ms", "30ms"))
        assertEquals(ClaimCategory.ACHIEVEMENT, categoryOf("Won Hackathon", "Hackathon"))
        assertEquals(ClaimCategory.CAUSAL, ClaimExtractor.causalConnector("Cut latency because of caching")?.let {
            ClaimCategory.CAUSAL
        })
        assertEquals(ClaimCategory.DATE, categoryOf("Joined in 2023", "2023"))
        assertEquals(ClaimCategory.NUMBER, categoryOf("Handled 250 tickets", "250"))
        assertEquals(ClaimCategory.PROJECT_OWNERSHIP, categoryOf("Built Billing Platform", "Platform"))
    }

    @Test
    fun `accepted claims carry status and source evidence ids`() {
        val result = FactDiffGuard.verify(
            "Reduced checkout latency by 40% for 2M sessions",
            source,
        )
        assertTrue(result.supported)
        assertTrue(result.exportAllowed)
        val metric = result.accepted.first { it.value == "40%" }
        assertEquals(ClaimStatus.SUPPORTED, metric.status)
        assertTrue(metric.evidenceIds.contains("bullet-0"))
        assertEquals(ClaimCategory.PERCENTAGE, metric.category)
    }

    @Test
    fun `evidence supplied by a fix answer is accepted but marked ambiguous`() {
        val result = FactDiffGuard.verify(
            proposal = "Reduced checkout latency by 55% for 2M sessions",
            sourceBullets = source,
            answers = listOf("55% lower latency after the queue rewrite"),
        )
        assertTrue(result.supported)
        assertTrue(result.exportAllowed)
        val metric = result.accepted.first { it.value == "55%" }
        assertEquals(ClaimStatus.AMBIGUOUS, metric.status)
        assertTrue(metric.evidenceIds.contains("answer-0"))
        assertTrue(result.ambiguous.any { it.value == "55%" })
    }

    @Test
    fun `a changed metric is contradicted and blocks export`() {
        val result = FactDiffGuard.verify("Reduced checkout latency by 55% for 2M sessions", source)
        assertFalse(result.supported)
        assertFalse(result.exportAllowed)
        val rejected = result.rejected.first { it.value == "55%" }
        assertEquals(ClaimStatus.CONTRADICTED, rejected.status)
        assertEquals(ClaimCategory.BUSINESS_IMPACT, rejected.category)
        assertTrue(result.exportBlockers.any { it.contains("55%") })
        assertTrue(result.contradicted.isNotEmpty())
    }

    @Test
    fun `seniority inflation is contradicted`() {
        val result = FactDiffGuard.verify(
            proposal = "Senior billing developer",
            sourceBullets = listOf("Junior billing developer"),
        )
        assertFalse(result.supported)
        assertTrue(result.rejected.any { it.kind == ClaimKind.SENIORITY && it.status == ClaimStatus.CONTRADICTED })
        assertTrue(result.rejected.any { it.reason.startsWith("Seniority inflation") })
    }

    @Test
    fun `unsupported leadership and responsibility inflation are detected`() {
        val invented = FactDiffGuard.verify(
            proposal = "Led the platform migration",
            sourceBullets = listOf("Assisted with the platform migration"),
        )
        assertFalse(invented.supported)
        assertTrue(invented.rejected.any { it.kind == ClaimKind.LEADERSHIP })
        assertTrue(invented.rejected.any { it.reason.startsWith("Responsibility inflation") })
        assertTrue(invented.rejected.any { it.status == ClaimStatus.CONTRADICTED })

        val grounded = FactDiffGuard.verify(
            proposal = "Led a team of 6 engineers across two squads",
            sourceBullets = source,
        )
        assertTrue(grounded.supported)
    }
}
