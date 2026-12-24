package com.jobradar.core.action

import com.jobradar.core.match.SkillTaxonomy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AtsAuditEngineTest {

    private val structuredResume = """
        you@example.com · +974 5555 0000 · linkedin.com/in/you

        Summary
        Data analyst building dashboards for finance teams.

        Experience
        - Delivered 3 pipelines, saving 20% of reporting time.
        - Improved data quality checks across 12 source tables, cutting errors by 30%.
        - Built reports with powerbi and dimensional modeling.
        - Mentored 4 junior analysts.

        Skills
        SQL, Power BI, Data Quality

        Education
        BSc Computer Science
    """.trimIndent()

    @Test
    fun `data quality in CV text always matches required Data Quality`() {
        val target = AtsTarget(
            requiredSkills = listOf("Data Quality"),
            jobTitle = "Data Analyst",
            jobDescription = "Requirements: Data Quality. 2+ years of experience.",
        )
        val audit = AtsAuditEngine.audit(target, structuredResume)

        assertTrue(SkillTaxonomy.mentionedIn(structuredResume, "Data Quality"))
        assertEquals("Data Quality", SkillTaxonomy.canonical("data quality"))
        assertFalse(audit.missingRequired.contains("Data Quality"))
        assertTrue(audit.passedChecks.any { it.title == "Data Quality" })
        assertTrue(audit.criticalFixes.none { it.skill == "Data Quality" })
    }

    @Test
    fun `alias and related terms match without flatly reporting missing`() {
        val target = AtsTarget(
            requiredSkills = listOf("Power BI", "Data Warehousing"),
            jobTitle = "Data Analyst",
        )
        val audit = AtsAuditEngine.audit(target, structuredResume)

        // "powerbi" alias matches Power BI.
        assertTrue(audit.passedChecks.any { it.title == "Power BI" })
        // "dimensional modeling" / "star schema" are related evidence for Data Warehousing.
        assertFalse(audit.missingRequired.contains("Data Warehousing"))
        val related = audit.polishItems.firstOrNull { it.skill == "Data Warehousing" }
        assertNotNull(related)
        assertTrue(related!!.subtitle.contains("Related"))
        assertTrue(related.evidenceHint?.contains("Data Modelling") == true)
    }

    @Test
    fun `format checks catch missing headings and contact info and count quantified bullets`() {
        val sparse = "Kotlin developer. Built APIs."
        val sparseAudit = AtsAuditEngine.audit(
            AtsTarget(requiredSkills = listOf("Kotlin"), jobTitle = "Backend Engineer"),
            sparse,
        )
        assertTrue(sparseAudit.formatScore < 50)
        assertTrue(sparseAudit.criticalFixes.any { it.id == "format-contact" })
        assertTrue(sparseAudit.criticalFixes.any { it.id == "format-headings" })
        assertTrue(sparseAudit.criticalFixes.first { it.id == "format-headings" }.title.contains("Education"))

        val audit = AtsAuditEngine.audit(
            AtsTarget(requiredSkills = listOf("SQL"), jobTitle = "Data Analyst"),
            structuredResume,
        )
        assertEquals(4, audit.totalBullets)
        assertEquals(2, audit.quantifiedBullets)
        assertTrue(audit.passedChecks.any { it.title == "Contact info" })
        assertTrue(audit.passedChecks.any { it.title == "Standard headings" })
        assertTrue(audit.formatScore > sparseAudit.formatScore)
    }

    @Test
    fun `adding a fix increments the real score and moves the item into passedChecks`() {
        val target = AtsTarget(
            requiredSkills = listOf("Kotlin", "Docker"),
            jobTitle = "Backend Engineer",
            jobDescription = "Requirements: Kotlin, Docker. 3+ years of experience.",
        )
        val before = AtsAuditEngine.audit(target, structuredResume)
        assertTrue(before.missingRequired.contains("Docker"))
        val fix = before.criticalFixes.single { it.skill == "Docker" }

        val edited = AtsAuditEngine.applyFix(structuredResume, fix)
        assertTrue(edited.contains("- Docker"))
        val after = AtsAuditEngine.audit(target, edited)

        assertTrue(after.overallScore > before.overallScore)
        assertFalse(after.missingRequired.contains("Docker"))
        assertTrue(after.criticalFixes.none { it.skill == "Docker" })
        assertTrue(after.passedChecks.any { it.title == "Docker" })
    }

    @Test
    fun `sections editor edits the real Summary Experience and Skills text`() {
        val skills = AtsResumeSections.body(structuredResume, AtsSection.SKILLS)
        assertEquals("SQL, Power BI, Data Quality", skills)
        val updated = AtsResumeSections.replaceBody(
            structuredResume,
            AtsSection.SKILLS,
            "SQL, Power BI, Data Quality, Docker",
        )
        assertTrue(AtsResumeSections.body(updated, AtsSection.SKILLS).contains("Docker"))
        assertTrue(AtsResumeSections.body(updated, AtsSection.EXPERIENCE).contains("data quality checks"))
    }
}
