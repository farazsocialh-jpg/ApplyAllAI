package com.jobradar.core.match

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/** Hard eligibility gates (spec 1.5 step 1). Displayed separately from the score. */
data class HardGates(
    val visaRequirementMet: Boolean = true,
    val mandatoryLicenseMet: Boolean = true,
    val languageRequirementMet: Boolean = true,
    val clearanceRequirementMet: Boolean = true,
) {
    val blockers: List<String>
        get() = buildList {
            if (!visaRequirementMet) add("Work authorisation / visa requirement not met")
            if (!mandatoryLicenseMet) add("Mandatory licence not held")
            if (!languageRequirementMet) add("Language requirement not met")
            if (!clearanceRequirementMet) add("Security clearance not held")
        }

    /** G_elig in {0, 1}. */
    val gElig: Int get() = if (blockers.isEmpty()) 1 else 0
}

/**
 * Phase 1 calibrated blend weights:
 * Score = G_elig * [alpha*S_rerank + beta*S_skill + gamma*recency + delta*S_pref].
 *
 * The spec names the terms but not their values; these are Phase 1 defaults and
 * are required to sum to 1.0 so the blended score stays in 0..1.
 */
data class BlendWeights(
    val alpha: Double = 0.45,
    val beta: Double = 0.25,
    val gamma: Double = 0.20,
    val delta: Double = 0.10,
) {
    val sum: Double get() = alpha + beta + gamma + delta

    init {
        require(abs(sum - 1.0) < 1e-6) { "Blend weights must sum to 1.0, got $sum" }
        require(listOf(alpha, beta, gamma, delta).all { it in 0.0..1.0 }) {
            "Blend weights must each be within 0..1"
        }
    }
}

data class MatchSignals(
    /** Cross-encoder rerank score, 0..1. */
    val rerankScore: Double,
    /** ESCO/O*NET canonical skill overlap against the persona, 0..1. */
    val skillScore: Double,
    /** Hours since the listing was published / last verified open. */
    val postedHoursAgo: Double,
    /** Persona preference fit (employment type, salary floor, location), 0..1. */
    val preferenceScore: Double,
)

data class MatchBreakdown(
    val rerank: Double,
    val skill: Double,
    val recency: Double,
    val preference: Double,
)

/**
 * The blended suitability score is kept even when a hard gate fails: an
 * ineligible listing still has a fit estimate, and the caller renders a
 * separate "Blocked: <reason>" badge instead of dropping the score to zero.
 */
data class MatchScore(
    val score: Double,
    val eligible: Boolean,
    val blockers: List<String>,
    val breakdown: MatchBreakdown,
) {
    val percent: Int get() = (score * 100).roundToInt().coerceIn(0, 100)

    /** Separate badge copy for blocked listings; null when the gates pass. */
    val blockedBadge: String? get() = if (eligible) null else "Blocked: " + blockers.joinToString(", ")
}

/** 3-bar Match DNA strip (Skills / Experience / Domain), each 0..1. */
data class MatchDna(val skills: Double, val experience: Double, val domain: Double) {
    val skillBar: Float get() = skills.coerceIn(0.0, 1.0).toFloat()
    val experienceBar: Float get() = experience.coerceIn(0.0, 1.0).toFloat()
    val domainBar: Float get() = domain.coerceIn(0.0, 1.0).toFloat()
}

object MatchScorer {

    const val RECENCY_HALF_LIFE_HOURS = 72.0

    fun recency(postsAgoHours: Double, halfLifeHours: Double = RECENCY_HALF_LIFE_HOURS): Double {
        if (postsAgoHours <= 0.0) return 1.0
        return exp(-ln(2.0) / halfLifeHours * postsAgoHours)
    }

    fun score(
        gates: HardGates,
        signals: MatchSignals,
        weights: BlendWeights = BlendWeights(),
    ): MatchScore {
        val rerank = signals.rerankScore.coerceIn(0.0, 1.0)
        val skill = signals.skillScore.coerceIn(0.0, 1.0)
        val recency = recency(signals.postedHoursAgo)
        val preference = signals.preferenceScore.coerceIn(0.0, 1.0)

        val blended = weights.alpha * rerank +
            weights.beta * skill +
            weights.gamma * recency +
            weights.delta * preference

        val eligible = gates.gElig == 1
        return MatchScore(
            score = (gates.gElig * blended).coerceIn(0.0, 1.0),
            eligible = eligible,
            blockers = gates.blockers,
            breakdown = MatchBreakdown(rerank, skill, recency, preference),
        )
    }

    /** Local, offline proxy for the Qwen3 reranker until the inference service exists. */
    fun localRerankProxy(targetTitles: List<String>, jobTitle: String, descriptionTokens: Set<String>, profileTokens: Set<String>): Double {
        val title = jobTitle.lowercase()
        val titleHit = targetTitles.any { target ->
            val t = target.trim().lowercase()
            t.isNotEmpty() && (title.contains(t) || t.contains(title))
        }
        val overlap = if (profileTokens.isEmpty()) 0.0 else
            descriptionTokens.count { it in profileTokens }.toDouble() / max(1, profileTokens.size)
        return (if (titleHit) 0.6 else 0.2) + 0.4 * overlap.coerceIn(0.0, 1.0)
    }
}
