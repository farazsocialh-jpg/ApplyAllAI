package com.jobradar.core.match

import com.jobradar.core.contracts.EligibilityState

/** Status of a computed match. UNPARSED means the job could not be parsed. */
enum class MatchStatus { SCORED, PARTIAL, UNPARSED }

/** Tier labels for a computed match. */
enum class MatchTier {
    STRONG_FIT,
    GOOD_FIT,
    POSSIBLE_FIT,
    LOW_FIT,
    SCORE_UNAVAILABLE,
}

/** One skill that the CV covers on a job. */
data class MatchedSkill(
    val canonical: String,
    val raw: String? = null,
    val confidence: Double? = null,
)

/** Reference to a job skill that the CV does not cover. */
data class SkillRef(
    val canonical: String,
    val raw: String? = null,
    val confidence: Double? = null,
    val votes: Int? = null,
    val type: String? = null,
)

/**
 * Single source of truth for one (CV profile, job) match.
 *
 * When the job is unparsed or has no required skills, [status] is UNPARSED,
 * [overallScore] is null, the sub-scores are null, and [tier] is
 * [MatchTier.SCORE_UNAVAILABLE]. No fake percentages are produced.
 */
data class MatchResult(
    val status: MatchStatus,
    val overallScore: Int?,
    val tier: MatchTier,
    val skillsScore: Int?,
    val experienceScore: Int?,
    val domainScore: Int?,
    val matchedSkills: List<MatchedSkill> = emptyList(),
    val missingRequired: List<SkillRef> = emptyList(),
    val missingPreferred: List<SkillRef> = emptyList(),
    val eligibility: EligibilityState = EligibilityState.UNCLEAR,
) {
    val isUnparsed: Boolean get() = status == MatchStatus.UNPARSED
}

/** Computes a [MatchResult] from a CV profile and a parsed job. */
object MatchEngine {
    fun match(
        parseStatus: String?,
        requiredSkills: List<String> = emptyList(),
        preferredSkills: List<String> = emptyList(),
        domainTags: List<String> = emptyList(),
        minYearsExp: Int? = null,
        cvSkills: List<String> = emptyList(),
        cvYearsExp: Int? = null,
        cvDomains: List<String> = emptyList(),
        eligibility: EligibilityState = EligibilityState.UNCLEAR,
    ): MatchResult {
        val statusText = (parseStatus ?: "").trim().lowercase()
        val hardGate = statusText == "unparsed" || requiredSkills.isEmpty()
        if (hardGate) {
            return MatchResult(
                status = MatchStatus.UNPARSED,
                overallScore = null,
                tier = MatchTier.SCORE_UNAVAILABLE,
                skillsScore = null,
                experienceScore = null,
                domainScore = null,
                matchedSkills = emptyList(),
                missingRequired = emptyList(),
                missingPreferred = emptyList(),
                eligibility = eligibility,
            )
        }

        val required = requiredSkills.map { it.trim() }.filter { it.isNotBlank() }
        val preferred = preferredSkills.map { it.trim() }.filter { it.isNotBlank() }
        val cvSet = cvSkills.map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet()
        val domainSet = cvDomains.map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet()

        val matchedRequired = required.filter { it.lowercase() in cvSet }
        val missingReq = required.filter { it.lowercase() !in cvSet }
        val matchedPreferred = preferred.filter { it.lowercase() in cvSet }
        val missingPref = preferred.filter { it.lowercase() !in cvSet }

        // Skills score (50%): required=1.0, preferred=0.35.
        val totalWeight = required.size * 1.0 + preferred.size * 0.35
        val matchedWeight = matchedRequired.size * 1.0 + matchedPreferred.size * 0.35
        val skillsScore = if (totalWeight <= 0.0) 0 else ((matchedWeight / totalWeight) * 100).toInt().coerceIn(0, 100)

        // Experience score (30%).
        val experienceScore = if (minYearsExp != null && cvYearsExp != null) {
            when {
                cvYearsExp >= minYearsExp -> 100
                cvYearsExp >= minYearsExp - 1 -> 75
                else -> 40
            }
        } else {
            50
        }

        // Domain score (20%).
        val domainScore = if (domainTags.isEmpty()) 50 else {
            val overlap = domainTags.count { it.trim().lowercase() in domainSet }
            ((overlap.toDouble() / domainTags.size) * 100).toInt().coerceIn(0, 100)
        }

        val overall = (skillsScore * 0.5 + experienceScore * 0.3 + domainScore * 0.2).toInt().coerceIn(0, 100)
        val tier = when {
            overall >= 85 -> MatchTier.STRONG_FIT
            overall >= 60 -> MatchTier.GOOD_FIT
            overall >= 40 -> MatchTier.POSSIBLE_FIT
            else -> MatchTier.LOW_FIT
        }

        return MatchResult(
            status = MatchStatus.SCORED,
            overallScore = overall,
            tier = tier,
            skillsScore = skillsScore,
            experienceScore = experienceScore,
            domainScore = domainScore,
            matchedSkills = matchedRequired.map { MatchedSkill(it) },
            missingRequired = missingReq.map { SkillRef(it) },
            missingPreferred = missingPref.map { SkillRef(it) },
            eligibility = eligibility,
        )
    }

    /** Alias used by some callers/tests. */
    fun score(
        parseStatus: String?,
        requiredSkills: List<String> = emptyList(),
        preferredSkills: List<String> = emptyList(),
        domainTags: List<String> = emptyList(),
        minYearsExp: Int? = null,
        cvSkills: List<String> = emptyList(),
        cvYearsExp: Int? = null,
        cvDomains: List<String> = emptyList(),
        eligibility: EligibilityState = EligibilityState.UNCLEAR,
    ): MatchResult = match(
        parseStatus, requiredSkills, preferredSkills, domainTags, minYearsExp,
        cvSkills, cvYearsExp, cvDomains, eligibility,
    )

    fun compute(
        parseStatus: String?,
        requiredSkills: List<String> = emptyList(),
        preferredSkills: List<String> = emptyList(),
        domainTags: List<String> = emptyList(),
        minYearsExp: Int? = null,
        cvSkills: List<String> = emptyList(),
        cvYearsExp: Int? = null,
        cvDomains: List<String> = emptyList(),
        eligibility: EligibilityState = EligibilityState.UNCLEAR,
    ): MatchResult = match(
        parseStatus, requiredSkills, preferredSkills, domainTags, minYearsExp,
        cvSkills, cvYearsExp, cvDomains, eligibility,
    )
}

// Aliases for callers/tests using different names.
object JobMatcher {
    fun match(
        parseStatus: String?,
        requiredSkills: List<String> = emptyList(),
        preferredSkills: List<String> = emptyList(),
        domainTags: List<String> = emptyList(),
        minYearsExp: Int? = null,
        cvSkills: List<String> = emptyList(),
        cvYearsExp: Int? = null,
        cvDomains: List<String> = emptyList(),
        eligibility: EligibilityState = EligibilityState.UNCLEAR,
    ): MatchResult = MatchEngine.match(
        parseStatus, requiredSkills, preferredSkills, domainTags, minYearsExp,
        cvSkills, cvYearsExp, cvDomains, eligibility,
    )
}

object MatchScorerV2 {
    fun score(
        parseStatus: String?,
        requiredSkills: List<String> = emptyList(),
        preferredSkills: List<String> = emptyList(),
        domainTags: List<String> = emptyList(),
        minYearsExp: Int? = null,
        cvSkills: List<String> = emptyList(),
        cvYearsExp: Int? = null,
        cvDomains: List<String> = emptyList(),
        eligibility: EligibilityState = EligibilityState.UNCLEAR,
    ): MatchResult = MatchEngine.match(
        parseStatus, requiredSkills, preferredSkills, domainTags, minYearsExp,
        cvSkills, cvYearsExp, cvDomains, eligibility,
    )
}

// Convenience extension on String for parse status checks.
val String.isUnparsedStatus: Boolean get() = trim().lowercase() == "unparsed"
