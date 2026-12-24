package com.jobradar.core.action

import com.jobradar.core.match.SkillLink
import com.jobradar.core.match.SkillTaxonomy
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.roundToInt

/** Grouping used by the compact ATS Check UI. */
enum class AtsSeverity { CRITICAL, POLISH }

/** One action row in the ATS audit. */
data class AtsAuditItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val severity: AtsSeverity,
    val impactPts: Int,
    val evidenceHint: String? = null,
    val suggestedSection: AtsSection? = null,
    val addText: String? = null,
    val insertAsHeading: Boolean = false,
    val skill: String? = null,
)

/** One check that already passes, shown collapsed in the UI. */
data class AtsPassedCheck(
    val title: String,
    val detail: String = "",
)

/** Transparent, deterministic on-device ATS audit of one resume against one role. */
data class AtsAuditResult(
    val overallScore: Int,
    val skillsScore: Int,
    val roleFitScore: Int,
    val formatScore: Int,
    val placementScore: Int,
    val criticalFixes: List<AtsAuditItem> = emptyList(),
    val polishItems: List<AtsAuditItem> = emptyList(),
    val passedChecks: List<AtsPassedCheck> = emptyList(),
    val matchedSkills: List<String> = emptyList(),
    val missingRequired: List<String> = emptyList(),
    val missingPreferred: List<String> = emptyList(),
    val wordCount: Int = 0,
    val totalBullets: Int = 0,
    val quantifiedBullets: Int = 0,
)

/**
 * Real on-device ATS Check engine in :core.
 *
 * Weighted score: Hard Skills & Aliases 45%, Role & Experience Fit 20%,
 * ATS Format & Parseability 20%, Evidence Placement 15%. Every point comes
 * from a real check; there are no timers, no network calls and no boilerplate
 * filler rows.
 */
object AtsAuditEngine {

    private const val WEIGHT_SKILLS = 0.45
    private const val WEIGHT_ROLE = 0.20
    private const val WEIGHT_FORMAT = 0.20
    private const val WEIGHT_PLACEMENT = 0.15

    private const val PREFERRED_WEIGHT = 0.35
    private const val PARTIAL_CREDIT = 0.5
    private const val QUANTIFIED_RATIO_TARGET = 0.35
    private const val MIN_WORDS = 350
    private const val MAX_WORDS = 850

    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val PHONE = Regex("""\+?\d[\d\s().-]{7,}\d""")
    private val DATE_RANGE = Regex("""^\s*\d{4}\s*[-–]\s*\d{4}\s*$""")
    private val LINK = Regex("""(https?://|www\.|linkedin\.com/|github\.com/)""", RegexOption.IGNORE_CASE)
    private val QUANTIFIED = Regex(
        """\d+%|\$\d+|\bQAR\b|\d+x\b|\d+\+?\s*(?:years?|yrs?|hrs?|hours?|days?|reports?|pipelines?)""",
        RegexOption.IGNORE_CASE,
    )
    private val BULLET = Regex("""^\s*[-•*]\s+""")
    private val WORD = Regex("""[A-Za-z0-9][A-Za-z0-9'+#./-]*""")
    private val YEARS = Regex("""(\d{1,2})\+?\s*(?:years?|yrs?)\b""", RegexOption.IGNORE_CASE)
    private const val MONTH_PATTERN =
        "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
    private val DATED_RANGE = Regex(
        """\b($MONTH_PATTERN\.?\s+)?((?:19|20)\d{2})\s*(?:[-–—]|to|until)\s*(?:($MONTH_PATTERN)\.?\s+)?((?:19|20)\d{2}|present|current|now|today)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val MONTH_INDEX = mapOf(
        "jan" to 0, "feb" to 1, "mar" to 2, "apr" to 3, "may" to 4, "jun" to 5,
        "jul" to 6, "aug" to 7, "sep" to 8, "oct" to 9, "nov" to 10, "dec" to 11,
    )

    private val STOP_WORDS = setOf(
        "and", "the", "of", "for", "with", "a", "an", "in", "to", "or", "at", "on", "by", "as",
        "is", "are", "role", "job", "position", "senior", "junior", "remote",
    )

    private val STANDARD_HEADINGS = listOf("Summary", "Experience", "Skills", "Education")

    private enum class SkillState { MATCHED, PARTIAL, MISSING }

    private data class SkillEval(
        val skill: String,
        val state: SkillState,
        val related: String? = null,
    ) {
        val credit: Double
            get() = when (state) {
                SkillState.MATCHED -> 1.0
                SkillState.PARTIAL -> PARTIAL_CREDIT
                SkillState.MISSING -> 0.0
            }
    }

    /** Run the four-factor audit for [target] against [resumeText]. */
    fun audit(target: AtsTarget, resumeText: String): AtsAuditResult {
        val resume = resumeText.trim()
        val required = target.requiredSkills.map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }
        val preferred = target.preferredSkills.map { it.trim() }.filter { it.isNotBlank() }
            .filter { pref -> required.none { it.equals(pref, ignoreCase = true) } }
            .distinctBy { it.lowercase() }

        val recognised = SkillTaxonomy.recognised(resume)

        fun evaluate(skill: String): SkillEval {
            if (SkillTaxonomy.mentionedIn(resume, skill)) return SkillEval(skill, SkillState.MATCHED)
            var best = SkillLink.NONE
            var bestCandidate: String? = null
            for (candidate in recognised) {
                val link = SkillTaxonomy.link(skill, candidate)
                if (link.weight > best.weight) {
                    best = link
                    bestCandidate = candidate
                }
            }
            return when {
                best.weight >= 1.0 -> SkillEval(skill, SkillState.MATCHED)
                best.isMatch -> SkillEval(skill, SkillState.PARTIAL, bestCandidate)
                else -> SkillEval(skill, SkillState.MISSING)
            }
        }

        val requiredEvals = required.map(::evaluate)
        val preferredEvals = preferred.map(::evaluate)

        // 1. Hard skills & aliases (45%).
        val totalSkillWeight = requiredEvals.size * 1.0 + preferredEvals.size * PREFERRED_WEIGHT
        val weightedMatched = requiredEvals.sumOf { it.credit } +
            preferredEvals.sumOf { it.credit * PREFERRED_WEIGHT }
        val skillsScore = if (totalSkillWeight <= 0.0) {
            100
        } else {
            ((weightedMatched / totalSkillWeight) * 100.0).roundToInt().coerceIn(0, 100)
        }

        val critical = mutableListOf<AtsAuditItem>()
        val polish = mutableListOf<AtsAuditItem>()

        fun skillImpact(weight: Double, credit: Double = 1.0): Int {
            if (totalSkillWeight <= 0.0) return 1
            return max(1, (100.0 * WEIGHT_SKILLS * weight * credit / totalSkillWeight).roundToInt())
        }

        requiredEvals.forEach { eval ->
            when (eval.state) {
                SkillState.MISSING -> critical += AtsAuditItem(
                    id = "skill-required-${slug(eval.skill)}",
                    title = "Add required skill: ${eval.skill}",
                    subtitle = "Required · +${skillImpact(1.0)} pts",
                    severity = AtsSeverity.CRITICAL,
                    impactPts = skillImpact(1.0),
                    suggestedSection = AtsSection.SKILLS,
                    addText = eval.skill,
                    skill = eval.skill,
                )
                SkillState.PARTIAL -> {
                    val hint = eval.related?.let { "Related: $it" }
                    val impact = skillImpact(1.0, PARTIAL_CREDIT)
                    polish += AtsAuditItem(
                        id = "skill-required-partial-${slug(eval.skill)}",
                        title = "Strengthen evidence: ${eval.skill}",
                        subtitle = listOfNotNull("Required", "+$impact pts", hint).joinToString(" · "),
                        severity = AtsSeverity.POLISH,
                        impactPts = impact,
                        evidenceHint = hint,
                        suggestedSection = AtsSection.SKILLS,
                        addText = eval.skill,
                        skill = eval.skill,
                    )
                }
                SkillState.MATCHED -> Unit
            }
        }
        preferredEvals.forEach { eval ->
            when (eval.state) {
                SkillState.MISSING -> {
                    val impact = skillImpact(PREFERRED_WEIGHT)
                    polish += AtsAuditItem(
                        id = "skill-preferred-${slug(eval.skill)}",
                        title = "Add preferred skill: ${eval.skill}",
                        subtitle = "Preferred · +$impact pts",
                        severity = AtsSeverity.POLISH,
                        impactPts = impact,
                        suggestedSection = AtsSection.SKILLS,
                        addText = eval.skill,
                        skill = eval.skill,
                    )
                }
                SkillState.PARTIAL -> {
                    val hint = eval.related?.let { "Related: $it" }
                    val impact = skillImpact(PREFERRED_WEIGHT, PARTIAL_CREDIT)
                    polish += AtsAuditItem(
                        id = "skill-preferred-partial-${slug(eval.skill)}",
                        title = "Strengthen evidence: ${eval.skill}",
                        subtitle = listOfNotNull("Preferred", "+$impact pts", hint).joinToString(" · "),
                        severity = AtsSeverity.POLISH,
                        impactPts = impact,
                        evidenceHint = hint,
                        suggestedSection = AtsSection.SKILLS,
                        addText = eval.skill,
                        skill = eval.skill,
                    )
                }
                SkillState.MATCHED -> Unit
            }
        }

        // 2. Role & experience fit (20%).
        val jobTitle = target.jobTitle.trim()
        val titleTokens = tokens(jobTitle)
        val summaryBody = AtsResumeSections.body(resume, AtsSection.SUMMARY)
        val headlineText = summaryBody.ifBlank { resume.lineSequence().take(4).joinToString("\n") }
        val titleMatched = titleTokens.count { containsWord(headlineText, it) }
        val titleFraction = if (titleTokens.isEmpty()) 1.0 else titleMatched.toDouble() / titleTokens.size
        val requiredYears = target.minYearsExp ?: extractYears(target.jobDescription)
        val cvYears = target.cvYearsExp ?: extractYears(resume)
        val experienceScore = when {
            requiredYears == null -> 100
            cvYears == null -> 50
            cvYears >= requiredYears -> 100
            cvYears >= requiredYears - 1 -> 75
            else -> 40
        }
        val roleFitScore = if (titleTokens.isEmpty()) {
            experienceScore
        } else {
            ((titleFraction * 0.6 + (experienceScore / 100.0) * 0.4) * 100.0).roundToInt().coerceIn(0, 100)
        }
        if (titleTokens.isNotEmpty() && titleFraction < 0.75) {
            val impact = max(1, (100.0 * WEIGHT_ROLE * 0.6 * (1.0 - titleFraction)).roundToInt())
            polish += AtsAuditItem(
                id = "role-title",
                title = "Mirror target title: $jobTitle",
                subtitle = "Role Fit · +$impact pts · Title match ${(titleFraction * 100).roundToInt()}%",
                severity = AtsSeverity.POLISH,
                impactPts = impact,
                suggestedSection = AtsSection.SUMMARY,
                addText = "Target role: $jobTitle",
            )
        }
        if (requiredYears != null && experienceScore < 100) {
            val impact = max(1, (100.0 * WEIGHT_ROLE * 0.4 * (1.0 - experienceScore / 100.0)).roundToInt())
            polish += AtsAuditItem(
                id = "role-years",
                title = "Show $requiredYears+ years of experience",
                subtitle = "Role Fit · +$impact pts · Found ${cvYears?.let { "$it years" } ?: "no dated total"}",
                severity = AtsSeverity.POLISH,
                impactPts = impact,
                suggestedSection = AtsSection.SUMMARY,
                addText = "$requiredYears+ years of experience delivering measurable results.",
            )
        }

        // 3. ATS format & parseability (20%).
        val hasEmail = EMAIL.containsMatchIn(resume)
        val hasPhone = PHONE.findAll(resume).any { match ->
            val digits = match.value.count { it.isDigit() }
            digits in 9..15 && !DATE_RANGE.matches(match.value)
        }
        val hasLink = LINK.containsMatchIn(resume)
        val contactOk = hasEmail && (hasPhone || hasLink)
        val missingHeadings = STANDARD_HEADINGS.filter { !AtsResumeSections.hasStandardHeading(resume, it) }
        val headingsOk = missingHeadings.isEmpty()
        val wordCount = WORD.findAll(resume).count()
        val wordOk = wordCount in MIN_WORDS..MAX_WORDS
        val bullets = resume.lines().map { it.trim() }.filter { BULLET.containsMatchIn(it) }
        val totalBullets = bullets.size
        val quantifiedBullets = bullets.count { QUANTIFIED.containsMatchIn(it) }
        val bulletRatio = if (totalBullets == 0) 0.0 else quantifiedBullets.toDouble() / totalBullets
        val bulletsOk = totalBullets > 0 && bulletRatio >= QUANTIFIED_RATIO_TARGET
        val formatPassed = listOf(contactOk, headingsOk, wordOk, bulletsOk).count { it }
        val formatScore = (formatPassed * 25).coerceIn(0, 100)
        val formatCheckImpact = max(1, (100.0 * WEIGHT_FORMAT / 4.0).roundToInt())

        if (!contactOk) {
            val missing = buildList {
                if (!hasEmail) add("email")
                if (!(hasPhone || hasLink)) add("phone or profile link")
            }.joinToString(" and ")
            val addText = buildList {
                if (!hasEmail) add("you@example.com")
                if (!(hasPhone || hasLink)) add("+000 000 0000 · linkedin.com/in/you")
            }.joinToString(" · ")
            critical += AtsAuditItem(
                id = "format-contact",
                title = "Add contact details",
                subtitle = "Format · +$formatCheckImpact pts · Missing $missing",
                severity = AtsSeverity.CRITICAL,
                impactPts = formatCheckImpact,
                suggestedSection = AtsSection.SUMMARY,
                addText = addText,
            )
        }
        if (!headingsOk) {
            critical += AtsAuditItem(
                id = "format-headings",
                title = "Add missing headings: ${missingHeadings.joinToString(", ")}",
                subtitle = "Format · +$formatCheckImpact pts · Summary, Experience, Skills, Education",
                severity = AtsSeverity.CRITICAL,
                impactPts = formatCheckImpact,
                addText = missingHeadings.joinToString("\n"),
                insertAsHeading = true,
            )
        }
        if (!wordOk) {
            val title = if (wordCount < MIN_WORDS) {
                "Resume is short: $wordCount words (aim $MIN_WORDS–$MAX_WORDS)"
            } else {
                "Resume is long: $wordCount words (aim $MIN_WORDS–$MAX_WORDS)"
            }
            critical += AtsAuditItem(
                id = "format-length",
                title = title,
                subtitle = "Format · +$formatCheckImpact pts",
                severity = AtsSeverity.CRITICAL,
                impactPts = formatCheckImpact,
                suggestedSection = AtsSection.EXPERIENCE,
                addText = "- Delivered [outcome] with [tool], improving [metric] by [X]%.",
            )
        }
        if (!bulletsOk) {
            val impact = max(1, (100.0 * WEIGHT_FORMAT / 4.0 * (1.0 - bulletRatio)).roundToInt())
            polish += AtsAuditItem(
                id = "format-quantified",
                title = if (totalBullets == 0) "Add quantified impact bullets" else "Quantify impact bullets",
                subtitle = "Polish · $quantifiedBullets of $totalBullets bullets have metrics · +$impact pts",
                severity = AtsSeverity.POLISH,
                impactPts = impact,
                suggestedSection = AtsSection.EXPERIENCE,
                addText = "- Delivered [outcome] with [tool], improving [metric] by [X]%.",
            )
        }
        if (resume.lines().any { line -> line.contains('|') || line.contains('\t') }) {
            polish += AtsAuditItem(
                id = "format-tables",
                title = "Remove tables or column characters",
                subtitle = "Polish · +1 pts · Simple single-column text parses best",
                severity = AtsSeverity.POLISH,
                impactPts = 1,
            )
        }

        // 4. Evidence placement (15%): required skills proved in Summary/Experience.
        val evidenceText = listOf(
            AtsResumeSections.body(resume, AtsSection.SUMMARY),
            AtsResumeSections.body(resume, AtsSection.EXPERIENCE),
        ).filter { it.isNotBlank() }.joinToString("\n")
        val matchedRequired = requiredEvals.filter { it.state == SkillState.MATCHED }
        val evidenced = matchedRequired.filter { SkillTaxonomy.mentionedIn(evidenceText, it.skill) }
        val placementScore = when {
            requiredEvals.isEmpty() -> 100
            matchedRequired.isEmpty() -> 0
            else -> ((evidenced.size.toDouble() / matchedRequired.size) * 100.0).roundToInt().coerceIn(0, 100)
        }
        matchedRequired.filter { eval -> evidenced.none { it.skill == eval.skill } }.forEach { eval ->
            val impact = max(1, (100.0 * WEIGHT_PLACEMENT / matchedRequired.size).roundToInt())
            polish += AtsAuditItem(
                id = "placement-${slug(eval.skill)}",
                title = "Prove ${eval.skill} in Experience",
                subtitle = "Evidence · +$impact pts · Listed only in Skills",
                severity = AtsSeverity.POLISH,
                impactPts = impact,
                suggestedSection = AtsSection.EXPERIENCE,
                addText = "Used ${eval.skill} to deliver measurable results.",
                skill = eval.skill,
            )
        }

        // Passed checks: matched skills plus passed format checks.
        val passed = mutableListOf<AtsPassedCheck>()
        requiredEvals.filter { it.state == SkillState.MATCHED }.forEach {
            passed += AtsPassedCheck(it.skill, "Required")
        }
        preferredEvals.filter { it.state == SkillState.MATCHED }.forEach {
            passed += AtsPassedCheck(it.skill, "Preferred")
        }
        if (contactOk) passed += AtsPassedCheck("Contact info", "Email and phone or link")
        if (headingsOk) passed += AtsPassedCheck("Standard headings", STANDARD_HEADINGS.joinToString(", "))
        if (wordOk) passed += AtsPassedCheck("Healthy length", "$wordCount words")
        if (bulletsOk) passed += AtsPassedCheck("Quantified bullets", "$quantifiedBullets of $totalBullets bullets")

        val overall = (
            skillsScore * WEIGHT_SKILLS +
                roleFitScore * WEIGHT_ROLE +
                formatScore * WEIGHT_FORMAT +
                placementScore * WEIGHT_PLACEMENT
            ).roundToInt().coerceIn(0, 100)

        return AtsAuditResult(
            overallScore = overall,
            skillsScore = skillsScore,
            roleFitScore = roleFitScore,
            formatScore = formatScore,
            placementScore = placementScore,
            criticalFixes = critical.sortedWith(
                compareByDescending<AtsAuditItem> { it.impactPts }.thenBy { it.id },
            ),
            polishItems = polish.sortedWith(
                compareByDescending<AtsAuditItem> { it.impactPts }.thenBy { it.id },
            ),
            passedChecks = passed.distinctBy { it.title.lowercase() },
            matchedSkills = (requiredEvals + preferredEvals)
                .filter { it.state == SkillState.MATCHED }
                .map { it.skill }
                .distinctBy { it.lowercase() },
            missingRequired = requiredEvals.filter { it.state == SkillState.MISSING }.map { it.skill },
            missingPreferred = preferredEvals.filter { it.state == SkillState.MISSING }.map { it.skill },
            wordCount = wordCount,
            totalBullets = totalBullets,
            quantifiedBullets = quantifiedBullets,
        )
    }

    /** Apply one audit fix to the real resume text in the suggested CV section. */
    fun applyFix(resumeText: String, item: AtsAuditItem): String {
        val add = item.addText?.trim().orEmpty()
        if (add.isEmpty()) return resumeText
        if (item.insertAsHeading) {
            var updated = resumeText
            add.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { heading ->
                updated = AtsResumeSections.appendHeading(updated, heading)
            }
            return updated
        }
        return when (item.suggestedSection ?: AtsSection.SKILLS) {
            AtsSection.SKILLS -> AtsResumeSections.addLine(resumeText, AtsSection.SKILLS, "- $add")
            AtsSection.SUMMARY -> AtsResumeSections.addLine(resumeText, AtsSection.SUMMARY, "- $add")
            AtsSection.EXPERIENCE -> AtsResumeSections.addLine(resumeText, AtsSection.EXPERIENCE, "- $add")
        }
    }

    private fun tokens(value: String): List<String> =
        Regex("""[A-Za-z0-9+#]+""").findAll(value.lowercase())
            .map { it.value }
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .distinct()
            .toList()

    private fun containsWord(text: String, word: String): Boolean {
        if (text.isBlank() || word.isBlank()) return false
        return Regex(
            "(?<![A-Za-z0-9])${Regex.escape(word)}(?![A-Za-z0-9])",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(text)
    }

    private fun extractYears(text: String): Int? {
        val stated = YEARS.findAll(text).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull()
        val experience = AtsResumeSections.body(text, AtsSection.EXPERIENCE).ifBlank { text }
        return listOfNotNull(stated, yearsFromDateRanges(experience)).maxOrNull()
    }

    /**
     * Total years from date ranges such as "2020 – 2023", "Jan 2020 – Mar 2023"
     * or "2020 – Present". Overlapping ranges are merged so shared months count once.
     */
    private fun yearsFromDateRanges(text: String): Int? {
        val intervals = DATED_RANGE.findAll(text).mapNotNull { match ->
            val startYear = match.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            val startMonth = monthIndex(match.groupValues[1])
            val endToken = match.groupValues[4]
            val isPresent = endToken.equals("present", true) || endToken.equals("current", true) ||
                endToken.equals("now", true) || endToken.equals("today", true)
            val endYear: Int
            val endMonth: Int
            if (isPresent) {
                val today = LocalDate.now()
                endYear = today.year
                endMonth = today.monthValue - 1
            } else {
                endYear = endToken.toIntOrNull() ?: return@mapNotNull null
                endMonth = monthIndex(match.groupValues[3])
            }
            val start = startYear * 12 + startMonth
            val end = endYear * 12 + endMonth
            if (end > start) start to end else null
        }.sortedBy { it.first }.toList()
        if (intervals.isEmpty()) return null
        var totalMonths = 0
        var curStart = intervals.first().first
        var curEnd = intervals.first().second
        for ((start, end) in intervals.drop(1)) {
            if (start <= curEnd) {
                if (end > curEnd) curEnd = end
            } else {
                totalMonths += curEnd - curStart
                curStart = start
                curEnd = end
            }
        }
        totalMonths += curEnd - curStart
        return totalMonths / 12
    }

    private fun monthIndex(token: String): Int {
        val key = token.trim().take(3).lowercase()
        return MONTH_INDEX[key] ?: 0
    }

    private fun slug(value: String): String =
        Regex("""[a-z0-9]+""").findAll(value.lowercase()).joinToString("-") { it.value }.ifEmpty { "item" }
}
