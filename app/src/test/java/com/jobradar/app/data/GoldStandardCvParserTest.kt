package com.jobradar.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gold-standard fixture: a realistic two-page BI/Data Engineer CV rendered as
 * layout lines (what [LayoutCvExtractor] produces from a PDF), with wrapped
 * bullets, five roles, category-based skills, separate certifications and
 * achievements, and prose in the summary that used to be misread as skills.
 */
class GoldStandardCvParserTest {

    private var y = 0f

    private fun line(text: String, bold: Boolean = false, size: Float = 10f): StyledLine {
        y += 18f
        return StyledLine(
            text = text,
            page = if (y > 620f) 2 else 1,
            x = if (bold) 0f else 12f,
            y = y,
            fontSize = size,
            isBold = bold,
        )
    }

    private fun cvFixture(): List<StyledLine> = listOf(
        line("Mirza Faraz Hassan", bold = true, size = 22f),
        line("BI Engineer", size = 13f),
        line("Doha, Qatar | +974 5555 1234 | mirza.faraz@example.com | https://linkedin.com/in/mirzafaraz"),
        line("PROFESSIONAL SUMMARY", bold = true),
        line("BI and data engineer with 9+ years architecting analytics platforms for finance,"),
        line("operations and executive stakeholders. I architect scalable lakehouse solutions on"),
        line("Azure and deliver dashboards that process terabytes efficiently for teams across"),
        line("the GCC region while mentoring four junior analysts."),
        line("CORE SKILLS & TECHNOLOGIES", bold = true),
        line("Cloud & Big Data: Azure HDInsight, Azure Data Factory, Databricks, BigQuery, Spark"),
        line("BI & Reporting: Power BI, Tableau, SSRS, Looker"),
        line("Programming & Databases: Python, SQL, Scala, PostgreSQL, Snowflake"),
        line("Orchestration: Apache Airflow, dbt, Kafka"),
        line("PROFESSIONAL EXPERIENCE", bold = true),
        line("BI Engineer", bold = true),
        line("Qatar Airways, Doha, Qatar | Jan 2021 – Present"),
        line("• Architected a lakehouse on Azure Data Factory and Databricks processing terabytes"),
        line("daily across 40 source systems."),
        line("• Delivered 30+ Power BI dashboards for finance, operations and executive"),
        line("leadership across five markets."),
        line("Data Engineer", bold = true),
        line("Ooredoo, Doha, Qatar | Mar 2018 – Dec 2020"),
        line("• Migrated legacy ETL jobs to Spark, cutting batch windows from six hours to 90"),
        line("minutes."),
        line("• Built SSRS reports and dbt models covering revenue and retention marts."),
        line("BI Developer", bold = true),
        line("Vodafone Qatar, Doha | Jun 2016 – Feb 2018"),
        line("• Automated month-end reporting with SSRS subscriptions, saving 20 analyst hours"),
        line("every month."),
        line("Reporting Analyst", bold = true),
        line("Qatar National Bank, Doha | Aug 2014 – May 2016"),
        line("• Wrote SQL models and Excel reports for customer success teams."),
        line("Data Intern", bold = true),
        line("Ministry of Transport, Doha | Jun 2013 – Aug 2013"),
        line("• Prototyped a churn model in Python and presented findings to leadership."),
        line("EDUCATION", bold = true),
        line("The University of Lahore | 2015 - 2019 | BSc Computer Science | GPA 3.6"),
        line("CERTIFICATIONS & TRAINING", bold = true),
        line("• Microsoft Certified: Azure Data Engineer Associate"),
        line("• Google Cloud Professional Data Engineer"),
        line("• AWS Certified Data Analytics – Specialty"),
        line("ACHIEVEMENTS", bold = true),
        line("• Winner, Qatar Data Hackathon 2023"),
        line("• Dean's Top 5% scholarship, University of Lahore"),
        line("• Speaker at Doha Analytics Summit 2022"),
    )

    /**
     * Employer rows on their own line ("Qatar Airways · Doha"), a skills line in
     * the header, a stripped bullet glyph and a separate Honors & Awards block.
     */
    private fun splitLineFixture(): List<StyledLine> = listOf(
        line("Ayesha Khan", bold = true, size = 20f),
        line("Power BI, SQL, ETL/ELT, Data Warehousing & Cloud"),
        line("Doha, Qatar | +974 4444 5555 | ayesha.khan@example.com"),
        line("PROFESSIONAL EXPERIENCE", bold = true),
        line("BI Engineer", bold = true),
        line("Qatar Airways · Doha"),
        line("June 2025 – Present"),
        line("• Built executive Power BI dashboards for the leadership team"),
        line("spanning five markets."),
        line("• Cut reporting time by 60% with a new Azure lakehouse"),
        line("Data Engineer / BI Engineer · Roads and Transport Authority, Dubai, United Arab Emirates"),
        line("January 2024 – June 2025"),
        line("• Automated ETL pipelines that processed 20 million rows daily"),
        line("Designed Power BI dashboards for the finance department"),
        line("TECHNICAL SKILLS", bold = true),
        line("Power BI, SQL, ETL/ELT, Apache NiFi, GCP BigQuery, SSIS, SSRS, CI/CD"),
        line("CERTIFICATIONS", bold = true),
        line("• Microsoft Certified: Azure Data Engineer Associate"),
        line("• Google Cloud Professional Data Engineer • AWS Certified Data Analytics"),
        line("HONORS & AWARDS", bold = true),
        line("• Star of the Quarter, Q4 2024"),
        line("Employee of the Month, March 2024"),
        line("September 2023"),
    )

    @Test
    fun `split employer rows keep one entry per role and separate awards`() {
        val cv = GoldStandardCvParser.parse(splitLineFixture())

        // 1. A skills line is never a location.
        assertFalse("location was ${cv.location}", cv.location.contains("Power BI"))
        assertFalse("location was ${cv.location}", cv.location.contains("SQL"))
        assertEquals("Doha, Qatar", cv.location)

        // 2. One entry per role; the employer row is never a title.
        assertEquals("roles were ${cv.experiences.map { it.title }}", 2, cv.experiences.size)
        val first = cv.experiences[0]
        assertEquals("BI Engineer", first.title)
        assertEquals("Qatar Airways", first.employer)
        assertEquals("June 2025", first.startYm)
        assertEquals("Present", first.endYm)
        val second = cv.experiences[1]
        assertEquals("Data Engineer / BI Engineer", second.title)
        assertEquals("Roads and Transport Authority", second.employer)
        assertEquals("January 2024", second.startYm)
        assertEquals("June 2025", second.endYm)
        assertFalse(cv.experiences.any { it.title.contains("Qatar Airways") })
        assertFalse(cv.experiences.any { it.title.contains("Roads and Transport Authority") })

        // 3. Every bullet survives, including the one PDFBox left unbulleted.
        val bullets = cv.experiences.flatMap { it.bullets }
        assertEquals("bullets were $bullets", 4, bullets.size)
        assertTrue(bullets[0].contains("spanning five markets."))
        assertTrue(bullets.any { it.contains("Cut reporting time by 60%") })
        assertTrue(bullets.any { it.contains("Automated ETL pipelines") })
        assertTrue(bullets.any { it.contains("Designed Power BI dashboards") })
        assertFalse(bullets.any { it.startsWith("•") })

        // 4. Honors & Awards never land in certifications.
        assertTrue(cv.certifications.any { it.contains("Microsoft Certified") })
        assertFalse(cv.certifications.any { it.contains("Star of the Quarter") })
        assertFalse(cv.certifications.any { it.contains("Honors") })
        assertFalse(cv.certifications.any { it.contains("Employee of the Month") })
        assertEquals("certs were ${cv.certifications}", 3, cv.certifications.size)
        assertTrue(cv.achievements.any { it.contains("Star of the Quarter") })
        assertTrue(cv.achievements.any { it.contains("Employee of the Month") })

        // Skills keep canonical casing.
        assertTrue(cv.skills.contains("Power BI"))
        assertTrue(cv.skills.contains("SQL"))
        assertTrue(cv.skills.contains("ETL/ELT"))

        // The headline line is not a location or a name.
        assertEquals("Ayesha Khan", cv.fullName)
    }

    @Test
    fun `parses two page BI CV name roles skills education and confidence`() {
        val result = GoldStandardCvParser.parseDetailed(cvFixture())
        val cv = result.profile

        // -- name comes from the first header line, never a title or contact --
        assertEquals("Mirza Faraz Hassan", cv.fullName)
        assertEquals("Doha, Qatar", cv.location)
        assertEquals("mirza.faraz@example.com", cv.contactEmail)
        assertTrue("linkedin was ${cv.linkedinUrl}", cv.linkedinUrl.contains("linkedin.com/in/mirzafaraz"))

        // -- five dated roles, first one a BI role at Qatar Airways ----------
        assertEquals("all five roles must survive", 5, cv.experiences.size)
        assertEquals("BI Engineer", cv.experiences.first().title)
        assertEquals("Qatar Airways", cv.experiences.first().employer)
        assertEquals("Jan 2021", cv.experiences.first().startYm)
        assertEquals("Present", cv.experiences.first().endYm)
        assertEquals(listOf("Data Engineer", "BI Developer", "Reporting Analyst", "Data Intern"),
            cv.experiences.drop(1).map { it.title })
        val companies = cv.experiences.map { it.employer }
        assertTrue(companies[1], companies[1].startsWith("Ooredoo"))
        assertTrue(companies[2], companies[2].startsWith("Vodafone Qatar"))
        assertTrue(companies[3], companies[3].startsWith("Qatar National Bank"))
        assertTrue(companies[4], companies[4].startsWith("Ministry of Transport"))
        assertTrue(cv.experiences.all { it.dateRange.isNotBlank() })

        // -- wrapped bullets are stitched, never truncated -------------------
        val bullets = cv.bullets
        assertEquals(7, bullets.size)
        assertTrue(bullets[0].contains("daily across 40 source systems."))
        assertTrue(bullets[1].contains("leadership across five markets."))
        assertTrue(bullets[2].contains("minutes."))
        assertTrue(bullets[4].contains("every month."))
        assertFalse(bullets.any { it.contains("• •") })
        assertFalse("stored bullets keep no leading glyph", bullets.any { it.trimStart().startsWith("•") })

        // -- summary keeps prose; it is not a skills source ------------------
        assertTrue(cv.summary.contains("terabytes efficiently"))
        assertTrue(cv.summary.contains("mentoring four junior analysts."))

        // -- skills come only from the Skills section, category prefixes gone -
        val skills = cv.skills.map { skill -> skill.lowercase() }
        listOf(
            "azure hdinsight", "bigquery", "power bi", "python", "spark", "ssrs",
            "azure data factory", "tableau", "postgresql", "apache airflow", "dbt",
        ).forEach { expected ->
            assertTrue("missing skill: $expected", skills.contains(expected))
        }
        assertTrue("category prefix must be stripped", skills.none { it.startsWith("cloud big data") })
        assertTrue("category prefix must be stripped", skills.none { it.startsWith("programming databases") })
        assertFalse(skills.any { it.contains("terabytes efficiently") })
        assertFalse(skills.any { it.contains("i architect scalable") })
        assertTrue(skills.none { it.split(' ').size > 5 })

        // -- education dates stay word-complete -------------------------------
        assertEquals(1, cv.education.size)
        val education = cv.education.first()
        assertEquals("The University of Lahore", education.institution)
        assertEquals("2015 - 2019", education.dateRange)
        assertTrue(education.credential.contains("BSc Computer Science"))
        assertTrue(education.credential.contains("GPA 3.6"))

        // -- certifications and achievements stay separate -------------------
        assertEquals(3, cv.certifications.size)
        assertEquals(3, cv.achievements.size)
        assertTrue(cv.certifications.any { it.contains("Microsoft Certified") })
        assertTrue(cv.achievements.any { it.contains("Qatar Data Hackathon") })
        assertFalse(cv.certifications.any { it.contains("Hackathon") })
        assertFalse(cv.achievements.any { it.contains("Microsoft Certified") })
        assertFalse((cv.certifications + cv.achievements).any { it.contains("• •") })

        // -- audit confidence ------------------------------------------------
        assertTrue("confidence was ${result.confidence}", result.confidence >= 90)
        assertTrue("gaps were ${result.gaps}", result.gaps.isEmpty())
        assertTrue(cv.diagnostics.any { it.contains("3-pass ensemble") })
    }

    @Test
    fun `combined header merges into open role instead of creating company-as-title`() {
        val lines = listOf(
            line("Test User", bold = true, size = 22f),
            line("PROFESSIONAL EXPERIENCE", bold = true),
            line("BI Engineer", bold = true),
            line("Qatar Airways | Doha, Qatar | June 2025 – Present"),
        )
        val cv = GoldStandardCvParser.parse(lines)
        assertEquals(1, cv.experiences.size)
        assertEquals("BI Engineer", cv.experiences[0].title)
        assertEquals("Qatar Airways", cv.experiences[0].employer)
        assertEquals("June 2025", cv.experiences[0].startYm)
        assertEquals("Present", cv.experiences[0].endYm)
    }

    @Test
    fun `plain text route keeps wrapped bullets section order and education dates`() {
        val raw = cvFixture().joinToString("\n") { it.text }
        val parsed = CvTextParser.parse(raw)
        assertEquals("Mirza Faraz Hassan", parsed.fullName)
        assertEquals(5, parsed.experiences.size)
        assertEquals("BI Engineer", parsed.experiences.first().title)
        assertEquals("Qatar Airways", parsed.experiences.first().employer)
        assertTrue(parsed.bullets.any { it.contains("daily across 40 source systems.") })
        assertEquals("2015 - 2019", parsed.education.first().dateRange)
        assertTrue(parsed.summary.contains("mentoring four junior analysts."))
        assertFalse(parsed.skills.any { it.contains("terabytes efficiently") })
        assertFalse(parsed.bullets.any { it.contains("• •") })
    }
}
