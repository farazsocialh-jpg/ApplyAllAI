package com.jobradar.core.audit

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Phase 1 deterministic 5-pillar CV audit (spec 1.2).
 *
 * The spec fixes every pillar's weight and the shape of the rubric but leaves a few
 * penalty magnitudes open ("penalizes passive voice..." without numbers). Those
 * constants live in this object and are documented as Phase 1 calibration defaults,
 * so the score is reproducible and every deduction can be explained.
 */
enum class AuditPillar(val title: String, val maxScore: Int,
                       val weight: Int) {
    QUANTIFIABLE_IMPACT("Quantifiable Impact", 30, 30),
    LIVE_MARKET_FIT("Live Market Fit", 20, 20),
    ATS_PARSEABILITY("ATS Parseability", 20, 20),
    LANGUAGE_AND_CLARITY("Language & Clarity", 15, 15),
    HYGIENE_AND_CONSISTENCY("Hygiene & Consistency", 15, 15);

    companion object {
        /** Pillar weights must always sum to 100 (spec 1.2). */
        val totalWeight: Int
            get() = entries.sumOf { it.weight }
    }
}

data class Deduction(val reason: String, val points: Double)

data class PillarScore(
    val pillar: AuditPillar,
    val score: Double,
    val deductions: List<Deduction> = emptyList(),
) {
    val rounded: Int get() = score.roundToInt().coerceIn(0, pillar.maxScore)
    val max: Int get() = pillar.maxScore
}

/** Diagnostic bands from spec 1.2. */
enum class ScoreBand(val label: String, val min: Int, val max: Int) {
    AUTO_REJECT_BAIT("Auto-Reject Bait", 0, 39),
    INVISIBLE_IN_THE_PILE("Invisible in the Pile", 40, 59),
    PASSABLE_NOT_MEMORABLE("Passable, Not Memorable", 60, 74),
    INTERVIEW_READY("Interview Ready", 75, 89),
    TOP_ONE_PERCENT_SNIPER("Top 1% Sniper", 90, 100);

    companion object {
        fun of(score: Int): ScoreBand =
            entries.firstOrNull { score in it.min..it.max } ?: TOP_ONE_PERCENT_SNIPER
    }
}

data class ImpactSignals(
    val totalBullets: Int,
    val quantifiedBullets: Int,
    /** Bullets that name scope, team, or stakeholders but carry no metric. */
    val scopeOrStakeholderBullets: Int = 0,
)

data class MarketFitSignals(
    /** Top-25 demand skills for the active persona, canonical ESCO/O*NET labels. */
    val demandSkills: List<String>,
    /** Canonical skill label (lowercase) -> months since last supporting evidence; null = no dated evidence. */
    val lastUsedMonthsAgo: Map<String, Int?>,
    val maxEvidenceAgeMonths: Int = 60,
    val halfLifeMonths: Double = 36.0,
)

data class AtsSignals(
    val isScannedImagePdf: Boolean = false,
    val hasScrambledColumns: Boolean = false,
    val nonStandardSectionHeaders: Int = 0,
    val missingContactInfo: Boolean = false,
    val fileSizeBytes: Long = 0,
)

data class LanguageSignals(
    val totalBullets: Int,
    val passiveVoiceBullets: Int,
    val clicheBullets: Int,
    val missingActionVerbBullets: Int,
    val overlongBullets: Int,
)

data class HygieneSignals(
    val totalDateStamps: Int,
    val inconsistentDateFormats: Int,
    val brokenLinks: Int,
    val duplicateEntries: Int,
    val spellingErrors: Int,
)

data class CvSignals(
    val impact: ImpactSignals,
    val marketFit: MarketFitSignals,
    val ats: AtsSignals,
    val language: LanguageSignals,
    val hygiene: HygieneSignals,
)

data class CvAuditResult(val pillars: List<PillarScore>) {
    val total: Double = pillars.sumOf { it.score }
    val displayedTotal: Int = total.roundToInt().coerceIn(0, 100)
    val band: ScoreBand = ScoreBand.of(displayedTotal)

    fun pillar(pillar: AuditPillar): PillarScore =
        pillars.firstOrNull { it.pillar == pillar }
            ?: PillarScore(pillar, 0.0)
}

object CvAuditEngine {

    /** Patched spec 1.2: 30 * min(1, quantified / max(1, 0.35 * total)). */
    internal const val IMPACT_METRIC_RATIO = 0.35

    /** Partial credit for scope/stakeholder clarity "where metrics do not apply". */
    private const val IMPACT_SCOPE_CREDIT = 0.5

    private const val LN2 = 0.6931471805599453

    fun score(signals: CvSignals): CvAuditResult = CvAuditResult(
        pillars = listOf(
            quantifiableImpact(signals.impact),
            liveMarketFit(signals.marketFit),
            atsParseability(signals.ats),
            languageAndClarity(signals.language),
            hygieneAndConsistency(signals.hygiene),
        ),
    )

    private fun quantifiableImpact(signals: ImpactSignals): PillarScore {
        val pillar = AuditPillar.QUANTIFIABLE_IMPACT
        val total = max(1, signals.totalBullets)
        val quantified = signals.quantifiedBullets.coerceIn(0, total)
        val scopeOnly = signals.scopeOrStakeholderBullets.coerceIn(0, total - quantified)
        val effective = quantified + IMPACT_SCOPE_CREDIT * scopeOnly
        val score = pillar.maxScore * min(1.0, effective / (IMPACT_METRIC_RATIO * total))
        val deductions = buildList {
            if (quantified < total) {
                add(
                    Deduction(
                        reason = "$quantified of $total bullets carry a number, %, currency, or scale " +
                            "(target 35%). Scope/stakeholder-only bullets earn half credit.",
                        points = pillar.maxScore - score,
                    )
                )
            }
        }
        return PillarScore(pillar, score, deductions)
    }

    private fun liveMarketFit(signals: MarketFitSignals): PillarScore {
        val pillar = AuditPillar.LIVE_MARKET_FIT
        val demand = signals.demandSkills.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        if (demand.isEmpty()) {
            return PillarScore(
                pillar, 0.0,
                listOf(Deduction("No persona demand skills to measure coverage against.", pillar.maxScore.toDouble())),
            )
        }
        val coverage = demand.map { skill ->
            val months = signals.lastUsedMonthsAgo[skill]
            when {
                months == null -> 0.0
                months > signals.maxEvidenceAgeMonths -> 0.0
                else -> exp(-LN2 / signals.halfLifeMonths * months.coerceAtLeast(0))
            }
        }
        val weightedCoverage = coverage.sum() / demand.size
        val score = pillar.maxScore * weightedCoverage
        val missing = demand.filterIndexed { index, _ -> coverage[index] == 0.0 }
        val deductions = buildList {
            if (missing.isNotEmpty()) {
                add(
                    Deduction(
                        reason = "Missing or stale (over ${signals.maxEvidenceAgeMonths} months) evidence for " +
                            missing.take(6).joinToString(", ") + if (missing.size > 6) ", …" else "",
                        points = pillar.maxScore - score,
                    )
                )
            }
            if (missing.isEmpty() && score < pillar.maxScore) {
                add(
                    Deduction(
                        reason = "Evidence is older than 12 months, so recency-weighted coverage is below the maximum.",
                        points = pillar.maxScore - score,
                    )
                )
            }
        }
        return PillarScore(pillar, score, deductions)
    }

    private fun atsParseability(signals: AtsSignals): PillarScore {
        val pillar = AuditPillar.ATS_PARSEABILITY
        val deductions = buildList {
            if (signals.isScannedImagePdf) add(Deduction("Scanned / image-only PDF", 8.0))
            if (signals.hasScrambledColumns) add(Deduction("Scrambled multi-column reading order", 5.0))
            if (signals.nonStandardSectionHeaders > 0) {
                add(Deduction("${signals.nonStandardSectionHeaders} non-standard section header(s)", 4.0))
            }
            if (signals.missingContactInfo) add(Deduction("Missing contact information", 3.0))
            if (signals.fileSizeBytes > 2L * 1024 * 1024) add(Deduction("Oversized file (> 2 MB)", 3.0))
        }
        val score = (pillar.maxScore - deductions.sumOf { it.points }).coerceIn(0.0, pillar.maxScore.toDouble())
        return PillarScore(pillar, score, deductions)
    }

    private fun languageAndClarity(signals: LanguageSignals): PillarScore {
        val pillar = AuditPillar.LANGUAGE_AND_CLARITY
        val total = max(1, signals.totalBullets)
        fun rate(count: Int) = count.coerceIn(0, total).toDouble() / total
        val deductions = buildList {
            val passive = 3.0 * min(1.0, rate(signals.passiveVoiceBullets) / 0.15)
            if (passive > 0) add(Deduction("Passive voice weakens bullet ownership", passive))
            val cliche = 3.0 * min(1.0, rate(signals.clicheBullets) / 0.10)
            if (cliche > 0) add(Deduction("Generic phrasing / AI clichés", cliche))
            val verbs = 3.0 * min(1.0, rate(signals.missingActionVerbBullets) / 0.20)
            if (verbs > 0) add(Deduction("Bullets do not open with an action verb", verbs))
            val long = 4.0 * min(1.0, rate(signals.overlongBullets) / 0.20)
            if (long > 0) add(Deduction("Bullets longer than 35 words", long))
        }
        val score = (pillar.maxScore - deductions.sumOf { it.points }).coerceIn(0.0, pillar.maxScore.toDouble())
        return PillarScore(pillar, score, deductions)
    }

    private fun hygieneAndConsistency(signals: HygieneSignals): PillarScore {
        val pillar = AuditPillar.HYGIENE_AND_CONSISTENCY
        val deductions = buildList {
            if (signals.totalDateStamps > 0) {
                val rate = signals.inconsistentDateFormats.coerceIn(0, signals.totalDateStamps).toDouble() /
                    signals.totalDateStamps
                val points = 3.0 * min(1.0, rate / 0.20)
                if (points > 0) add(Deduction("Inconsistent date formats", points))
            }
            val links = 3.0 * min(1.0, signals.brokenLinks / 3.0)
            if (links > 0) add(Deduction("${signals.brokenLinks} broken link(s)", links))
            val duplicates = 3.0 * min(1.0, signals.duplicateEntries / 1.0)
            if (duplicates > 0) add(Deduction("${signals.duplicateEntries} duplicate entr(ies)", duplicates))
            val spelling = 3.0 * min(1.0, signals.spellingErrors / 3.0)
            if (spelling > 0) add(Deduction("${signals.spellingErrors} spelling error(s)", spelling))
        }
        val score = (pillar.maxScore - deductions.sumOf { it.points }).coerceIn(0.0, pillar.maxScore.toDouble())
        return PillarScore(pillar, score, deductions)
    }

    /** Recency weight used by market-fit coverage and by the radar blend's γ term. */
    fun recencyWeight(hoursSincePost: Double, halfLifeHours: Double = 72.0): Double {
        if (hoursSincePost <= 0) return 1.0
        return exp(-ln2() / halfLifeHours * hoursSincePost)
    }

    private fun ln2(): Double = ln(2.0)
}
