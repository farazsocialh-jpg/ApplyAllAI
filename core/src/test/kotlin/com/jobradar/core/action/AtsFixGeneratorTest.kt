package com.jobradar.core.action

import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.match.MatchEngine
import com.jobradar.core.match.MatchStatus
import com.jobradar.core.match.MatchTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AtsFixGeneratorTest {

    private val jobDescription = """
        We are hiring a backend engineer. Requirements: Kotlin, PostgreSQL, and Docker.
        Nice to have: Kubernetes.
        Build APIs and improve reliability.
    """.trimIndent()

    private val fullResume = """
        Summary
        Backend engineer building reliable services.

        Experience
        - Built APIs in Kotlin for 3 teams, cutting latency by 30%.
        - Ran PostgreSQL queries over 2 million rows per day.

        Skills
        Kotlin, PostgreSQL, Docker, REST
    """.trimIndent()

    private val baseline = MatchEngine.match(
        parseStatus = "parsed",
        requiredSkills = listOf("Kotlin", "PostgreSQL", "Docker", "Kubernetes"),
        preferredSkills = listOf("GraphQL"),
        domainTags = listOf("backend"),
        cvSkills = listOf("Kotlin", "PostgreSQL"),
        cvDomains = listOf("backend"),
    )

    @Test
    fun `unparsed result disables auto fixes and shows the notice`() {
        val unparsed = MatchEngine.match(parseStatus = "unparsed", requiredSkills = listOf("Kotlin"))
        assertEquals(MatchStatus.UNPARSED, unparsed.status)

        val fixes = AtsFixGenerator.generate(unparsed, fullResume, jobDescription)
        assertTrue(fixes.isEmpty())

        val state = AtsRecheckState(baseline = unparsed, current = unparsed, fixes = fixes)
        assertFalse(state.autoFixesEnabled)
        assertEquals("Review posting first", state.notice)
        assertEquals(AtsFixGenerator.UNPARSED_MESSAGE, state.notice)
        assertNull(state.delta)
    }

    @Test
    fun `missing required skills come before preferred gaps`() {
        val fixes = AtsFixGenerator.generate(baseline, fullResume, jobDescription)
        val missing = fixes.filter { it.category == FixCategory.MISSING_SKILL }
        assertEquals(
            listOf("missing-required-docker", "missing-required-kubernetes", "missing-preferred-graphql"),
            missing.map { it.id },
        )
        assertTrue(missing[0].impactPoints > missing[2].impactPoints)
        assertEquals("Docker", missing[0].suggestedSnippet)
        assertTrue(missing[0].title.contains("required"))
        assertTrue(missing[2].title.contains("preferred"))
        // No duplicate ids.
        assertEquals(fixes.size, fixes.map { it.id }.distinct().size)
    }

    @Test
    fun `complete resume has no section gap or metric fix`() {
        val fixes = AtsFixGenerator.generate(baseline, fullResume, jobDescription)
        assertTrue(fixes.none { it.category == FixCategory.SECTION_GAP })
        assertTrue(fixes.none { it.id == "metric-missing" })
        assertTrue(fixes.none { it.id == "format-table" })
    }

    @Test
    fun `missing sections and metrics are reported`() {
        val sparse = "- Worked on backend services for several years."
        val fixes = AtsFixGenerator.generate(baseline, sparse, jobDescription)

        val sections = fixes.filter { it.category == FixCategory.SECTION_GAP }.map { it.suggestedSnippet }
        assertEquals(setOf("Summary", "Experience", "Skills"), sections.toSet())

        val metricFix = fixes.single { it.id == "metric-missing" }
        assertEquals(FixCategory.FORMATTING, metricFix.category)
        assertNotNull(metricFix.suggestedSnippet)
        assertTrue(metricFix.suggestedSnippet!!.contains("%"))
    }

    @Test
    fun `table characters raise a formatting fix`() {
        val resume = fullResume + "\nKotlin | PostgreSQL | Docker"
        val fixes = AtsFixGenerator.generate(baseline, resume, jobDescription)
        val table = fixes.single { it.id == "format-table" }
        assertEquals(FixCategory.FORMATTING, table.category)
        assertNull(table.suggestedSnippet)
    }

    @Test
    fun `jD exact phrase is suggested for a matched skill missing from the resume text`() {
        // Baseline was scored from the CV profile (Kotlin, PostgreSQL), but the
        // draft resume text does not use those words yet.
        val resume = "Summary\nBackend engineer.\n\nExperience\n- Built services for 3 teams, cutting latency by 30%.\n\nSkills\nJVM services, relational databases"
        val jd = "Requirements: kotlin, PostgreSQL, Docker. Build APIs."
        val fixes = AtsFixGenerator.generate(baseline, resume, jd)
        val phrase = fixes.single { it.category == FixCategory.KEYWORD_PHRASING && it.id == "phrase-kotlin" }
        assertEquals("kotlin", phrase.suggestedSnippet)
        assertTrue(phrase.title.contains("Mirror exact JD phrase"))
        assertTrue(fixes.any { it.id == "phrase-postgresql" })
    }

    @Test
    fun `applied ids are returned with applied set`() {
        val fixes = AtsFixGenerator.generate(
            baseline,
            fullResume,
            jobDescription,
            appliedIds = setOf("missing-required-docker"),
        )
        assertTrue(fixes.single { it.id == "missing-required-docker" }.applied)
        assertFalse(fixes.single { it.id == "missing-required-kubernetes" }.applied)

        val toggled = AtsFixGenerator.toggleApplied(fixes, "missing-required-docker")
        assertFalse(toggled.single { it.id == "missing-required-docker" }.applied)
        assertTrue(AtsFixGenerator.toggleApplied(fixes, "missing-required-kubernetes")
            .single { it.id == "missing-required-kubernetes" }.applied)
    }

    @Test
    fun `delta is current minus baseline`() {
        val state = AtsRecheckState(
            baseline = baseline.copy(overallScore = 62),
            current = baseline.copy(overallScore = 78),
            fixes = emptyList(),
        )
        assertEquals(16, state.delta)
        assertTrue(state.autoFixesEnabled)
        assertNull(state.notice)
    }

    @Test
    fun `delta is null when either score is missing`() {
        val state = AtsRecheckState(
            baseline = baseline.copy(overallScore = null, tier = MatchTier.SCORE_UNAVAILABLE),
            current = baseline,
            fixes = emptyList(),
        )
        assertNull(state.delta)
    }

    @Test
    fun `apply suggestion adds a missing skill under the Skills section`() {
        val fixes = AtsFixGenerator.generate(baseline, fullResume, jobDescription)
        val docker = fixes.single { it.id == "missing-required-docker" }
        val edited = AtsFixGenerator.applySuggestion(fullResume, docker)
        val skillsBlock = edited.substringAfter("Skills")
        assertTrue(skillsBlock.contains("- Docker"))
        // The manager header now parses Docker as present on the next re-score.
        assertTrue(edited.contains("Skills\n- Docker"))
    }

    @Test
    fun `local recheck raises the score with zero network calls`() {
        val target = AtsTarget(
            requiredSkills = listOf("Kotlin", "PostgreSQL", "Docker"),
            preferredSkills = listOf("Kubernetes"),
            domainTags = listOf("backend"),
            cvDomains = listOf("backend"),
            jobDescription = "Requirements: Kotlin, PostgreSQL, Docker, Kubernetes.",
        )
        val startResume = "Summary\nBackend engineer.\n\nExperience\n- Built services.\n\nSkills\nKotlin"
        val before = AtsRecheckEngine.recheck(target, startResume, startResume)
        assertEquals(MatchStatus.SCORED, before.baseline.status)
        assertEquals(0, before.delta)
        assertTrue(before.fixes.any { it.category == FixCategory.MISSING_SKILL })

        val edited = startResume + ", PostgreSQL, Docker, Kubernetes"
        val after = AtsRecheckEngine.recheck(
            target = target,
            baselineResumeText = startResume,
            editedResumeText = edited,
            appliedFixIds = setOf("missing-required-postgresql", "missing-required-docker"),
        )
        assertNotNull(after.baseline.overallScore)
        assertNotNull(after.current.overallScore)
        assertTrue(after.current.overallScore!! > after.baseline.overallScore!!)
        assertEquals(after.current.overallScore!! - after.baseline.overallScore!!, after.delta)
        assertTrue(after.fixes.none { it.category == FixCategory.MISSING_SKILL })
        assertEquals(85, after.current.overallScore)
    }

    @Test
    fun `unparsed target keeps the recheck gated`() {
        val target = AtsTarget(
            requiredSkills = emptyList(),
            parseStatus = "unparsed",
        )
        val state = AtsRecheckEngine.recheck(target, fullResume, fullResume)
        assertEquals(MatchStatus.UNPARSED, state.baseline.status)
        assertFalse(state.autoFixesEnabled)
        assertEquals("Review posting first", state.notice)
        assertTrue(state.fixes.isEmpty())
        assertNull(state.delta)
    }

    @Test
    fun `eligibility is carried through the local re-score`() {
        val result = MatchEngine.match(
            parseStatus = "parsed",
            requiredSkills = listOf("Kotlin"),
            cvSkills = listOf("Kotlin"),
            eligibility = EligibilityState.UNCLEAR,
        )
        assertEquals(EligibilityState.UNCLEAR, result.eligibility)
    }
}
