package com.jobradar.core.jobs

/**
 * Skill/gap analysis for a single job against the user's Master Profile / CV.
 */
data class JobGapAnalysis(
    val matchedSkills: List<String> = emptyList(),
    val gapSkills: List<String> = emptyList(),
    val experienceNote: String? = null,
    val recommendation: String = "",
    val hasUserProfile: Boolean = false,
)

object JobSkillExtractor {
    /** Extract concrete skills/tools from free text using the shared lexicon. */
    fun extract(text: String): List<String> {
        val lower = text.lowercase()
        val found = mutableListOf<String>()
        for ((key, canonical) in SkillLexicon.canonicalMap) {
            if (containsWhole(lower, key)) found += canonical
        }
        // Capitalised acronyms / tech tokens as a fallback.
        Regex("\\b[A-Z][A-Za-z0-9+#./-]{1,}(?:\\s+[A-Z][A-Za-z0-9+#./-]{1,}){0,2}\\b")
            .findAll(text)
            .map { it.value.trim(' ', '.', ',', ';') }
            .filter { it.length in 2..28 && it.any { c -> c.isLetter() } }
            .filterNot { it.lowercase() in STOPWORDS }
            .forEach { token -> if (token !in found) found += SkillLexicon.canonical(token) }
        return found.distinctBy { it.lowercase() }
    }

    /** Job skills from title + description + any already-parsed listing skills. */
    fun extractJobSkills(title: String, description: String, listingSkills: List<String> = emptyList()): List<String> {
        val text = buildString {
            append(title).append(' ')
            append(description).append(' ')
            append(listingSkills.joinToString(" "))
        }
        val fromText = extract(text)
        val merged = (listingSkills.map { SkillLexicon.canonical(it) } + fromText)
        return merged.distinctBy { it.lowercase() }
    }

    private fun containsWhole(text: String, key: String): Boolean {
        if (key.isBlank()) return false
        val idx = text.indexOf(key)
        if (idx < 0) return false
        // Simple boundary check.
        val before = if (idx == 0) ' ' else text[idx - 1]
        val afterIdx = idx + key.length
        val after = if (afterIdx >= text.length) ' ' else text[afterIdx]
        return !before.isLetterOrDigit() && !after.isLetterOrDigit()
    }

    private val STOPWORDS = setOf(
        "the", "and", "for", "with", "you", "our", "are", "will", "this", "that",
        "job", "role", "team", "work", "data", "years", "experience", "plus",
    )
}

object SkillGapAnalyzer {
    fun analyze(jobSkills: List<String>, profileSkills: List<String>, hasUserProfile: Boolean): JobGapAnalysis {
        val normJob = SkillLexicon.normalize(jobSkills)
        val profileSet = SkillLexicon.normalize(profileSkills).map { it.lowercase() }.toSet()
        val matched = normJob.filter { it.lowercase() in profileSet }
        val gap = normJob.filter { it.lowercase() !in profileSet }

        val experienceNote = findExperienceNote(jobSkills.joinToString(" ") + " " + (jobSkills.joinToString(" ")))
        // experienceNote should be derived from the description; caller can pass via analyze(text,...) overload.
        val recommendation = if (!hasUserProfile) {
            "Upload your CV in Tailor CV to unlock personalized skill gaps"
        } else {
            buildRecommendation(matched, gap)
        }
        return JobGapAnalysis(
            matchedSkills = matched,
            gapSkills = gap,
            experienceNote = experienceNote,
            recommendation = recommendation,
            hasUserProfile = hasUserProfile,
        )
    }

    /** Convenience overload that also extracts an experience note from the description. */
    fun analyze(jobText: String, jobSkills: List<String>, profileSkills: List<String>, hasUserProfile: Boolean): JobGapAnalysis {
        val base = analyze(jobSkills, profileSkills, hasUserProfile)
        return base.copy(experienceNote = findExperienceNote(jobText) ?: base.experienceNote)
    }

    private fun buildRecommendation(matched: List<String>, gap: List<String>): String {
        if (matched.isEmpty() && gap.isEmpty()) return "No skill requirements detected for this role."
        val parts = mutableListOf<String>()
        if (matched.isNotEmpty()) parts += "Highlight ${matched.take(3).joinToString(", ")}"
        if (gap.isNotEmpty()) parts += "address ${gap.take(3).joinToString(", ")} gaps in your cover letter"
        return parts.joinToString("; ") + "."
    }

    private fun findExperienceNote(text: String): String? {
        val m = Regex("(\\d+)\\+?\\s*(?:or more\\s*)?years?(?:\\s+of\\s+(?:experience|relevant experience))?", RegexOption.IGNORE_CASE).find(text)
        return m?.let { "Requires ${it.groupValues[1]}+ years experience" }
    }
}
