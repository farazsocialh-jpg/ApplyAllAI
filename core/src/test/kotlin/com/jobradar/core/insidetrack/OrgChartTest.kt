package com.jobradar.core.insidetrack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrgChartTest {

    private val posting = """
        ## About Acme
        Acme builds developer infrastructure.

        ## How to apply
        Send your CV to techjobs@acme.com. You can also contact Sarah Malik, Talent Acquisition,
        for questions about the process.
    """.trimIndent()

    @Test
    fun `named contact and recruiting mailbox are extracted`() {
        val chart = OrgChart.extract("Acme", "Backend Engineer", posting)
        assertTrue(chart.named)
        assertTrue(chart.people.any { it.name == "Sarah Malik" && it.roleTitle == "Talent Acquisition" })
        assertTrue(chart.people.any { it.isGeneric && it.email == "techjobs@acme.com" })
    }

    @Test
    fun `unnamed placeholders are never returned as people`() {
        val chart = OrgChart.extract("Acme", "Backend Engineer", "Contact the Hiring Manager or our Recruiter.")
        assertTrue(chart.people.isEmpty())
        assertFalse(chart.named)
    }

    @Test
    fun `missing contacts still produce a linkedin x-ray search`() {
        val chart = OrgChart.extract("Globex", "Data Engineer", "No contact details here.")
        assertTrue(chart.people.isEmpty())
        assertTrue(chart.searchUrl.startsWith("https://www.google.com/search?q="))
        assertTrue(chart.searchUrl.contains("site%3Alinkedin.com%2Fin"))
        assertTrue(chart.searchUrl.contains("Globex"))
    }
}
