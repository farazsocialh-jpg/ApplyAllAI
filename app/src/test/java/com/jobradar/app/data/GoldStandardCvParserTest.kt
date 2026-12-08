package com.jobradar.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gold-standard fixture: a realistic two-page BI/Data Engineer CV with wrapped
 * bullets, five roles, category-based skills and separate certifications and
 * achievements. The 3-pass parser must recover every field byte-complete.
 */
class GoldStandardCvParserTest {

    private var y = 0f

    private fun line(text: String, bold: Boolean = false, size: Float = 10f): StyledLine {
        y += 18f
        return StyledLine(
            text = text,
            page = if (y > 1100f) 2 else 1,
            x = if (bold) 0f else 12f,
            y = y,
            fontSize = size,
            isBold = bold,
        )
    }

    private fun cvFixture(): List<StyledLine> = listOf(
        line("ALI RAZA", bold = true, size = 22f),
        line("Senior Data Engineer", size = 13f),
        line("Lahore, Pakistan | +92 300 1234567 | ali.raza@example.com | https://linkedin.com/in/aliraza"),
        line("PROFESSIONAL SUMMARY", bold = true),
        line("Data engineer with 8+ years designing and operating batch and streaming pipelines"),
        line("across fintech and e-commerce. Delivered lakehouse migrations on Azure and Snowflake,"),
        line("cutting processing cost by 35% while improving SLA adherence for 40+ downstream"),
        line("teams and mentoring four junior engineers."),
        line("CORE SKILLS & TECHNOLOGIES", bold = true),
        line("Languages: Python, SQL, Scala, Bash"),
        line("Data Platforms: Snowflake, Databricks, BigQuery, PostgreSQL"),
        line("Pipelines: Apache Airflow, dbt, Kafka, Spark Structured Streaming"),
        line("Cloud & DevOps: Azure Data Factory, AWS Glue, Docker, Terraform, CI/CD"),
        line("PROFESSIONAL EXPERIENCE", bold = true),
        line("Senior Data Engineer", bold = true),
        line("Systems Limited, Lahore | Jan 2021 – Present"),
        line("• Architected a lakehouse on Azure Data Lake and Databricks processing 2TB+"),
        line("daily across 40 source systems."),
        line("• Built Airflow DAGs orchestrating 120+ pipelines with SLA alerting and"),
        line("automatic retries."),
        line("• Mentored four engineers and led code reviews for the analytics platform."),
        line("Data Engineer", bold = true),
        line("10Pearls, Lahore | Mar 2018 – Dec 2020"),
        line("• Migrated legacy ETL jobs to Spark, reducing batch windows from 6 hours to 90"),
        line("minutes."),
        line("• Implemented dbt models and tests covering revenue and retention marts."),
        line("BI Developer", bold = true),
        line("NetSol Technologies, Lahore | Jul 2016 – Feb 2018"),
        line("• Delivered Power BI dashboards for finance and operations leadership."),
        line("• Automated month-end reporting, saving 20 analyst hours every month."),
        line("Junior Data Analyst", bold = true),
        line("Ovex Technologies, Lahore | Aug 2015 – Jun 2016"),
        line("• Built SQL reports and Excel models for customer success teams."),
        line("Data Intern", bold = true),
        line("Techlogix, Lahore | Jun 2015 – Aug 2015"),
        line("• Prototyped a churn model in Python and presented findings to leadership."),
        line("EDUCATION", bold = true),
        line("The University of Lahore | 2015 - 2019 | GPA: 3.44 | Dean's Top 5%"),
        line("CERTIFICATIONS & TRAINING", bold = true),
        line("• AWS Certified Data Analytics – Specialty"),
        line("• Google Cloud Professional Data Engineer"),
        line("• Microsoft Certified: Azure Data Engineer Associate"),
        line("ACHIEVEMENTS", bold = true),
        line("• Winner, National Data Hackathon 2023"),
        line("• Dean's Top 5% scholarship, University of Lahore"),
        line("• Speaker at PyData Lahore 2022"),
    )

    @Test
    fun `parses complete bullets roles summary skills education and confidence`() {
        val result = GoldStandardCvParser.parseDetailed(cvFixture())
        val cv = result.profile

        // -- roles, companies and dates ------------------------------------
        assertEquals("all five roles must survive", 5, cv.experiences.size)
        val companies = cv.experiences.map { it.employer }
        assertTrue(companies[0], companies[0].startsWith("Systems Limited"))
        assertTrue(companies[1], companies[1].startsWith("10Pearls"))
        assertTrue(companies[2], companies[2].startsWith("NetSol Technologies"))
        assertTrue(companies[3], companies[3].startsWith("Ovex Technologies"))
        assertTrue(companies[4], companies[4].startsWith("Techlogix"))

        assertEquals("Jan 2021", cv.experiences[0].startYm)
        assertEquals("Present", cv.experiences[0].endYm)
        assertEquals("Jan 2021 - Present", cv.experiences[0].dateRange)
        assertEquals("Mar 2018", cv.experiences[1].startYm)
        assertEquals("Dec 2020", cv.experiences[1].endYm)
        assertEquals("Jul 2016", cv.experiences[2].startYm)
        assertEquals("Feb 2018", cv.experiences[2].endYm)
        assertEquals("Aug 2015", cv.experiences[3].startYm)
        assertEquals("Jun 2016", cv.experiences[3].endYm)
        assertEquals("Jun 2015", cv.experiences[4].startYm)
        assertEquals("Aug 2015", cv.experiences[4].endYm)
        assertTrue(cv.experiences.all { it.dateRange.isNotBlank() })

        // -- wrapped bullets are stitched, never truncated -----------------
        val bullets = cv.bullets
        assertEquals(9, bullets.size)
        assertTrue(
            "first bullet must include its wrapped tail",
            bullets[0].contains("daily across 40 source systems."),
        )
        assertTrue(
            "second bullet must include its wrapped tail",
            bullets[1].contains("automatic retries."),
        )
        assertTrue(bullets[3].contains("minutes."))
        assertFalse(
            "no bullet may end on a conjunction/comma",
            bullets.any { Regex("""(?i)(?:[,;:]|\b(and|for|with|using|across|to|of|in))$""").containsMatchIn(it) },
        )
        assertFalse("double bullets must never be stored", bullets.any { it.contains("• •") })
        assertFalse("stored bullets keep no leading glyph", bullets.any { it.trimStart().startsWith("•") })

        // -- summary is complete, not a placeholder ------------------------
        assertTrue(cv.summary.length > 250)
        assertTrue(cv.summary.contains("8+ years designing"))
        assertTrue(cv.summary.contains("mentoring four junior engineers."))
        assertFalse(cv.summary.endsWith("..."))

        // -- skills from Category: value lines -----------------------------
        val skills = cv.skills.map { it.lowercase() }
        listOf(
            "python", "sql", "scala", "snowflake", "databricks", "bigquery",
            "apache airflow", "dbt", "kafka", "azure data factory", "terraform",
        ).forEach { expected ->
            assertTrue("missing skill: $expected", skills.contains(expected))
        }

        // -- education -----------------------------------------------------
        assertEquals(1, cv.education.size)
        val education = cv.education.first()
        assertEquals("The University of Lahore", education.institution)
        assertEquals("2015 - 2019", education.dateRange)
        assertTrue(education.credential.contains("GPA: 3.44"))
        assertTrue(education.credential.contains("Dean's Top 5%"))

        // -- certifications and achievements stay separate ------------------
        assertEquals(3, cv.certifications.size)
        assertEquals(3, cv.achievements.size)
        assertTrue(cv.certifications.any { it.contains("AWS Certified") })
        assertTrue(cv.achievements.any { it.contains("National Data Hackathon") })
        assertFalse(cv.certifications.any { it.contains("Hackathon") })
        assertFalse(cv.achievements.any { it.contains("AWS Certified") })
        assertFalse((cv.certifications + cv.achievements).any { it.contains("• •") })

        // -- audit confidence ----------------------------------------------
        assertTrue("confidence was ${result.confidence}", result.confidence >= 90)
        assertTrue(result.gaps.isEmpty())
        assertTrue(cv.diagnostics.any { it.contains("3-pass ensemble") })
    }

    @Test
    fun `plain text route keeps wrapped bullets and section order`() {
        val raw = cvFixture().joinToString("\n") { it.text }
        val parsed = CvTextParser.parse(raw)
        assertEquals(5, parsed.experiences.size)
        assertTrue(parsed.bullets.any { it.contains("daily across 40 source systems.") })
        assertEquals("2015 - 2019", parsed.education.first().dateRange)
        assertTrue(parsed.summary.contains("mentoring four junior engineers."))
        assertFalse(parsed.bullets.any { it.contains("• •") })
    }
}
