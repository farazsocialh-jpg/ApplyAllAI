package com.jobradar.core.audit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CvAuditEngineTest {

    private fun cleanSignals() = CvSignals(
        impact = ImpactSignals(totalBullets = 10, quantifiedBullets = 10),
        marketFit = MarketFitSignals(
            demandSkills = listOf("kotlin", "postgresql"),
            lastUsedMonthsAgo = mapOf("kotlin" to 0, "postgresql" to 0),
        ),
        ats = AtsSignals(),
        language = LanguageSignals(
            totalBullets = 10, passiveVoiceBullets = 0, clicheBullets = 0,
            missingActionVerbBullets = 0, overlongBullets = 0,
        ),
        hygiene = HygieneSignals(
            totalDateStamps = 6, inconsistentDateFormats = 0, brokenLinks = 0,
            duplicateEntries = 0, spellingErrors = 0,
        ),
    )

    @Test
    fun `pillar weights sum to one hundred`() {
        assertEquals(100, AuditPillar.totalWeight)
    }

    @Test
    fun `clean cv scores one hundred and top band`() {
        val result = CvAuditEngine.score(cleanSignals())
        assertEquals(100.0, result.total, 1e-6)
        assertEquals(100, result.displayedTotal)
        assertEquals(ScoreBand.TOP_ONE_PERCENT_SNIPER, result.band)
        assertTrue(result.pillars.all { it.deductions.isEmpty() })
    }

    @Test
    fun `scanned image pdf deducts eight from ats`() {
        val signals = cleanSignals().copy(ats = AtsSignals(isScannedImagePdf = true))
        val result = CvAuditEngine.score(signals)
        assertEquals(12.0, result.pillar(AuditPillar.ATS_PARSEABILITY).score, 1e-6)
        assertEquals(92, result.displayedTotal)
    }

    @Test
    fun `ats deductions stack and clamp at zero`() {
        val ats = AtsSignals(
            isScannedImagePdf = true,
            hasScrambledColumns = true,
            nonStandardSectionHeaders = 3,
            missingContactInfo = true,
            fileSizeBytes = 3L * 1024 * 1024,
        )
        val result = CvAuditEngine.score(cleanSignals().copy(ats = ats))
        assertEquals(0.0, result.pillar(AuditPillar.ATS_PARSEABILITY).score, 1e-6)
    }

    @Test
    fun `impact uses the 35 percent metric target`() {
        // 2 quantified => 2 / (0.35 * 10) = 0.5714… => 30 * 0.5714… = 17.142857…
        val impact = ImpactSignals(totalBullets = 10, quantifiedBullets = 2)
        val result = CvAuditEngine.score(cleanSignals().copy(impact = impact))
        assertEquals(30.0 * 2.0 / 3.5, result.pillar(AuditPillar.QUANTIFIABLE_IMPACT).score, 1e-6)
        assertEquals(0.35, CvAuditEngine.IMPACT_METRIC_RATIO, 1e-9)
    }

    @Test
    fun `impact reaches full credit at the 35 percent target`() {
        // 4 of 10 bullets carry a metric, which clears 0.35 * 10 = 3.5.
        val impact = ImpactSignals(totalBullets = 10, quantifiedBullets = 4)
        val result = CvAuditEngine.score(cleanSignals().copy(impact = impact))
        assertEquals(30.0, result.pillar(AuditPillar.QUANTIFIABLE_IMPACT).score, 1e-6)
    }

    @Test
    fun `scope and stakeholder bullets earn half credit without a metric`() {
        // 4 scope-only bullets count as 4 * 0.5 = 2 quantified bullets.
        val impact = ImpactSignals(
            totalBullets = 10,
            quantifiedBullets = 0,
            scopeOrStakeholderBullets = 4,
        )
        val pillar = CvAuditEngine.score(cleanSignals().copy(impact = impact))
            .pillar(AuditPillar.QUANTIFIABLE_IMPACT)
        assertEquals(30.0 * 2.0 / 3.5, pillar.score, 1e-6)
        assertTrue(pillar.score > 0.0)
        assertTrue(pillar.deductions.any { it.reason.contains("target 35%") })
        assertTrue(pillar.deductions.any { it.reason.contains("half credit") })
    }

    @Test
    fun `empty cv does not divide by zero`() {
        val result = CvAuditEngine.score(
            cleanSignals().copy(
                impact = ImpactSignals(totalBullets = 0, quantifiedBullets = 0),
                language = LanguageSignals(0, 0, 0, 0, 0),
                hygiene = HygieneSignals(0, 0, 0, 0, 0),
            ),
        )
        assertTrue(result.total.isFinite())
        // No bullets means zero impact, but the CV can still parse and still shows live skills.
        assertEquals(70, result.displayedTotal)
        assertEquals(ScoreBand.PASSABLE_NOT_MEMORABLE, result.band)
    }

    @Test
    fun `market fit decays with the 36 month half life`() {
        assertEquals(36.0, MarketFitSignals(emptyList(), emptyMap()).halfLifeMonths, 1e-9)
        val signals = MarketFitSignals(
            demandSkills = listOf("kotlin", "postgresql"),
            lastUsedMonthsAgo = mapOf("kotlin" to 0, "postgresql" to 36),
        )
        val result = CvAuditEngine.score(cleanSignals().copy(marketFit = signals))
        assertEquals(15.0, result.pillar(AuditPillar.LIVE_MARKET_FIT).score, 1e-6)
    }

    @Test
    fun `no dated evidence for a demand skill scores zero coverage`() {
        val signals = MarketFitSignals(
            demandSkills = listOf("kotlin", "postgresql"),
            lastUsedMonthsAgo = mapOf("kotlin" to 0, "postgresql" to null),
        )
        val result = CvAuditEngine.score(cleanSignals().copy(marketFit = signals))
        assertEquals(10.0, result.pillar(AuditPillar.LIVE_MARKET_FIT).score, 1e-6)
    }

    @Test
    fun `stale evidence beyond the age window scores zero`() {
        val signals = MarketFitSignals(
            demandSkills = listOf("kotlin"),
            lastUsedMonthsAgo = mapOf("kotlin" to 61),
        )
        val result = CvAuditEngine.score(cleanSignals().copy(marketFit = signals))
        assertEquals(0.0, result.pillar(AuditPillar.LIVE_MARKET_FIT).score, 1e-6)
    }

    @Test
    fun `no demand skills is reported instead of scored`() {
        val result = CvAuditEngine.score(
            cleanSignals().copy(marketFit = MarketFitSignals(emptyList(), emptyMap())),
        )
        val pillar = result.pillar(AuditPillar.LIVE_MARKET_FIT)
        assertEquals(0.0, pillar.score, 1e-6)
        assertTrue(pillar.deductions.isNotEmpty())
    }

    @Test
    fun `language penalties are proportional`() {
        val language = LanguageSignals(
            totalBullets = 10, passiveVoiceBullets = 3, clicheBullets = 2,
            missingActionVerbBullets = 4, overlongBullets = 2,
        )
        val result = CvAuditEngine.score(cleanSignals().copy(language = language))
        // 3 * (0.3/0.15=1) + 3 * (0.2/0.1=1) + 3 * (0.4/0.2=1) + 4 * (0.2/0.2=1) => 13 => 2
        assertEquals(2.0, result.pillar(AuditPillar.LANGUAGE_AND_CLARITY).score, 1e-6)
    }

    @Test
    fun `bands follow the documented ranges`() {
        assertEquals(ScoreBand.AUTO_REJECT_BAIT, ScoreBand.of(0))
        assertEquals(ScoreBand.AUTO_REJECT_BAIT, ScoreBand.of(39))
        assertEquals(ScoreBand.INVISIBLE_IN_THE_PILE, ScoreBand.of(40))
        assertEquals(ScoreBand.INVISIBLE_IN_THE_PILE, ScoreBand.of(59))
        assertEquals(ScoreBand.PASSABLE_NOT_MEMORABLE, ScoreBand.of(60))
        assertEquals(ScoreBand.INTERVIEW_READY, ScoreBand.of(75))
        assertEquals(ScoreBand.INTERVIEW_READY, ScoreBand.of(89))
        assertEquals(ScoreBand.TOP_ONE_PERCENT_SNIPER, ScoreBand.of(90))
        assertEquals(ScoreBand.TOP_ONE_PERCENT_SNIPER, ScoreBand.of(100))
    }

    @Test
    fun `bullet analysis separates scope from metrics`() {
        val analysis = analyseBullets(
            listOf(
                "Led a team of 6 engineers to ship the billing migration",
                "Responsible for the weekly report across the team",
                "The release was delayed by the vendor",
                "Cut checkout latency by 40% across 2M sessions",
            ),
        )
        assertEquals(4, analysis.totalBullets)
        assertEquals(2, analysis.quantified)
        assertEquals(1, analysis.scopeWithoutMetric)
        assertEquals(1, analysis.passiveVoice)
        assertEquals(1, analysis.cliches)
    }
}
