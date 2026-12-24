package com.jobradar.core.action

import com.jobradar.core.match.MatchResult
import com.jobradar.core.match.SkillRef
import com.jobradar.core.match.SkillTaxonomy

enum class FixCategory { MISSING_SKILL, SECTION_GAP, KEYWORD_PHRASING, FORMATTING }

data class AtsFixItem(
    val id: String,
    val category: FixCategory,
    val title: String,
    val rationale: String,
    val suggestedSnippet: String?,
    val impactPoints: Int,
    val applied: Boolean = false
)

data class AtsRecheckState(
    val baseline: MatchResult,
    val current: MatchResult,
    val fixes: List<AtsFixItem>,
    /** Four-factor on-device audit scores shown by the ATS Check screen. */
    val baselineAudit: AtsAuditResult? = null,
    val currentAudit: AtsAuditResult? = null,
) {
    val delta: Int? get() =
        if (baseline.overallScore != null && current.overallScore != null)
            current.overallScore!! - baseline.overallScore!!
        else null

    /** Honest audit delta: current minus baseline. */
    val auditDelta: Int? get() = baselineAudit?.let { base ->
        currentAudit?.let { current -> current.overallScore - base.overallScore }
    }

    /** Auto-fixes are off until the posting parses and has a baseline score. */
    val autoFixesEnabled: Boolean get() = !baseline.isUnparsed && baseline.overallScore != null

    /** Shown instead of the fix list when the posting is not parsed. */
    val notice: String? get() = if (autoFixesEnabled) null else AtsFixGenerator.UNPARSED_MESSAGE
}

/**
 * Builds the ATS Fix-and-Recheck list from one [MatchResult] plus the current
 * resume text. Pure Kotlin: no network, no Android, same input gives the same list.
 */
object AtsFixGenerator {

    const val UNPARSED_MESSAGE = "Review posting first"

    private const val IMPACT_REQUIRED_SKILL = 10
    private const val IMPACT_PREFERRED_SKILL = 4
    private const val IMPACT_METRIC = 6
    private const val IMPACT_SECTION = 5
    private const val IMPACT_FORMATTING = 3
    private const val IMPACT_PHRASING = 2

    private data class SectionSpec(val name: String, val heading: String, val pattern: Regex)

    private val SECTIONS = listOf(
        SectionSpec(
            name = "Summary",
            heading = "Summary",
            pattern = Regex(
                """^\s*(#{1,3}\s*)?(summary|professional\s+summary|profile|about\s+me|objective)\s*:?\s*$""",
                RegexOption.IGNORE_CASE,
            ),
        ),
        SectionSpec(
            name = "Experience",
            heading = "Experience",
            pattern = Regex(
                """^\s*(#{1,3}\s*)?(experience|work\s+experience|professional\s+experience|employment(\s+history)?|work\s+history|projects?)\s*:?\s*$""",
                RegexOption.IGNORE_CASE,
            ),
        ),
        SectionSpec(
            name = "Skills",
            heading = "Skills",
            pattern = Regex(
                """^\s*(#{1,3}\s*)?(skills|technical\s+skills|core\s+skills|key\s+skills|competencies|tech\s+stack)\s*:?\s*$""",
                RegexOption.IGNORE_CASE,
            ),
        ),
    )

    private val METRIC = Regex("""\d|%|\$|€|£""")
    private val TABLE_MARKER = Regex("""\||\t""")
    private val WORD = Regex("""[A-Za-z0-9]+""")

    /**
     * Generate fix rows. Returns an empty list when [result] is UNPARSED so the
     * UI can show [UNPARSED_MESSAGE] instead of fake fixes.
     *
     * @param appliedIds ids the user already toggled on; they keep their row
     *   position and come back with [AtsFixItem.applied] set.
     */
    fun generate(
        result: MatchResult,
        resumeText: String,
        jobDescription: String = "",
        appliedIds: Set<String> = emptySet(),
    ): List<AtsFixItem> {
        if (result.isUnparsed) return emptyList()

        val items = mutableListOf<AtsFixItem>()
        val resume = resumeText.trim()

        // 1. Missing skills, required before preferred.
        result.missingRequired.forEach { skill ->
            items += missingSkillItem(skill, required = true, jobDescription, appliedIds)
        }
        result.missingPreferred.forEach { skill ->
            items += missingSkillItem(skill, required = false, jobDescription, appliedIds)
        }

        // 2. Exact JD phrasing for skills the CV already covers under another spelling.
        items += phrasingItems(result, resume, jobDescription, appliedIds)

        // 3. Section completeness.
        val lines = resume.lines()
        SECTIONS.forEach { section ->
            val present = lines.any { section.pattern.matches(it.trim()) }
            if (!present) {
                val id = "section-${slug(section.name)}"
                items += AtsFixItem(
                    id = id,
                    category = FixCategory.SECTION_GAP,
                    title = "Add a ${section.name} section",
                    rationale = "ATS parsers look for a clear ${section.name} heading in your CV.",
                    suggestedSnippet = section.heading,
                    impactPoints = IMPACT_SECTION,
                    applied = id in appliedIds,
                )
            }
        }

        // 4. Measurable metrics and table characters.
        if (resume.isNotEmpty() && !METRIC.containsMatchIn(resume)) {
            val id = "metric-missing"
            items += AtsFixItem(
                id = id,
                category = FixCategory.FORMATTING,
                title = "Include a measurable metric",
                rationale = "No number, %, or currency was found. Add one real result per role.",
                suggestedSnippet = "Delivered [outcome] with [team/tool], cutting [metric] by [X]% " +
                    "and saving \u0024[amount].",
                impactPoints = IMPACT_METRIC,
                applied = id in appliedIds,
            )
        }
        val tableLines = lines.count { TABLE_MARKER.containsMatchIn(it) }
        if (tableLines > 0) {
            val id = "format-table"
            items += AtsFixItem(
                id = id,
                category = FixCategory.FORMATTING,
                title = "Remove tables or column characters",
                rationale = "$tableLines line(s) use | or tab characters. Simple single-column text parses best.",
                suggestedSnippet = null,
                impactPoints = IMPACT_FORMATTING,
                applied = id in appliedIds,
            )
        }

        return items
            .distinctBy { it.id }
            .sortedWith(
                compareByDescending<AtsFixItem> { it.impactPoints }
                    .thenBy { it.category.ordinal }
                    .thenBy { it.id },
            )
    }

    /**
     * Toggle the applied flag for one fix id and return the new list.
     */
    fun toggleApplied(fixes: List<AtsFixItem>, id: String): List<AtsFixItem> =
        fixes.map { if (it.id == id) it.copy(applied = !it.applied) else it }

    /**
     * Insert a suggestion into the resume text for the inline Quick Edit box.
     * The resume text is edited locally; nothing is sent anywhere.
     */
    fun applySuggestion(resumeText: String, fix: AtsFixItem): String {
        val snippet = fix.suggestedSnippet?.trim().orEmpty()
        if (snippet.isEmpty()) return resumeText
        return when (fix.category) {
            FixCategory.MISSING_SKILL -> insertLineUnderSection(resumeText, SECTIONS[2], "- $snippet")
            FixCategory.KEYWORD_PHRASING -> insertLineUnderSection(resumeText, SECTIONS[0], "- $snippet")
            FixCategory.SECTION_GAP -> appendSection(resumeText, snippet)
            FixCategory.FORMATTING -> insertLineUnderSection(resumeText, SECTIONS[1], "- $snippet")
        }
    }

    private fun missingSkillItem(
        skill: SkillRef,
        required: Boolean,
        jobDescription: String,
        appliedIds: Set<String>,
    ): AtsFixItem {
        val name = skill.canonical.trim()
        val kind = if (required) "required" else "preferred"
        val id = "missing-$kind-${slug(name)}"
        val jdHasIt = jobDescription.contains(name, ignoreCase = true)
        return AtsFixItem(
            id = id,
            category = FixCategory.MISSING_SKILL,
            title = "Add ${if (required) "required" else "preferred"} skill: $name",
            rationale = buildString {
                append(name)
                append(if (required) " is a required skill in this posting." else " is a preferred skill in this posting.")
                if (jdHasIt) append(" The posting uses this exact name.")
                append(" Add it only if you have real hands-on evidence.")
            },
            suggestedSnippet = name,
            impactPoints = if (required) IMPACT_REQUIRED_SKILL else IMPACT_PREFERRED_SKILL,
            applied = id in appliedIds,
        )
    }

    private fun phrasingItems(
        result: MatchResult,
        resume: String,
        jobDescription: String,
        appliedIds: Set<String>,
    ): List<AtsFixItem> {
        if (jobDescription.isBlank() || resume.isEmpty()) return emptyList()
        val resumeLower = resume.lowercase()
        return result.matchedSkills.mapNotNull { matched ->
            val name = matched.canonical.trim()
            if (name.isEmpty()) return@mapNotNull null
            val pattern = Regex("""(?<![A-Za-z0-9])${Regex.escape(name)}(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE)
            val phrase = pattern.find(jobDescription)?.value ?: return@mapNotNull null
            if (phrase.lowercase() in resumeLower) return@mapNotNull null
            val id = "phrase-${slug(phrase)}"
            AtsFixItem(
                id = id,
                category = FixCategory.KEYWORD_PHRASING,
                title = "Mirror exact JD phrase: $phrase",
                rationale = "The posting says \"$phrase\". Repeat that exact wording once in your Summary or latest role.",
                suggestedSnippet = phrase,
                impactPoints = IMPACT_PHRASING,
                applied = id in appliedIds,
            )
        }.take(3)
    }

    private fun insertLineUnderSection(resumeText: String, section: SectionSpec, line: String): String {
        val lines = resumeText.lines().toMutableList()
        val index = lines.indexOfFirst { section.pattern.matches(it.trim()) }
        if (index < 0) {
            return appendSection(resumeText, "${section.heading}\n$line")
        }
        var insertAt = index + 1
        while (insertAt < lines.size && lines[insertAt].isBlank()) insertAt++
        lines.add(insertAt, line)
        return lines.joinToString("\n")
    }

    private fun appendSection(resumeText: String, block: String): String {
        val base = resumeText.trimEnd()
        return if (base.isEmpty()) block else "$base\n\n$block"
    }

    private fun slug(value: String): String =
        WORD.findAll(value.lowercase()).joinToString("-") { it.value }.ifEmpty { "item" }
}
