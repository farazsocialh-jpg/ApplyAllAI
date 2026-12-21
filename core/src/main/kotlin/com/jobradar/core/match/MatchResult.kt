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

/** Short user-facing tier label. */
val MatchTier.label: String
    get() = when (this) {
        MatchTier.STRONG_FIT -> "Strong fit"
        MatchTier.GOOD_FIT -> "Good fit"
        MatchTier.POSSIBLE_FIT -> "Possible fit"
        MatchTier.LOW_FIT -> "Low fit"
        MatchTier.SCORE_UNAVAILABLE -> "Score unavailable"
    }

/** Short user-facing status label. */
val MatchStatus.label: String
    get() = when (this) {
        MatchStatus.SCORED -> "Scored"
        MatchStatus.PARTIAL -> "Partial"
        MatchStatus.UNPARSED -> "Parsing pending"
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

    /** Missing skills with required gaps before preferred gaps. */
    val missingSkills: List<SkillRef> get() = missingRequired + missingPreferred
}

/** One narrative for [MatchResult] so cards and deep dive never contradict. */
object MatchNarrative {
    fun scoreText(result: MatchResult): String =
        result.overallScore?.let { "$it% · ${result.tier.label}" } ?: result.tier.label

    fun recommendation(result: MatchResult, hasProfile: Boolean): String {
        if (result.isUnparsed) return "Review the posting first. The score is unavailable until it is parsed."
        if (!hasProfile) return "Upload your CV in Tailor CV to unlock personalized skill gaps."
        if (result.missingRequired.isNotEmpty()) {
            return "Close the mandatory gaps: ${result.missingRequired.take(3).joinToString(", ") { it.canonical }}."
        }
        if (result.missingPreferred.isNotEmpty()) {
            return "Add preferred skills when you can: ${result.missingPreferred.take(3).joinToString(", ") { it.canonical }}."
        }
        if (result.matchedSkills.isNotEmpty()) return "Every stated skill requirement is covered."
        return "No skill requirements are stated for this role."
    }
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
        fun skillKey(value: String): String {
            val cleaned = value.trim().replace('_', ' ').replace(Regex("""\s+"""), " ")
            if (cleaned.isEmpty()) return ""
            return SkillTaxonomy.canonical(cleaned).lowercase()
        }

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
        val cvSet = cvSkills.map(::skillKey).filter { it.isNotBlank() }.toSet()
        val domainSet = cvDomains.map(::skillKey).filter { it.isNotBlank() }.toSet()

        val matchedRequired = required.filter { skillKey(it) in cvSet }
        val missingReq = required.filter { skillKey(it) !in cvSet }
        val matchedPreferred = preferred.filter { skillKey(it) in cvSet }
        val missingPref = preferred.filter { skillKey(it) !in cvSet }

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
            val overlap = domainTags.count { skillKey(it) in domainSet }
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
