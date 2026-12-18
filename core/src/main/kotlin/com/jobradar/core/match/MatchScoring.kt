package com.jobradar.core.match

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Short user-facing text for one backend eligibility reason code.
 *
 * The backend owns the decision and sends reason codes such as
 * `sponsorship_not_provided`. The client only turns a code into a label; it
 * never invents a reason. An unknown code is shown readably instead.
 */
fun eligibilityReasonText(code: String): String {
    val normalized = code.trim().lowercase()
    val known = when (normalized) {
        "existing_work_authorisation_required" -> "Existing work authorisation required"
        "sponsorship_not_provided" -> "No visa sponsorship"
        "location_not_authorised" -> "Location not authorised for you"
        "remote_scope_excludes_residence" -> "Remote scope excludes your country"
        "location_not_in_policy" -> "Location outside your filter"
        "remote_not_accepted" -> "Remote role not accepted"
        "below_seniority_band" -> "Below your seniority band"
        "above_seniority_band" -> "Above your seniority band"
        "below_salary_floor" -> "Salary below your floor"
        "language_missing" -> "Language requirement not met"
        "work_authorisation_unknown" -> "Work authorisation unknown"
        "remote_scope_unknown" -> "Remote scope unknown"
        "remote_scope_countries_missing" -> "Remote countries unknown"
        "job_country_unknown" -> "Job country unknown"
        else -> null
    }
    if (known != null) return known
    if (normalized.startsWith("excluded:")) {
        return "Excluded: " + code.substringAfter(':').trim()
    }
    return code.trim().replace('_', ' ').replaceFirstChar { it.titlecase() }
}

/** Short labels for each eligibility reason code, without duplicates. */
fun eligibilityReasonLabels(codes: List<String>): List<String> = codes
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .map(::eligibilityReasonText)
    .distinct()

/** Label for the whole eligibility decision, which can carry several codes. */
fun eligibilityBlockerLabel(codes: List<String>): String {
    val labels = eligibilityReasonLabels(codes)
    return if (labels.isEmpty()) "Eligibility rule not met" else labels.joinToString(", ")
}

data class HardGates(
    /** False only when the backend says the listing is `NOT_ELIGIBLE`. */
    val eligibilityMet: Boolean = true,
    /** Backend reason codes for a failed eligibility decision. */
    val eligibilityBlockers: List<String> = emptyList(),
    val mandatoryLicenseMet: Boolean = true,
    val languageRequirementMet: Boolean = true,
    val clearanceRequirementMet: Boolean = true,
) {
    val blockers: List<String>
        get() = buildList {
            if (!eligibilityMet) add(eligibilityBlockerLabel(eligibilityBlockers))
            if (!mandatoryLicenseMet) add("Mandatory licence not held")
            if (!languageRequirementMet) add("Language requirement not met")
            if (!clearanceRequirementMet) add("Security clearance not held")
        }

    val gElig: Int get() = if (blockers.isEmpty()) 1 else 0
}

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
    val rerankScore: Double,
    val skillScore: Double,
    val postedHoursAgo: Double,
    val preferenceScore: Double,
)

data class MatchBreakdown(
    val rerank: Double,
    val skill: Double,
    val recency: Double,
    val preference: Double,
)

data class MatchScore(
    val score: Double,
    val eligible: Boolean,
    val blockers: List<String>,
    val breakdown: MatchBreakdown,
) {
    val percent: Int get() = (score * 100).roundToInt().coerceIn(0, 100)

    val blockedBadge: String? get() = if (eligible) null else "Blocked: " + blockers.joinToString(", ")
}

data class MatchDna(val skills: Double, val experience: Double, val domain: Double) {
    val skillBar: Float get() = skills.coerceIn(0.0, 1.0).toFloat()
    val experienceBar: Float get() = experience.coerceIn(0.0, 1.0).toFloat()
    val domainBar: Float get() = domain.coerceIn(0.0, 1.0).toFloat()
}

object MatchScorer {

    /** 14-day recency half-life: recency = exp(-ln(2)/336 * delta_t_hrs). */
    const val RECENCY_HALF_LIFE_HOURS = 336.0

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
        // Hard gates are surfaced separately (eligible + blockers + blockedBadge).
        // The suitability score is never zeroed: blocked listings stay in the feed
        // with their real fit estimate so the UI can render them distinctly.
        return MatchScore(
            score = blended.coerceIn(0.0, 1.0),
            eligible = eligible,
            blockers = gates.blockers,
            breakdown = MatchBreakdown(rerank, skill, recency, preference),
        )
    }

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
