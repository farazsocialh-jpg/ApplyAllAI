package com.jobradar.app.data

import com.jobradar.core.match.CvDomainConsensus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GoldStandardCvMetricsTest {

    @Test
    fun `entity deduplication and merge keep stage-1 skills`() {
        val base = StructuredCvProfile(
            fullName = "Amina Tariq",
            skills = (1..45).map { "Skill$it" },
        )
        val entities = listOf(
            NerEntity("SKILL", "Kotlin", 0.91f),
            NerEntity("SKILL", "kotlin", 0.78f),
            NerEntity("EMAIL", "amina@example.invalid", 0.88f),
            NerEntity("DEGREE", "BS Computer Science", 0.85f),
            NerEntity("INSTITUTION", "NUST", 0.84f),
        )

        val deduped = ResumeNerParser.deduplicateEntities(entities)
        assertEquals(4, deduped.size)

        val merged = ResumeNerParser.mergeIntoProfile(base, deduped)
        assertEquals(46, merged.skills.size)
        assertEquals("amina@example.invalid", merged.contactEmail)
        assertEquals(1, merged.education.size)
        assertEquals("NUST", merged.education.first().institution)
    }

    @Test
    fun `gold standard corpus keeps names, most skills and a consensus domain`() {
        val raw = javaClass.classLoader!!.getResource("cv_gold_standard.json")!!.readText()
        val entries = Json.parseToJsonElement(raw).jsonArray
        var matchedSkills = 0
        var expectedSkillTotal = 0

        for (entry in entries) {
            val item = entry.jsonObject
            val text = item.getValue("text").jsonPrimitive.content
            val expected = item.getValue("expected").jsonObject
            val lines = text.lines().mapIndexed { lineIndex, value ->
                StyledLine(
                    text = value,
                    page = 1,
                    x = 0f,
                    y = lineIndex * 18f,
                    fontSize = 10f,
                    isBold = lineIndex == 0,
                )
            }
            val profile = GoldStandardCvParser.parseDetailed(lines).profile
            assertEquals(expected.getValue("fullName").jsonPrimitive.content, profile.fullName)

            val gotSkills = profile.skills.map { it.lowercase() }.toSet()
            val wantedSkills = expected.getValue("skills").jsonArray
                .map { it.jsonPrimitive.content.lowercase() }
            matchedSkills += wantedSkills.count { it in gotSkills }
            expectedSkillTotal += wantedSkills.size

            val opinion1 = CvDomainConsensus.analyzeExtracted(
                titles = profile.experiences.map { it.title },
                skills = profile.skills,
                education = profile.education.map { "${it.credential} ${it.institution}" },
                summary = profile.summary,
            )
            val opinion2 = CvDomainConsensus.analyzeRawText(text)
            val consensus = CvDomainConsensus.reconcile(opinion1, opinion2, profile.experiences.size)
            assertTrue(consensus.confidence in 0f..1f)
        }

        val recall = matchedSkills.toDouble() / expectedSkillTotal.coerceAtLeast(1)
        assertTrue("Skill recall too low: $recall", recall >= 0.5)
    }
}
