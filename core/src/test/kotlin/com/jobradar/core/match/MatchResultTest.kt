package com.jobradar.core.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchResultTest {

    @Test
    fun `unparsed status is a hard gate with no fake score`() {
        val result = MatchEngine.match(
            parseStatus = "unparsed",
            requiredSkills = listOf("SQL", "Power BI"),
            cvSkills = listOf("SQL", "Power BI"),
        )
        assertEquals(MatchStatus.UNPARSED, result.status)
        assertNull(result.overallScore)
        assertNull(result.skillsScore)
        assertNull(result.experienceScore)
        assertNull(result.domainScore)
        assertEquals(MatchTier.SCORE_UNAVAILABLE, result.tier)
        assertTrue(result.isUnparsed)
    }

    @Test
    fun `empty required skills is also unparsed`() {
        val result = MatchEngine.match(parseStatus = "parsed", requiredSkills = emptyList())
        assertEquals(MatchStatus.UNPARSED, result.status)
        assertNull(result.overallScore)
    }

    @Test
    fun `scored result splits matched and missing with required first`() {
        val result = MatchEngine.match(
            parseStatus = "parsed",
            requiredSkills = listOf("SQL", "Power BI", "data_lineage"),
            preferredSkills = listOf("Bloomberg", "Asset Management"),
            domainTags = listOf("Asset Management"),
            minYearsExp = 5,
            cvSkills = listOf("SQL", "power_bi", "Data Lineage", "Asset Management"),
            cvYearsExp = 5,
            cvDomains = listOf("asset_management"),
        )
        assertEquals(MatchStatus.SCORED, result.status)
        assertEquals(90, result.skillsScore)
        assertEquals(100, result.experienceScore)
        assertEquals(100, result.domainScore)
        assertEquals(95, result.overallScore)
        assertEquals(MatchTier.STRONG_FIT, result.tier)
        assertEquals(listOf("SQL", "Power BI", "data_lineage"), result.matchedSkills.map { it.canonical })
        assertTrue(result.missingRequired.isEmpty())
        assertEquals(listOf("Bloomberg"), result.missingPreferred.map { it.canonical })
    }

    @Test
    fun `missing required skills appear before preferred`() {
        val result = MatchEngine.match(
            parseStatus = "parsed",
            requiredSkills = listOf("SQL", "MSCI"),
            preferredSkills = listOf("Bloomberg"),
            cvSkills = listOf("SQL"),
        )
        assertEquals(listOf("MSCI", "Bloomberg"), result.missingSkills.map { it.canonical })
        assertEquals("MSCI", result.missingRequired.single().canonical)
        assertEquals("Bloomberg", result.missingPreferred.single().canonical)
    }
}
