package com.jobradar.core.templates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AtsTemplatesTest {

    private val clean = """
        Jane Doe
        jane@example.com
        Experience
        Led the billing migration
        Education
        BSc Computer Science
        Skills
        Kotlin, PostgreSQL
    """.trimIndent()

    @Test
    fun `seven single column templates`() {
        assertEquals(7, AtsTemplateStudio.templates.size)
        assertTrue(AtsTemplateStudio.templates.all { it.label.isNotBlank() })
        assertEquals(AtsTemplate.SWISS_CLASSIC, AtsTemplateStudio.template("swiss-classic"))
        assertEquals(AtsTemplate.SWISS_CLASSIC, AtsTemplateStudio.template("missing"))
    }

    @Test
    fun `clean one column text passes the internal checks`() {
        assertTrue(AtsTemplateStudio.validate(AtsTemplate.SWISS_CLASSIC, clean).passes)
    }

    @Test
    fun `missing contact and column markers are flagged`() {
        val noContact = AtsTemplateStudio.validate(
            template = AtsTemplate.SWISS_CLASSIC,
            text = "Experience\nLed the billing migration\nEducation\nSkills",
            contactEmailPresent = false,
        )
        assertFalse(noContact.passes)
        assertTrue(noContact.findings.any { it.message.contains("contact email") })

        val columns = AtsTemplateStudio.validate(AtsTemplate.TECHNICAL, "Experience | Education\nSkills")
        assertFalse(columns.passes)
        assertTrue(columns.findings.any { it.message.contains("Two-column") })
    }

    @Test
    fun `the disclaimer never claims universal compatibility`() {
        assertTrue(AtsTemplateStudio.DISCLAIMER.contains("internal parser checks"))
        assertEquals(
            "Tested against internal parser checks — not a universal ATS compatibility guarantee.",
            AtsTemplateStudio.DISCLAIMER,
        )
    }
}
