package com.jobradar.core.templates

import com.jobradar.core.factdiff.FactDiffGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4AtsPreflightTest {

    private val intended = """
        Jane Doe
        jane@example.com
        Experience
        Led the billing migration and reduced checkout latency by 40% for 2M sessions
        Education
        BSc Computer Science
        Skills
        Kotlin, PostgreSQL
    """.trimIndent()

    @Test
    fun `short or empty text is a critical finding that blocks export`() {
        val validation = AtsTemplateStudio.validate(AtsTemplate.SWISS_CLASSIC, "Jane Doe")
        assertFalse(validation.passes)
        assertFalse(validation.exportAllowed)
        val finding = validation.findings.first { it.check == "extracted_text_present" }
        assertEquals(FindingSeverity.CRITICAL, finding.severity)
        assertEquals("characters=8", finding.evidence)
    }

    @Test
    fun `two column markers are critical and carry property evidence`() {
        val text = "Experience | Education\nSkills\n" + "Led the billing migration. ".repeat(4)
        val validation = AtsTemplateStudio.validate(AtsTemplate.TECHNICAL, text)
        val finding = validation.findings.first { it.check == "single_column_layout" }
        assertEquals(FindingSeverity.CRITICAL, finding.severity)
        assertEquals("table_like_lines=1", finding.evidence)
        assertFalse(validation.exportAllowed)
    }

    @Test
    fun `a clean exported PDF text passes every layer`() {
        val validation = AtsTemplateStudio.validateExportedPdf(
            template = AtsTemplate.SWISS_CLASSIC,
            intendedText = intended,
            extractedText = intended,
        )
        assertTrue(validation.passes)
        assertTrue(validation.exportAllowed)
        assertTrue(validation.findings.isEmpty())
    }

    @Test
    fun `lost content in extracted PDF text is critical`() {
        val validation = AtsTemplateStudio.validateExportedPdf(
            template = AtsTemplate.SWISS_CLASSIC,
            intendedText = intended,
            extractedText = "Jane Doe\njane@example.com\nExperience\nSkills",
        )
        val finding = validation.findings.first { it.check == "content_round_trip" }
        assertEquals(FindingSeverity.CRITICAL, finding.severity)
        assertTrue(finding.evidence.startsWith("retention="))
        assertFalse(validation.exportAllowed)
    }

    @Test
    fun `unresolved fact diff claims block the export preflight`() {
        val factDiff = FactDiffGuard.verify(
            proposal = "Reduced checkout latency by 55% for 2M sessions",
            sourceBullets = listOf("Reduced checkout latency by 40% for 2M sessions"),
        )
        val validation = AtsTemplateStudio.validateExportedPdf(
            template = AtsTemplate.SWISS_CLASSIC,
            intendedText = intended,
            extractedText = intended,
            factDiff = factDiff,
        )
        val finding = validation.findings.first { it.check == "fact_diff_export_gate" }
        assertEquals(FindingSeverity.CRITICAL, finding.severity)
        assertEquals("blocked_claims=1,contradicted=1", finding.evidence)
        assertFalse(validation.exportAllowed)
    }

    @Test
    fun `ambiguous evidence is reported as info without blocking export`() {
        val factDiff = FactDiffGuard.verify(
            proposal = "Reduced checkout latency by 55% for 2M sessions",
            sourceBullets = listOf("Reduced checkout latency by 40% for 2M sessions"),
            answers = listOf("55% lower latency after the queue rewrite"),
        )
        val validation = AtsTemplateStudio.validateExportedPdf(
            template = AtsTemplate.SWISS_CLASSIC,
            intendedText = intended,
            extractedText = intended,
            factDiff = factDiff,
        )
        assertTrue(validation.exportAllowed)
        val finding = validation.findings.first { it.check == "fact_diff_evidence_source" }
        assertEquals(FindingSeverity.INFO, finding.severity)
        assertEquals("ambiguous_claims=1", finding.evidence)
    }
}
