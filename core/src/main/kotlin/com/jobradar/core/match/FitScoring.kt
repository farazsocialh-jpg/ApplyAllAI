package com.jobradar.core.match

import kotlin.math.roundToInt

/** How strongly a posting asks for one skill. Unknown is not mandatory. */
enum class RequirementStrength { MANDATORY, PREFERRED, UNKNOWN }

/** One skill the posting asks for, with the reason it was classified so. */
data class SkillRequirement(
    val skill: String,
    val strength: RequirementStrength,
    val quote: String? = null,
)

/** The four fit tiers shown to the user. */
enum class FitTier { STRONG_FIT, GOOD_FIT, POSSIBLE_FIT, SKILL_GAP }

/** One requirement with the best candidate skill found for it. */
data class RequirementMatch(
    val requirement: SkillRequirement,
    val candidate: String?,
    val link: SkillLink,
) {
    val isMandatoryGap: Boolean
        get() = requirement.strength == RequirementStrength.MANDATORY && !link.satisfiesMandatory
}

/** The candidate facts the score needs. A missing fact is never assumed. */
data class CandidateFitProfile(
    val skills: List<String> = emptyList(),
    val inferredSkills: List<String> = emptyList(),
    val yearsOfExperience: Int? = null,
    val seniorityRank: Int? = null,
)

/**
 * The one fit score and its tier, plus the reasons behind it.
 *
 * [score] is the displayed value and the order key. It is deterministic: the
 * same requirements and candidate always give the same result.
 */
data class FitResult(
    val score: Double,
    val tier: FitTier,
    val matches: List<RequirementMatch> = emptyList(),
    val explanations: List<String> = emptyList(),
    val requiredYears: Int? = null,
    val experienceMet: Boolean? = null,
    val seniorityNote: String? = null,
    /** False when the posting states no requirement at all. */
    val scored: Boolean = true,
) {
    val percent: Int get() = (score * 100).roundToInt().coerceIn(0, 100)

    val label: String
        get() = when (tier) {
            FitTier.STRONG_FIT -> "Strong fit"
            FitTier.GOOD_FIT -> "Good fit"
            FitTier.POSSIBLE_FIT -> "Possible fit"
            FitTier.SKILL_GAP -> "Skill gap"
        }

    val mandatoryGaps: List<String>
        get() = matches.filter { it.isMandatoryGap }.map { it.requirement.skill }

    /** Requirements the candidate covers fully (exact name or synonym). */
    val matchedSkills: List<String>
        get() = matches.filter { it.link.satisfiesMandatory }.map { it.requirement.skill }

    /** Requirements covered only by a related or transferable skill. */
    val partialSkills: List<String>
        get() = matches
            .filter {
                it.link == SkillLink.RELATED || it.link == SkillLink.TRANSFERABLE ||
                    it.link == SkillLink.INFERRED
            }
            .map { it.requirement.skill }

    /** Requirements with no candidate skill at all. */
    val gapSkills: List<String>
        get() = matches.filter { !it.link.isMatch }.map { it.requirement.skill }
}

/** User-facing text derived from one [FitResult], so the app has one narrative. */
object FitNarrative {

    fun recommendation(fit: FitResult, hasProfile: Boolean): String {
        if (!hasProfile) return "Upload your CV in Tailor CV to unlock personalized skill gaps"
        val mandatory = fit.mandatoryGaps
        if (mandatory.isNotEmpty()) {
            return "Close the mandatory gaps: ${mandatory.take(3).joinToString(", ")}."
        }
        val gaps = fit.gapSkills
        if (gaps.isNotEmpty()) {
            return "Address ${gaps.take(3).joinToString(", ")} in your cover letter."
        }
        if (fit.matches.isEmpty()) return "No skill requirements detected for this role."
        if (fit.partialSkills.isNotEmpty()) {
            return "Strengthen ${fit.partialSkills.take(3).joinToString(", ")} to turn partial matches into full ones."
        }
        return "Every stated skill requirement is covered."
    }

    fun experienceNote(fit: FitResult): String? {
        val years = fit.requiredYears ?: return null
        return when (fit.experienceMet) {
            null -> "Requires $years+ years experience; your profile states no experience length."
            true -> "Requires $years+ years experience; your profile meets it."
            false -> "Requires $years+ years experience; your profile is shorter."
        }
    }
}

/** The only ordering the feed uses: highest displayed score first. */
object FitRanking {
    val order: Comparator<FitResult> = compareByDescending<FitResult> { it.score }

    /** Same rule for any item that carries a [FitResult]. */
    fun <T> byScore(selector: (T) -> FitResult): Comparator<T> =
        compareByDescending { selector(it).score }
}

/**
 * Reads requirement strength, experience and seniority from posting text.
 *
 * Rules are fixed:
 * - a sentence with a mandatory cue is mandatory;
 * - a sentence with a preferred cue is preferred;
 * - otherwise the current section heading decides;
 * - with no cue at all the strength stays [RequirementStrength.UNKNOWN] and
 *   the skill does not count as either a match or a gap.
 */
object RequirementExtractor {

    private val mandatoryCues = listOf(
        "must have", "must-have", "required", "requires", "requirement",
        "essential", "mandatory", "minimum of", "at least",
    )

    private val preferredCues = listOf(
        "nice to have", "nice-to-have", "preferred", "desirable", "bonus",
        "advantage", "ideally", "good to have", "plus",
        "familiarity with", "familiar with",
    )

    private val mandatoryHeading = Regex(
        "(?i)^\\s*(requirements?|must[ -]haves?|what you.?ll need|what we.?re looking for|" +
            "what we look for|who you are|skills and experience|required skills|essential skills|" +
            "qualifications|minimum qualifications)\\s*:?\\s*$",
    )

    private val preferredHeading = Regex(
        "(?i)^\\s*(nice[ -]to[ -]haves?|preferred( skills)?|bonus( points)?|desirable|good to have|what sets you apart)\\s*:?\\s*$",
    )

    private val neutralHeading = Regex(
        "(?i)^\\s*(benefits?|perks|what we offer|about (us|you)|responsibilities|the role|how to apply|equal opportunity.*)\\s*:?\\s*$",
    )

    private val sentenceSplit = Regex("""(?<=[.;!?])\s+""")

    private val yearsPattern = Regex(
        """(\d{1,2})\s*\+?\s*(?:or more\s*)?years?""",
        RegexOption.IGNORE_CASE,
    )

    private val seniorityWords: List<Pair<String, Int>> = listOf(
        "intern" to 0,
        "graduate" to 1,
        "junior" to 1,
        "mid" to 2,
        "intermediate" to 2,
        "senior" to 3,
        "staff" to 4,
        "lead" to 4,
        "principal" to 5,
        "head" to 6,
        "director" to 6,
        "chief" to 7,
        "vp" to 7,
    )

    /** Skills stated by a posting, with mandatory/preferred strength. */
    fun fromText(
        title: String,
        description: String,
        listingSkills: List<String> = emptyList(),
    ): List<SkillRequirement> {
        val found = linkedMapOf<String, SkillRequirement>()

        fun add(skill: String, strength: RequirementStrength, quote: String?) {
            val canonical = SkillTaxonomy.canonical(skill)
            if (canonical.isBlank()) return
            val existing = found[canonical]
            if (existing == null || strength.rank > existing.strength.rank) {
                found[canonical] = SkillRequirement(canonical, strength, quote)
            }
        }

        addAllText(title, RequirementStrength.UNKNOWN, ::add)
        var section = RequirementStrength.UNKNOWN
        for (line in description.split('\n')) {
            val trimmed = cleanRequirementLine(line)
            if (trimmed.isEmpty()) continue
            section = when {
                mandatoryHeading.matches(trimmed) -> RequirementStrength.MANDATORY
                preferredHeading.matches(trimmed) -> RequirementStrength.PREFERRED
                neutralHeading.matches(trimmed) -> RequirementStrength.UNKNOWN
                else -> section
            }
            addAllText(trimmed, section, ::add)
        }

        for (skill in listingSkills) {
            val canonical = SkillTaxonomy.canonical(skill)
            if (found[canonical] == null) {
                found[canonical] = SkillRequirement(canonical, RequirementStrength.UNKNOWN, null)
            }
        }
        return found.values.toList()
    }

    private fun cleanRequirementLine(line: String): String =
        line.trim()
            .replace(Regex("""^(?:[•·\-–—]+\s*|\*{1,3}\s*|__\s*)+"""), "")
            .replace(Regex("""(?:\s*\*{1,3}|\s*__)+$"""), "")
            .trim()

    private fun addAllText(
        text: String,
        section: RequirementStrength,
        add: (String, RequirementStrength, String?) -> Unit,
    ) {
        for (sentence in text.split(sentenceSplit)) {
            val skills = SkillTaxonomy.recognised(sentence)
            if (skills.isEmpty()) continue
            val strength = strengthOf(sentence, section)
            val quote = sentence.trim().take(160).ifBlank { null }
            for (skill in skills) add(skill, strength, quote)
        }
    }

    private fun strengthOf(sentence: String, section: RequirementStrength): RequirementStrength {
        val lower = sentence.lowercase()
        if (preferredCues.any { containsCue(lower, it) }) return RequirementStrength.PREFERRED
        if (mandatoryCues.any { containsCue(lower, it) }) return RequirementStrength.MANDATORY
        return section
    }

    private fun containsCue(text: String, cue: String): Boolean =
        Regex("""\b${Regex.escape(cue)}\b""").containsMatchIn(text)

    /** Smallest stated experience requirement, or null when none is stated. */
    fun requiredYears(text: String): Int? = yearsPattern.findAll(text)
        .mapNotNull { it.groupValues[1].toIntOrNull() }
        .filter { it in 1..40 }
        .minOrNull()

    /** Seniority rank of a title, or null when the title states none. */
    fun seniorityRank(title: String): Int? {
        val lower = title.lowercase()
        return seniorityWords
            .filter { (word, _) ->
                Regex("""\b${Regex.escape(word)}\b""").containsMatchIn(lower)
            }
            .maxOfOrNull { (_, rank) -> rank }
    }
}

/**
 * Turns requirements plus candidate facts into one score, one tier and the
 * reasons for both.
 *
 * Weights are fixed and re-normalised over the parts that are known, so a
 * missing fact lowers confidence instead of adding free credit.
 */
object FitScorer {

    private const val MANDATORY_WEIGHT = 0.60
    private const val PREFERRED_WEIGHT = 0.20
    private const val EXPERIENCE_WEIGHT = 0.15
    private const val SENIORITY_WEIGHT = 0.05

    fun score(
        requirements: List<SkillRequirement>,
        candidate: CandidateFitProfile,
        requiredYears: Int? = null,
        jobSeniorityRank: Int? = null,
    ): FitResult {
        val candidateSkills = candidate.skills.filter { it.isNotBlank() }
        val inferredSet = candidate.inferredSkills.map { it.trim().lowercase() }.toSet()
        val matches = requirements.map { requirement ->
            val best = bestMatch(requirement.skill, candidateSkills, inferredSet)
            RequirementMatch(requirement, best?.candidate, best?.link ?: SkillLink.NONE)
        }

        val mandatory = matches.filter { it.requirement.strength == RequirementStrength.MANDATORY }
        val preferred = matches.filter { it.requirement.strength == RequirementStrength.PREFERRED }
        val unknownSkills = matches.filter { it.requirement.strength == RequirementStrength.UNKNOWN }
        val mandatoryGaps = mandatory.filter { !it.link.satisfiesMandatory }

        val parts = mutableListOf<Pair<Double, Double>>() // weight to value
        if (mandatory.isNotEmpty()) {
            parts += MANDATORY_WEIGHT to mandatory.sumOf { it.link.weight } / mandatory.size
        }
        if (preferred.isNotEmpty()) {
            parts += PREFERRED_WEIGHT to preferred.sumOf { it.link.weight } / preferred.size
        } else if (mandatory.isEmpty() && unknownSkills.isNotEmpty()) {
            // Score unlabelled skills when the posting did not split
            // Must-Have from Nice-to-Have; otherwise the fit reads as 0%.
            parts += (PREFERRED_WEIGHT * 0.75) to unknownSkills.sumOf { it.link.weight } / unknownSkills.size
        }

        val experienceMet: Boolean?
        if (requiredYears != null && candidate.yearsOfExperience != null) {
            experienceMet = candidate.yearsOfExperience >= requiredYears
            parts += EXPERIENCE_WEIGHT to
                (candidate.yearsOfExperience.toDouble() / requiredYears).coerceIn(0.0, 1.0)
        } else {
            experienceMet = null
        }

        val seniorityNote: String?
        if (jobSeniorityRank != null && candidate.seniorityRank != null) {
            val distance = kotlin.math.abs(jobSeniorityRank - candidate.seniorityRank)
            val value = when {
                distance <= 1 -> 1.0
                distance == 2 -> 0.5
                else -> 0.0
            }
            parts += SENIORITY_WEIGHT to value
            seniorityNote = if (distance == 0) {
                "Seniority matches the posting."
            } else {
                "Posting looks ${describeRank(jobSeniorityRank)}; your profile is ${describeRank(candidate.seniorityRank)}."
            }
        } else {
            seniorityNote = null
        }

        // Skill evidence is required before any fit is claimed: seniority or
        // experience alone is context, not a match.
        val hasSkillEvidence = matches.any { it.link != SkillLink.NONE }
        val scored = parts.isNotEmpty() && hasSkillEvidence
        val score = if (!scored) 0.0 else {
            val totalWeight = parts.sumOf { it.first }
            parts.sumOf { (weight, value) -> weight * value } / totalWeight
        }

        // A stated experience requirement the candidate misses also lowers the
        // tier: a stated fact outranks a high skill score.
        val tier = when {
            mandatoryGaps.isNotEmpty() -> FitTier.SKILL_GAP
            // Never "Strong fit" on seniority alone.
            !hasSkillEvidence -> FitTier.POSSIBLE_FIT
            experienceMet == false -> FitTier.POSSIBLE_FIT
            score >= 0.85 -> FitTier.STRONG_FIT
            score >= 0.60 -> FitTier.GOOD_FIT
            else -> FitTier.POSSIBLE_FIT
        }

        return FitResult(
            score = score.coerceIn(0.0, 1.0),
            tier = tier,
            matches = matches,
            explanations = explain(matches, requiredYears, candidate, experienceMet, scored),
            requiredYears = requiredYears,
            experienceMet = experienceMet,
            seniorityNote = seniorityNote,
            scored = scored,
        )
    }

    private fun bestMatch(requirement: String, candidates: List<String>, inferred: Set<String>): SkillMatch? {
        var best: SkillMatch? = null
        for (candidate in candidates) {
            val link = SkillTaxonomy.link(requirement, candidate)
            if (link == SkillLink.NONE) continue
            val effective = if (candidate.trim().lowercase() in inferred) SkillLink.INFERRED else link
            if (best == null || effective.weight > best.link.weight) {
                best = SkillMatch(requirement, candidate, effective)
                if (effective == SkillLink.EXACT) break
            }
        }
        return best
    }

    private fun explain(
        matches: List<RequirementMatch>,
        requiredYears: Int?,
        candidate: CandidateFitProfile,
        experienceMet: Boolean?,
        scored: Boolean,
    ): List<String> {
        val lines = mutableListOf<String>()
        for (match in matches) {
            val skill = match.requirement.skill
            when (match.requirement.strength) {
                RequirementStrength.MANDATORY -> when {
                    match.link == SkillLink.EXACT ->
                        lines += "$skill: mandatory, matched by exact name"
                    match.link == SkillLink.SYNONYM ->
                        lines += "$skill: mandatory, matched as a synonym of ${match.candidate}"
                    match.link == SkillLink.RELATED ->
                        lines += "$skill: mandatory, only a related skill (${match.candidate})"
                    match.link == SkillLink.TRANSFERABLE ->
                        lines += "$skill: mandatory, only transferable from ${match.candidate}"
                    else -> lines += "Missing mandatory skill: $skill"
                }
                RequirementStrength.PREFERRED -> when {
                    match.link.satisfiesMandatory ->
                        lines += "$skill: preferred, matched"
                    match.link.isMatch ->
                        lines += "$skill: preferred, partial match through ${match.candidate}"
                    else -> lines += "$skill: preferred, not found"
                }
                RequirementStrength.UNKNOWN -> Unit
            }
        }
        if (requiredYears != null) {
            lines += when {
                candidate.yearsOfExperience == null ->
                    "$requiredYears years asked; your profile states no experience length"
                experienceMet == true -> "$requiredYears years asked; your profile meets it"
                else -> "$requiredYears years asked; your profile is shorter"
            }
        }
        if (!scored) {
            lines += "The posting states no requirement; fit is not scored"
        }
        return lines
    }

    private fun describeRank(rank: Int): String = when (rank) {
        0, 1 -> "junior"
        2 -> "mid-level"
        3 -> "senior"
        4 -> "lead or staff"
        5 -> "principal"
        else -> "director or above"
    }
}

private val RequirementStrength.rank: Int
    get() = when (this) {
        RequirementStrength.UNKNOWN -> 0
        RequirementStrength.PREFERRED -> 1
        RequirementStrength.MANDATORY -> 2
    }
