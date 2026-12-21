package com.jobradar.core.jobs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JobDescriptionTest {

    private val description = """
        ## About the role
        We build & ship reliable systems.

        ## What you'll do
        • Design Python services
        • Own Kubernetes deployments

        ## Equal Employment Opportunity
        We are an equal opportunity employer. All qualified applicants will receive
        consideration without regard to race, religion, sex, gender or age.
    """.trimIndent()

    @Test
    fun `headings paragraphs and bullets are preserved`() {
        val parsed = JobDescription.parse(description)
        val headings = parsed.body.filterIsInstance<DescriptionBlock.Heading>().map { it.text }
        assertEquals(listOf("About the role", "What you'll do"), headings)
        assertEquals(1, parsed.body.filterIsInstance<DescriptionBlock.Paragraph>().size)
        assertEquals(
            listOf("Design Python services", "Own Kubernetes deployments"),
            parsed.body.filterIsInstance<DescriptionBlock.Bullet>().map { it.text },
        )
    }

    @Test
    fun `long eeo notice is split from the body`() {
        val parsed = JobDescription.parse(description)
        val eeo = parsed.eeo
        assertNotNull(eeo)
        assertTrue(eeo!!.first().plainText().contains("Equal Employment Opportunity"))
        assertTrue(parsed.body.none { it.plainText().contains("equal opportunity", ignoreCase = true) })
    }

    @Test
    fun `plain text headings are recognised`() {
        val parsed = JobDescription.parse(
            "RESPONSIBILITIES\nBuild APIs and ship Android apps.\n\nREQUIREMENTS\nKotlin and Python.",
        )
        assertEquals(
            listOf("RESPONSIBILITIES", "REQUIREMENTS"),
            parsed.body.filterIsInstance<DescriptionBlock.Heading>().map { it.text },
        )
    }

    @Test
    fun `bold markdown heading and nested bullet prefixes are cleaned`() {
        val parsed = JobDescription.parse(
            "**What We're Looking For**\n• - Build Python services\n- • Own SQL models",
        )
        assertEquals(
            listOf("What We're Looking For"),
            parsed.body.filterIsInstance<DescriptionBlock.Heading>().map { it.text },
        )
        assertEquals(
            listOf("Build Python services", "Own SQL models"),
            parsed.body.filterIsInstance<DescriptionBlock.Bullet>().map { it.text },
        )
    }

    private fun DescriptionBlock.plainText(): String = when (this) {
        is DescriptionBlock.Heading -> text
        is DescriptionBlock.Paragraph -> text
        is DescriptionBlock.Bullet -> text
    }
}
