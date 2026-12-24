package com.jobradar.core.action

import com.jobradar.core.match.SkillTaxonomy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Realistic resume and job-description samples for the ATS Audit Engine.
 * These tests check false positives (terms in the CV that must match) and
 * false negatives (skills that are really absent), not exact point totals.
 */
class AtsAuditRealResumeTest {

    private val dataAnalystResume = """
        you@example.com · +974 5555 0000 · linkedin.com/in/you

        Summary
        Data Analyst building reporting for finance teams.

        Experience
        - Built 14 Power BI dashboards for 3 finance teams, cutting reporting time by 40%.
        - Wrote SQL models in Snowflake and added data quality checks on 12 source tables.
        - Automated weekly extracts, saving 6 hours per week.

        Skills
        SQL, Power BI, Snowflake, Data Quality, Excel

        Education
        BSc Computer Science
    """.trimIndent()

    private val backendResume = """
        you@example.com · +974 5555 0000 · github.com/you

        Summary
        Backend Engineer building billing APIs in Kotlin and PostgreSQL.

        Experience
        - Led 6 engineers rebuilding billing in Kotlin, cutting checkout latency by 40%.
        - Ran Kubernetes rollouts for 12 services and migrated Postgres from 9 to 15.
        - Built Kafka consumers that process 2M events per day.

        Skills
        Kotlin, PostgreSQL, Kubernetes, Kafka, Docker

        Education
        BSc Computer Science
    """.trimIndent()

    private val financeResume = """
        you@example.com · +974 5555 0000 · linkedin.com/in/you

        Summary
        Investment Analyst covering equity portfolios for institutional clients.

        Experience
        - Ran portfolio analytics for 4 funds worth 350 million dollars.
        - Built risk assessment models with SQL and Bloomberg terminal data.
        - Wrote monthly investment management reports for 9 clients.

        Skills
        Portfolio Management, Risk Management, Bloomberg, SQL, Excel

        Education
        BSc Finance
    """.trimIndent()

    @Test
    fun `data analyst resume matches a data analyst job ad without false missing skills`() {
        val target = AtsTarget(
            requiredSkills = listOf("SQL", "Power BI", "Data Quality", "Snowflake"),
            preferredSkills = listOf("Excel", "Tableau"),
            jobTitle = "Data Analyst",
            jobDescription = "We need a Data Analyst with SQL, Power BI, Data Quality and Snowflake. Excel is preferred.",
        )
        val audit = AtsAuditEngine.audit(target, dataAnalystResume)

        assertTrue(audit.missingRequired.isEmpty())
        assertTrue(audit.skillsScore >= 90)
        assertTrue(audit.passedChecks.any { it.title == "SQL" })
        assertTrue(audit.passedChecks.any { it.title == "Data Quality" })
        // Excel is in the resume. Tableau is absent, but Power BI is related
        // evidence, so it gets partial polish credit instead of a critical miss.
        assertTrue(audit.passedChecks.any { it.title == "Excel" })
        assertTrue(audit.missingPreferred.isEmpty())
        val tableau = audit.polishItems.firstOrNull { it.skill == "Tableau" }
        assertNotNull(tableau)
        assertTrue(tableau!!.subtitle.contains("Related"))
        assertTrue(audit.criticalFixes.none { it.title.contains("Tableau") })
    }

    @Test
    fun `backend resume uses aliases and flags a skill that only sits in the Skills list`() {
        val target = AtsTarget(
            requiredSkills = listOf("Kotlin", "PostgreSQL", "Kubernetes", "Docker"),
            jobTitle = "Backend Engineer",
            jobDescription = "Backend Engineer. Requirements: Kotlin, PostgreSQL, Kubernetes, Docker.",
        )
        val audit = AtsAuditEngine.audit(target, backendResume)

        // "Postgres" alias and the word "Kubernetes" in Experience both count.
        assertTrue(audit.missingRequired.isEmpty())
        assertEquals(100, audit.skillsScore)
        // Docker is only in Skills, so evidence placement is below full.
        assertTrue(audit.placementScore < 100)
        assertTrue(audit.polishItems.any { it.id == "placement-docker" })
    }

    @Test
    fun `unrelated resume reports the really missing skills as critical`() {
        val target = AtsTarget(
            requiredSkills = listOf("Kotlin", "PostgreSQL", "Kubernetes", "Docker"),
            jobTitle = "Backend Engineer",
            jobDescription = "Backend Engineer. Requirements: Kotlin, PostgreSQL, Kubernetes, Docker.",
        )
        val mismatch = AtsAuditEngine.audit(target, financeResume)
        val fit = AtsAuditEngine.audit(target, backendResume)

        assertTrue(mismatch.missingRequired.containsAll(listOf("Kotlin", "Kubernetes", "Docker")))
        assertTrue(mismatch.criticalFixes.count { it.skill != null && it.severity == AtsSeverity.CRITICAL } >= 3)
        assertTrue(mismatch.skillsScore < fit.skillsScore)
        assertTrue(mismatch.overallScore < fit.overallScore)
    }

    @Test
    fun `finance resume matches an investment analyst job ad`() {
        val target = AtsTarget(
            requiredSkills = listOf("Portfolio Management", "Risk Management", "Bloomberg", "SQL"),
            preferredSkills = listOf("Asset Management"),
            jobTitle = "Investment Analyst",
            jobDescription = "Investment Analyst. Required: Portfolio Management, Risk Management, Bloomberg, SQL.",
        )
        val audit = AtsAuditEngine.audit(target, financeResume)

        assertTrue(audit.missingRequired.isEmpty())
        assertEquals(100, audit.skillsScore)
        // "investment management" and "portfolio analytics" are related evidence.
        assertFalse(audit.missingPreferred.isNotEmpty() && audit.missingPreferred != listOf("Asset Management"))
    }

    @Test
    fun `date ranges in Experience count toward total years of experience`() {
        val datedResume = """
            you@example.com · +974 5555 0000

            Summary
            Data Analyst building reporting for finance teams.

            Experience
            Data Analyst · Northwind Bank
            2020 – 2023
            - Built 14 Power BI dashboards for 3 finance teams, cutting reporting time by 40%.
            - Wrote SQL models in Snowflake and added data quality checks on 12 source tables.

            Skills
            SQL, Power BI, Snowflake, Data Quality

            Education
            BSc Computer Science
        """.trimIndent()
        val target = AtsTarget(
            requiredSkills = listOf("SQL"),
            jobTitle = "Data Analyst",
            jobDescription = "Data Analyst. 3+ years of experience required. SQL is required.",
        )
        val audit = AtsAuditEngine.audit(target, datedResume)

        assertTrue(audit.polishItems.none { it.id == "role-years" })
        assertEquals(100, audit.roleFitScore)
    }

    @Test
    fun `overlapping date ranges merge before counting years`() {
        val overlappingResume = """
            you@example.com · +974 5555 0000

            Summary
            Data Analyst building reporting for finance teams.

            Experience
            Data Analyst · Northwind Bank
            2018 – 2021
            - Built 14 Power BI dashboards for 3 finance teams, cutting reporting time by 40%.
            Senior Data Analyst · Contoso
            2020 – 2023
            - Wrote SQL models in Snowflake and added data quality checks on 12 source tables.

            Skills
            SQL, Power BI, Snowflake, Data Quality

            Education
            BSc Computer Science
        """.trimIndent()
        val target = AtsTarget(
            requiredSkills = listOf("SQL"),
            jobTitle = "Data Analyst",
            jobDescription = "Data Analyst. 6+ years of experience required. SQL is required.",
        )
        val audit = AtsAuditEngine.audit(target, overlappingResume)
        val roleYears = audit.polishItems.firstOrNull { it.id == "role-years" }

        // 2018–2021 plus 2020–2023 is a 5-year union, not 6 years.
        assertNotNull(roleYears)
        assertTrue(roleYears!!.subtitle.contains("Found 5 years"))
    }

    @Test
    fun `experience shortfall and generic title create role fit polish items`() {
        val target = AtsTarget(
            requiredSkills = listOf("SQL"),
            jobTitle = "Senior Data Engineer",
            jobDescription = "Senior Data Engineer. 6+ years of experience required. SQL is required.",
        )
        val audit = AtsAuditEngine.audit(target, dataAnalystResume)

        assertTrue(audit.roleFitScore < 100)
        assertTrue(audit.polishItems.any { it.id == "role-title" })
        assertTrue(audit.polishItems.any { it.id == "role-years" })
        assertTrue(SkillTaxonomy.mentionedIn(dataAnalystResume, "SQL"))
    }
}
