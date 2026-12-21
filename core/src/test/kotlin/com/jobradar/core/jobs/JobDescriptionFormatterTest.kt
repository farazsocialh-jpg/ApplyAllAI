package com.jobradar.core.jobs

import com.jobradar.core.match.CandidateFitProfile
import com.jobradar.core.match.FitNarrative
import com.jobradar.core.match.FitScorer
import com.jobradar.core.match.RequirementExtractor
import org.junit.Assert.assertTrue
import org.junit.Test

class JobDescriptionFormatterTest {

    private val greenhouse = """
        &lt;p&gt;We are looking for a Senior Data Engineer to build our next-generation analytics platform.&lt;/p&gt;
        &lt;p&gt;What you'll do:&lt;/p&gt;
        &lt;ul&gt;
          &lt;li&gt;Design and maintain ETL pipelines in Python and SQL.&lt;/li&gt;
          &lt;li&gt;Partner with analysts on Power BI dashboards.&lt;/li&gt;
        &lt;/ul&gt;
        &lt;p&gt;What we look for:&lt;/p&gt;
        &lt;ul&gt;
          &lt;li&gt;5+ years experience with Spark and Databricks.&lt;/li&gt;
          &lt;li&gt;Familiarity with NetSuite and Salesforce.&lt;/li&gt;
        &lt;/ul&gt;
        &lt;div class="pay-range"&gt;Salary: $165,000 – $210,000 / yr&lt;/div&gt;
        &lt;p&gt;About Acme: We build tools for modern finance teams.&lt;/p&gt;
        &lt;p&gt;Equal Employment Opportunity: Acme is an equal opportunity employer.&lt;/p&gt;
    """.trimIndent()

    @Test
    fun `decodes double escaped html with no raw tags`() {
        val parsed = JobDescriptionFormatter.parse(greenhouse)
        val all = listOf(parsed.roleSummary) + parsed.responsibilities + parsed.requirements +
            parsed.companyInfo + parsed.legalAndEeo + parsed.additionalSections.flatMap { it.paragraphs + it.bullets }
        val joined = all.joinToString(" ")
        assertTrue("raw tags remain: $joined", !Regex("<[^>]+>").containsMatchIn(joined))
        assertTrue(parsed.responsibilities.any { it.contains("ETL") })
        assertTrue(parsed.requirements.any { it.contains("Spark") || it.contains("Databricks") })
        assertTrue("comp=${parsed.compensation}", parsed.compensation != null && parsed.compensation!!.contains("165,000"))
        assertTrue(parsed.companyInfo.any { it.contains("finance") || it.contains("tools") })
        assertTrue(parsed.legalAndEeo.any { it.contains("Equal") || it.contains("equal") })
    }

    @Test
    fun `fit breakdown finds matched and missing skills`() {
        val fit = fitWith(listOf("Python", "SQL", "Power BI"))
        assertTrue(fit.matchedSkills.any { it.equals("Python", ignoreCase = true) })
        assertTrue(fit.gapSkills.any { it.equals("Spark", ignoreCase = true) || it.equals("Databricks", ignoreCase = true) })
        assertTrue(FitNarrative.recommendation(fit, hasProfile = true).isNotBlank())
    }

    @Test
    fun `no profile shows upload prompt`() {
        val fit = fitWith(emptyList())
        assertTrue(FitNarrative.recommendation(fit, hasProfile = false).contains("Upload your CV"))
    }

    @Test
    fun `the role is a summary and empty markdown headings are skipped`() {
        val parsed = JobDescriptionFormatter.parse(
            "**The Role:**\nWe build reliable systems.\n\n**Requirements**\n\n***Benefits***",
        )
        assertTrue(parsed.roleSummary.contains("We build reliable systems"))
        assertTrue(parsed.responsibilities.none { it.contains("We build reliable systems") })
        assertTrue(parsed.requirements.isEmpty())
        assertTrue(parsed.additionalSections.none { it.name.contains("*") })
    }

    private fun fitWith(skills: List<String>) = FitScorer.score(
        requirements = RequirementExtractor.fromText("Senior Data Engineer", greenhouse),
        candidate = CandidateFitProfile(skills = skills),
    )
}
