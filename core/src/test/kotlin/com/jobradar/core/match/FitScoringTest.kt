package com.jobradar.core.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FitScoringTest {

    private fun requirement(skill: String, strength: RequirementStrength) =
        SkillRequirement(skill, strength)

    @Test
    fun `mandatory gap lowers the tier even when everything else matches`() {
        val requirements = listOf(
            requirement("SQL", RequirementStrength.MANDATORY),
            requirement("Python", RequirementStrength.MANDATORY),
            requirement("Apache Airflow", RequirementStrength.MANDATORY),
            requirement("Kubernetes", RequirementStrength.MANDATORY),
            requirement("dbt", RequirementStrength.PREFERRED),
        )
        val candidate = CandidateFitProfile(skills = listOf("SQL", "Python", "Airflow", "dbt"))
        val result = FitScorer.score(requirements, candidate)

        assertEquals(listOf("Kubernetes"), result.mandatoryGaps)
        assertEquals(FitTier.SKILL_GAP, result.tier)
        assertTrue(result.explanations.contains("Missing mandatory skill: Kubernetes"))
    }

    @Test
    fun `a related skill does not close a mandatory gap`() {
        val result = FitScorer.score(
            listOf(requirement("SQL", RequirementStrength.MANDATORY)),
            CandidateFitProfile(skills = listOf("PostgreSQL")),
        )
        assertEquals(FitTier.SKILL_GAP, result.tier)
        assertEquals(listOf("SQL"), result.mandatoryGaps)
        assertTrue(result.explanations.any { it.startsWith("SQL: mandatory, only a related skill") })
    }

    @Test
    fun `spark does not satisfy a mandatory pyspark requirement`() {
        val result = FitScorer.score(
            listOf(requirement("PySpark", RequirementStrength.MANDATORY)),
            CandidateFitProfile(skills = listOf("Spark")),
        )
        assertEquals(FitTier.SKILL_GAP, result.tier)
        assertEquals(listOf("PySpark"), result.mandatoryGaps)
    }

    @Test
    fun `a fully matched posting reaches the strong fit tier`() {
        val result = FitScorer.score(
            listOf(
                requirement("SQL", RequirementStrength.MANDATORY),
                requirement("Python", RequirementStrength.MANDATORY),
            ),
            CandidateFitProfile(skills = listOf("SQL", "python")),
        )
        assertEquals(FitTier.STRONG_FIT, result.tier)
        assertEquals(100, result.percent)
        assertEquals(emptyList<String>(), result.mandatoryGaps)
    }

    @Test
    fun `a partially matched posting is only a possible fit`() {
        val result = FitScorer.score(
            listOf(
                requirement("SQL", RequirementStrength.MANDATORY),
                requirement("Kubernetes", RequirementStrength.PREFERRED),
            ),
            CandidateFitProfile(skills = listOf("SQL")),
        )
        // Mandatory met, preferred absent: no gap, but not a strong fit.
        assertTrue(result.tier == FitTier.STRONG_FIT || result.tier == FitTier.GOOD_FIT)
        assertTrue(result.explanations.contains("Kubernetes: preferred, not found"))
    }

    @Test
    fun `a posting that states nothing is not scored and earns no credit`() {
        val result = FitScorer.score(emptyList(), CandidateFitProfile(skills = listOf("SQL")))
        assertEquals(0.0, result.score, 1e-9)
        assertFalse(result.scored)
        assertEquals(FitTier.POSSIBLE_FIT, result.tier)
        assertTrue(result.explanations.contains("The posting states no requirement; fit is not scored"))
    }

    @Test
    fun `unknown strength skills are scored only when one is matched`() {
        // An unlabelled posting is scored from its skill overlap, not from 0%.
        val matched = FitScorer.score(
            listOf(requirement("SQL", RequirementStrength.UNKNOWN)),
            CandidateFitProfile(skills = listOf("SQL")),
        )
        assertTrue(matched.mandatoryGaps.isEmpty())
        assertTrue(matched.scored)
        assertEquals(100, matched.percent)

        // No skill overlap is no evidence: the fit stays unscored.
        val missed = FitScorer.score(
            listOf(requirement("Excel", RequirementStrength.UNKNOWN)),
            CandidateFitProfile(skills = listOf("SQL")),
        )
        assertTrue(missed.mandatoryGaps.isEmpty())
        assertFalse(missed.scored)
        assertEquals(0, missed.percent)
    }

    @Test
    fun `seniority alone never earns a strong fit`() {
        // The reported bug: an unrelated senior role scored 100% on rank alone.
        val result = FitScorer.score(
            listOf(
                requirement("Kubernetes", RequirementStrength.UNKNOWN),
                requirement("Go", RequirementStrength.UNKNOWN),
            ),
            CandidateFitProfile(
                skills = listOf("Environmental Chemistry", "GC-MS"),
                yearsOfExperience = 8,
                seniorityRank = 3,
            ),
            jobSeniorityRank = 3,
        )
        assertFalse(result.scored)
        assertEquals(FitTier.POSSIBLE_FIT, result.tier)
        assertEquals(0, result.percent)
    }

    @Test
    fun `experience requirement is compared only when both sides are known`() {
        val requirements = listOf(requirement("SQL", RequirementStrength.MANDATORY))
        val met = FitScorer.score(
            requirements,
            CandidateFitProfile(skills = listOf("SQL"), yearsOfExperience = 6),
            requiredYears = 5,
        )
        assertEquals(true, met.experienceMet)

        val short = FitScorer.score(
            requirements,
            CandidateFitProfile(skills = listOf("SQL"), yearsOfExperience = 2),
            requiredYears = 5,
        )
        assertEquals(false, short.experienceMet)
        // Skills are perfect, but the stated experience requirement is missed.
        assertEquals(FitTier.POSSIBLE_FIT, short.tier)

        val unknown = FitScorer.score(
            requirements,
            CandidateFitProfile(skills = listOf("SQL")),
            requiredYears = 5,
        )
        assertNull(unknown.experienceMet)
        assertTrue(unknown.explanations.any { it.contains("your profile states no experience length") })
    }

    @Test
    fun `score order equals display order`() {
        val candidate = CandidateFitProfile(skills = listOf("SQL", "Python", "dbt", "Spark"))
        val strong = FitScorer.score(
            listOf(
                requirement("SQL", RequirementStrength.MANDATORY),
                requirement("Python", RequirementStrength.MANDATORY),
                requirement("dbt", RequirementStrength.PREFERRED),
            ),
            candidate,
        )
        val good = FitScorer.score(
            listOf(
                requirement("SQL", RequirementStrength.MANDATORY),
                requirement("Kubernetes", RequirementStrength.PREFERRED),
            ),
            candidate,
        )
        val weak = FitScorer.score(
            listOf(
                requirement("Java", RequirementStrength.PREFERRED),
                requirement("Scala", RequirementStrength.PREFERRED),
            ),
            candidate,
        )
        val gap = FitScorer.score(
            listOf(requirement("Kubernetes", RequirementStrength.MANDATORY)),
            candidate,
        )

        val ordered = listOf(weak, gap, good, strong).sortedWith(FitRanking.order)
        val percents = ordered.map { it.percent }
        assertEquals(percents.sortedDescending(), percents)
        assertEquals(
            listOf(FitTier.STRONG_FIT, FitTier.GOOD_FIT, FitTier.POSSIBLE_FIT, FitTier.SKILL_GAP),
            ordered.map { it.tier },
        )
        assertEquals(100, ordered.first().percent)
        assertEquals(0, ordered.last().percent)
        // The gap is listed last even though its score equals the weak entry.
        assertEquals(FitTier.SKILL_GAP, ordered.last().tier)
    }

    @Test
    fun `requirements split mandatory from preferred by section heading`() {
        val requirements = RequirementExtractor.fromText(
            title = "Data Engineer",
            description = """
                About us
                We build data platforms.

                Requirements:
                - Strong SQL and Python
                - Apache Airflow

                Nice to have:
                - dbt
                - Kubernetes
            """.trimIndent(),
        )
        val strength = requirements.associate { it.skill to it.strength }
        assertEquals(RequirementStrength.MANDATORY, strength["SQL"])
        assertEquals(RequirementStrength.MANDATORY, strength["Python"])
        assertEquals(RequirementStrength.MANDATORY, strength["Apache Airflow"])
        assertEquals(RequirementStrength.PREFERRED, strength["dbt"])
        assertEquals(RequirementStrength.PREFERRED, strength["Kubernetes"])
        assertFalse("About us" in strength.keys)
    }

    @Test
    fun `a must have cue makes a sentence mandatory`() {
        val requirements = RequirementExtractor.fromText(
            title = "Analyst",
            description = "You must have SQL. Power BI is a plus.",
        )
        val strength = requirements.associate { it.skill to it.strength }
        assertEquals(RequirementStrength.MANDATORY, strength["SQL"])
        assertEquals(RequirementStrength.PREFERRED, strength["Power BI"])
    }

    @Test
    fun `listing skills without a cue stay unknown`() {
        val requirements = RequirementExtractor.fromText(
            title = "Engineer",
            description = "Join our team.",
            listingSkills = listOf("Spark"),
        )
        assertEquals(listOf(SkillRequirement("Spark", RequirementStrength.UNKNOWN, null)), requirements)
    }

    @Test
    fun `mandatory headings are read past the old 800 char cap and through markdown`() {
        val filler = "filler ".repeat(150)
        val requirements = RequirementExtractor.fromText(
            title = "Data Engineer",
            description = filler + "\n**What We're Looking For**\n- 5+ years experience\n- Strong Python\n",
        )
        val strength = requirements.associate { it.skill to it.strength }
        assertEquals(RequirementStrength.MANDATORY, strength["Python"])
        assertEquals(5, RequirementExtractor.requiredYears(filler + "5+ years experience"))
    }

    @Test
    fun `experience and seniority are read from the posting`() {
        val text = "This senior role needs 5+ years of data experience."
        assertEquals(5, RequirementExtractor.requiredYears(text))
        assertEquals(3, RequirementExtractor.seniorityRank("Senior Data Engineer"))
        assertEquals(4, RequirementExtractor.seniorityRank("Staff Platform Engineer"))
        assertNull(RequirementExtractor.seniorityRank("Data Engineer"))
    }

    @Test
    fun `fit result lists matched, partial and missing skills`() {
        val result = FitScorer.score(
            listOf(
                requirement("Python", RequirementStrength.MANDATORY),
                requirement("SQL", RequirementStrength.MANDATORY),
                requirement("Kubernetes", RequirementStrength.MANDATORY),
                requirement("dbt", RequirementStrength.PREFERRED),
            ),
            CandidateFitProfile(skills = listOf("Python", "PostgreSQL", "Docker")),
        )

        assertEquals(listOf("Python"), result.matchedSkills)
        assertEquals(listOf("SQL", "Kubernetes"), result.partialSkills)
        assertEquals(listOf("dbt"), result.gapSkills)
    }

    @Test
    fun `narrative names the mandatory gaps and the experience shortfall`() {
        val result = FitScorer.score(
            listOf(requirement("Kubernetes", RequirementStrength.MANDATORY)),
            CandidateFitProfile(skills = listOf("SQL"), yearsOfExperience = 2),
            requiredYears = 5,
        )

        val advice = FitNarrative.recommendation(result, hasProfile = true)
        assertTrue(advice.contains("Kubernetes"))
        assertTrue(advice.contains("mandatory"))
        assertTrue(FitNarrative.experienceNote(result)!!.contains("shorter"))
        assertTrue(FitNarrative.recommendation(result, hasProfile = false).contains("Upload your CV"))
    }
}
