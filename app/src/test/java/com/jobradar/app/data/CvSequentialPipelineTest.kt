package com.jobradar.app.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CvSequentialPipelineTest {

    private fun lines(vararg texts: String): List<StyledLine> = texts.mapIndexed { index, text ->
        StyledLine(
            text = text,
            page = if (index < 6) 1 else 2,
            x = 0f,
            y = index * 18f,
            fontSize = 10f,
            isBold = index == 0,
        )
    }

    @Test
    fun `fast runs first then ner receives the original text and the fast profile`() = runBlocking {
        val source = lines(
            "Jane Doe",
            "jane@example.com",
            "EXPERIENCE",
            "Data Analyst",
            "Northwind Labs | Jan 2020 - Present",
            "Built SQL reports with Python",
        )
        val order = mutableListOf<String>()
        var nerReceivedOriginal = false
        var nerReceivedFast = false

        val result = CvPipeline.parseWith(
            lines = source,
            fastProvider = {
                order += "fast"
                GoldStandardCvParser.parseDetailed(it)
            },
            nerProvider = { nerLines, fastProfile ->
                order += "ner"
                nerReceivedOriginal = nerLines.map { it.text } == source.map { it.text }
                nerReceivedFast = fastProfile.fullName == "Jane Doe"
                NerAnalysis(completed = false, failureReason = "Test device has no NER model.")
            },
            onStage = { order += "stage:${it.name}" },
        )

        assertEquals(
            listOf(
                "stage:FAST", "fast",
                "stage:NER", "ner",
                "stage:RECONCILIATION",
                "stage:COMPLETE",
            ),
            order,
        )
        assertTrue("NER did not receive the original text", nerReceivedOriginal)
        assertTrue("NER did not receive the Fast output as context", nerReceivedFast)
        assertFalse(result.nerCompleted)
        assertTrue("degraded result was not marked", result.quality.degraded)
        assertEquals(listOf("ner"), result.quality.unavailableStages)
        assertEquals(listOf("ner"), result.profile.degradedStages)
        assertTrue(result.profile.diagnostics.any { it.contains("Degraded result") })
        assertTrue(result.profile.stageTimingsMs.keys.containsAll(listOf("fast_ms", "ner_ms", "reconciliation_ms")))
    }

    @Test
    fun `reconciliation rejects unsupported ner values and keeps real conflicts unresolved`() {
        val source = lines(
            "Jane Doe",
            "jane@example.com | jane.alt@example.com",
            "EXPERIENCE",
            "Data Analyst",
            "Northwind Labs | Jan 2020 - Present",
            "Built SQL reports with Python",
            "Green Lab Research Assistant 2022 - 2023",
            "SKILLS",
            "SQL, Python, Kotlin, High Performance Liquid Chromatography",
            "LANGUAGES",
            "English, Arabic",
            "EDUCATION",
            "BSc Chemistry | Example University | 2015 - 2019",
            "State University MSc Environmental Science 2020 - 2022",
        )
        val fast = GoldParseResult(
            profile = StructuredCvProfile(
                fullName = "Jane Doe",
                contactEmail = "jane@example.com",
                skills = listOf("SQL", "Python"),
                experiences = listOf(
                    ExperienceEntry(
                        title = "Data Analyst",
                        employer = "Northwind Labs",
                        startYm = "Jan 2020",
                        endYm = "Present",
                    ),
                ),
                education = listOf(
                    EducationEntry(
                        institution = "Example University",
                        credential = "BSc Chemistry",
                        startYm = "2015",
                        endYm = "2019",
                    ),
                ),
            ),
            confidence = 90,
            gaps = emptyList(),
            diagnostics = emptyList(),
        )
        val ner = NerAnalysis(
            entities = listOf(
                NerEntity("NAME", "Jane Doe", 0.99f),
                NerEntity("EMAIL", "jane.alt@example.com", 0.90f),
                NerEntity("SKILL", "Kotlin", 0.92f),
                NerEntity("SKILL", "High Performance Liquid Chromatography", 0.90f),
                NerEntity("SKILL", "Ghost Skill", 0.99f),
                NerEntity("LANGUAGE", "English", 0.93f),
                NerEntity("LANGUAGE", "Arabic", 0.93f),
                NerEntity("TITLE", "Research Assistant", 0.88f),
                NerEntity("COMPANY", "Green Lab", 0.88f),
                NerEntity("DEGREE", "MSc Environmental Science", 0.90f),
                NerEntity("INSTITUTION", "State University", 0.90f),
            ),
            relationships = listOf(
                NerRelationship(
                    type = "title_at_employer",
                    sourceLabel = "COMPANY",
                    sourceText = "Green Lab",
                    targetLabel = "TITLE",
                    targetText = "Research Assistant",
                    confidence = 0.88f,
                ),
                NerRelationship(
                    type = "degree_at_institution",
                    sourceLabel = "INSTITUTION",
                    sourceText = "State University",
                    targetLabel = "DEGREE",
                    targetText = "MSc Environmental Science",
                    confidence = 0.90f,
                ),
            ),
            avgConfidence = 0.9f,
            completed = true,
        )

        val result = CvReconciler.reconcile(
            lines = source,
            rawText = source.joinToString("\n") { it.text },
            fast = fast,
            ner = ner,
        )
        val profile = result.profile

        assertEquals(1, result.rejectedNerEntities)
        assertEquals("jane@example.com", profile.contactEmail)
        val email = profile.provenance.first { it.field == "contactEmail" }
        assertEquals(FieldValidationStatus.CONFLICT, email.validationStatus)
        assertTrue(email.conflictingValues.contains("jane.alt@example.com"))
        assertTrue(result.conflicts.any { it.field == "contactEmail" && !it.resolved })

        assertTrue("missing phone should be NOT_FOUND", profile.provenance.any {
            it.field == "phone" && it.validationStatus == FieldValidationStatus.NOT_FOUND
        })
        assertTrue(profile.skills.containsAll(listOf("SQL", "Python", "Kotlin", "HPLC")))
        assertFalse(profile.skills.any { it.contains("Ghost", ignoreCase = true) })
        val hplc = profile.provenance.first { it.field.startsWith("skills[") && it.value == "HPLC" }
        assertEquals(listOf("ner"), hplc.parsers)
        assertEquals(FieldValidationStatus.HIGH_CONFIDENCE, hplc.validationStatus)
        assertTrue(hplc.evidence.contains("Liquid Chromatography"))

        assertTrue(profile.experiences.any { it.title == "Research Assistant" && it.employer == "Green Lab" })
        assertTrue(profile.education.any { it.institution == "State University" && it.credential == "MSc Environmental Science" })
        assertTrue(profile.languages.containsAll(listOf("English", "Arabic")))
        assertTrue(profile.provenance.any { it.field == "fullName" && it.validationStatus == FieldValidationStatus.VERIFIED })
        assertNotNull(profile.provenance.first { it.field == "fullName" }.page)
    }

    @Test
    fun `invalid or reversed dates are cleared and marked for review`() {
        val source = lines(
            "Jane Doe",
            "EXPERIENCE",
            "Analyst",
            "Northwind Labs | 2024 - 2020",
        )
        val fast = GoldParseResult(
            profile = StructuredCvProfile(
                fullName = "Jane Doe",
                experiences = listOf(
                    ExperienceEntry(title = "Analyst", employer = "Northwind Labs", startYm = "2024", endYm = "2020"),
                ),
            ),
            confidence = 80,
            gaps = emptyList(),
            diagnostics = emptyList(),
        )

        val result = CvReconciler.reconcile(
            lines = source,
            rawText = source.joinToString("\n") { it.text },
            fast = fast,
            ner = NerAnalysis(completed = false, failureReason = "NER skipped."),
        )

        assertEquals("", result.profile.experiences.single().startYm)
        assertEquals("", result.profile.experiences.single().endYm)
        val date = result.profile.provenance.first { it.field == "experiences[0].dates" }
        assertEquals(FieldValidationStatus.NEEDS_REVIEW, date.validationStatus)
        assertTrue(date.issue.contains("after the end date"))
        assertTrue(result.conflicts.any { it.field == "experiences[0].dates" })
        assertTrue(result.profile.diagnostics.any { it.contains("Degraded result") })
        assertEquals("Start date is after the end date.", CvReconciler.dateIssue("2024-01", "2020-01", 2026))
        assertEquals(null, CvReconciler.dateIssue("Jan 2020", "Present", 2026))
        assertNotNull(CvReconciler.dateIssue("20xx", "2020", 2026))
    }
}
