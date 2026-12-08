package com.jobradar.app.data

/**
 * Passes 2 and 3 of the on-device CV pipeline.
 *
 * Strategy A follows the layout (typography, section headers, indentation);
 * Strategy B is the deterministic ATS pattern parser (contact fields, year
 * ranges, skill lists). The two results are merged, audited, and only the
 * flagged sections are re-parsed.
 */
enum class AuditGap(val message: String) {
    TRUNCATED_BULLET("One or more bullets look cut off at a line wrap."),
    MISSING_COMPANY("An experience entry has no employer."),
    MISSING_DATE_RANGE("An experience entry has no date range."),
    MISSING_SUMMARY("A Summary heading exists but the summary is empty."),
    MISSING_SKILLS("A Skills heading exists but no skills were extracted."),
    MANGLED_EDUCATION_DATE("An education date was mangled."),
    MIXED_CERTIFICATIONS_ACHIEVEMENTS("Certifications and achievements are mixed together."),
}

data class GoldParseResult(
    val profile: StructuredCvProfile,
    val confidence: Int,
    val gaps: List<AuditGap>,
    val diagnostics: List<String>,
)

object GoldStandardCvParser {

    private enum class Section {
        HEADER, SUMMARY, SKILLS, EXPERIENCE, EDUCATION, CERTIFICATIONS, ACHIEVEMENTS, PROJECTS, NONE,
    }

    private val EMAIL = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
    private val PHONE = Regex("""\+?\d[\d\s\-()]{7,}\d""")
    private val LINKEDIN = Regex(
        """https?://(?:[a-z]{2,3}\.)?linkedin\.com/in/[A-Za-z0-9._%\-/]+""",
        RegexOption.IGNORE_CASE,
    )
    private val GITHUB = Regex(
        """https?://(?:www\.)?github\.com/[A-Za-z0-9._\-/]+""",
        RegexOption.IGNORE_CASE,
    )
    private val URL = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val BULLET_PREFIX = Regex("""^\s*(?:[•▪◦‣·*+\-–—]|\d+[.)])\s+""")
    private val MONTH = """(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*"""
    private val DATE_RANGE = Regex(
        """(?:$MONTH\s+)?\b(?:19|20)\d{2}\b\s*(?:–|—|-|to)\s*""" +
            """(?:Present|Current|Now|Ongoing|(?:$MONTH\s+)?\b(?:19|20)\d{2}\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val YEAR = Regex("""\b(?:19|20)\d{2}\b""")
    private val DATE_SPLIT = Regex("""\s*(?:–|—|-)\s*|\s+to\s+""", RegexOption.IGNORE_CASE)
    private val SKILL_PROSE_STARTERS = setOf(
        "i", "we", "my", "our", "and", "or", "to", "with", "the", "a", "an", "for",
        "across", "delivered", "led", "built", "responsible", "using", "including",
    )
    private val TRUNCATED_END = Regex("""(?i)(?:[,;:]|\b(?:and|for|with|using|across|to|of|in))$""")
    private val LOCATION_WORDS = Regex(
        "(?i)\\b(Pakistan|India|United Kingdom|UK|USA|United States|Canada|Germany|France|Spain|Netherlands|" +
            "UAE|Dubai|Abu Dhabi|Saudi Arabia|Riyadh|Jeddah|Qatar|Doha|Kuwait|Bahrain|Oman|Muscat|Egypt|Cairo|" +
            "Australia|Singapore|Lahore|Karachi|Islamabad|London|Berlin|Amsterdam|Toronto|Remote)\\b",
    )
    private val AWARD_WORDS = Regex(
        """(?i)\b(award|winner|achievement|recognized|recognised|honou?r|scholarship|medal|dean's|top \d+)\b""",
    )
    private val CERT_WORDS = Regex(
        "(?i)\\b(certified|certification|certificate|course|training|aws|azure|google cloud|scrum|pmp|cissp|ccna|itil)\\b",
    )

    fun parse(lines: List<StyledLine>): StructuredCvProfile = parseDetailed(lines).profile

    fun parseDetailed(lines: List<StyledLine>): GoldParseResult {
        val diagnostics = mutableListOf<String>()
        val content = lines.filter { it.text.isNotBlank() }
        if (content.isEmpty()) {
            val message = "No CV content was extracted."
            return GoldParseResult(
                profile = StructuredCvProfile(diagnostics = listOf(message)),
                confidence = 0,
                gaps = emptyList(),
                diagnostics = listOf(message),
            )
        }

        // Pass 2: dual parse + audit.
        val layout = parseLayout(content, diagnostics)
        val patterns = parsePatterns(content)
        val merged = merge(layout, patterns)
        val firstAudit = audit(merged, content)

        // Pass 3: targeted repair for flagged sections only.
        val repaired = reparseGaps(merged, content, firstAudit.gaps, diagnostics)
        val finalAudit = audit(repaired, content)

        diagnostics.add("3-pass ensemble parse · confidence ${finalAudit.confidence}/100")
        finalAudit.gaps.forEach { gap ->
            if (gap.message !in diagnostics) diagnostics.add(gap.message)
        }
        return GoldParseResult(
            profile = repaired.copy(diagnostics = diagnostics),
            confidence = finalAudit.confidence,
            gaps = finalAudit.gaps,
            diagnostics = diagnostics,
        )
    }

    // ------------------------------------------------------------------
    // Strategy A: typography + layout
    // ------------------------------------------------------------------

    private fun parseLayout(lines: List<StyledLine>, diagnostics: MutableList<String>): StructuredCvProfile {
        val header = mutableListOf<StyledLine>()
        val summaryLines = mutableListOf<String>()
        val skills = mutableListOf<String>()
        val experiences = mutableListOf<ExperienceEntry>()
        val education = mutableListOf<EducationEntry>()
        val certifications = mutableListOf<String>()
        val achievements = mutableListOf<String>()
        val projects = mutableListOf<String>()

        var section = Section.NONE
        var currentIndex = -1
        var awaitingCompany = false

        for ((index, styled) in lines.withIndex()) {
            val text = styled.text.trim()
            if (text.isEmpty()) continue
            val detected = detectSection(text, styled)
            if (detected != null) {
                section = detected
                currentIndex = -1
                awaitingCompany = false
                continue
            }
            if (section == Section.NONE) {
                header.add(styled)
                continue
            }
            when (section) {
                Section.SUMMARY -> summaryLines.add(cleanInline(text))
                Section.SKILLS -> skills.addAll(splitSkills(text))
                Section.CERTIFICATIONS -> certifications.add(cleanInline(text))
                Section.ACHIEVEMENTS -> achievements.add(cleanInline(text))
                Section.PROJECTS -> projects.add(cleanInline(text))
                Section.EDUCATION -> {
                    if (text.any { it.isLetter() }) education.add(parseEducation(text))
                }
                Section.EXPERIENCE -> {
                    val bullet = bulletText(text)
                    if (bullet != null) {
                        if (currentIndex >= 0) {
                            val role = experiences[currentIndex]
                            experiences[currentIndex] = role.copy(bullets = role.bullets + bullet)
                        } else {
                            experiences.add(ExperienceEntry(title = "", bullets = listOf(bullet)))
                            currentIndex = experiences.lastIndex
                        }
                        awaitingCompany = false
                        continue
                    }
                    val combined = parseCombinedHeader(text)
                    if (combined != null) {
                        experiences.add(combined)
                        currentIndex = experiences.lastIndex
                        awaitingCompany = false
                        continue
                    }
                    val companyLine = parseCompanyLine(text)
                    if (companyLine != null) {
                        if (currentIndex >= 0) {
                            val role = experiences[currentIndex]
                            experiences[currentIndex] = role.copy(
                                employer = if (role.employer.isBlank()) companyLine.employer else role.employer,
                                startYm = if (role.startYm.isBlank()) companyLine.start else role.startYm,
                                endYm = if (role.endYm.isBlank()) companyLine.end else role.endYm,
                                title = if (role.title.isBlank()) companyLine.remainder else role.title,
                            )
                        } else {
                            experiences.add(
                                ExperienceEntry(
                                    employer = companyLine.employer,
                                    startYm = companyLine.start,
                                    endYm = companyLine.end,
                                ),
                            )
                            currentIndex = experiences.lastIndex
                        }
                        awaitingCompany = false
                        continue
                    }

                    // A "Category: item1, item2" line is a stray skills row,
                    // never a job title; and a full sentence is prose.
                    if (isCategorizedList(text)) {
                        awaitingCompany = false
                        continue
                    }

                    val next = nextContent(lines, index)
                    val nextIsCompany = next != null &&
                        (parseCompanyLine(next.text.trim()) != null || parseCombinedHeader(next.text.trim()) != null)
                    val looksLikeTitle = text.length <= 80 &&
                        !text.endsWith(".") &&
                        text.split(Regex("""\s+""")).size in 2..10 &&
                        (nextIsCompany || (styled.isBold && currentIndex >= 0 && experiences[currentIndex].bullets.isNotEmpty()))

                    if (currentIndex < 0) {
                        experiences.add(ExperienceEntry(title = text))
                        currentIndex = experiences.lastIndex
                        awaitingCompany = true
                    } else if (looksLikeTitle) {
                        experiences.add(ExperienceEntry(title = text))
                        currentIndex = experiences.lastIndex
                        awaitingCompany = true
                    } else if (awaitingCompany && experiences[currentIndex].employer.isBlank()) {
                        val role = experiences[currentIndex]
                        experiences[currentIndex] = role.copy(employer = text)
                        awaitingCompany = false
                    } else {
                        val role = experiences[currentIndex]
                        if (role.bullets.isNotEmpty()) {
                            val bullets = role.bullets.toMutableList()
                            bullets[bullets.lastIndex] = (bullets.last() + " " + text).trim()
                            experiences[currentIndex] = role.copy(bullets = bullets)
                        } else {
                            experiences[currentIndex] = role.copy(title = role.title.ifBlank { text })
                        }
                    }
                }
                Section.HEADER, Section.NONE -> header.add(styled)
            }
        }

        val name = extractName(header)
        val diagnosticsCandidate = if (experiences.isEmpty()) {
            "No experience roles were detected; confirm the Work History section in review."
        } else {
            "Layout pass found ${experiences.size} role(s) and ${experiences.sumOf { it.bullets.size }} bullet(s)."
        }
        diagnostics.add(diagnosticsCandidate)

        return StructuredCvProfile(
            fullName = name,
            summary = summaryLines.joinToString(" ").trim(),
            experiences = experiences,
            education = education,
            certifications = certifications,
            achievements = achievements,
            projects = projects,
            skills = skills.distinct(),
            bullets = experiences.flatMap { it.bullets },
        )
    }

    // ------------------------------------------------------------------
    // Strategy B: deterministic ATS patterns
    // ------------------------------------------------------------------

    private fun parsePatterns(lines: List<StyledLine>): StructuredCvProfile {
        val text = lines.joinToString("\n") { it.text }
        val email = EMAIL.find(text)?.value.orEmpty()
        val phone = PHONE.findAll(text)
            .map { it.value.trim() }
            .firstOrNull { !EMAIL.containsMatchIn(it) }
            .orEmpty()
        val linkedin = LINKEDIN.find(text)?.value.orEmpty()
        val github = GITHUB.find(text)?.value.orEmpty()

        val header = mutableListOf<StyledLine>()
        for (line in lines.take(10)) {
            if (detectSection(line.text.trim(), line) != null) break
            header.add(line)
        }
        var location = ""
        for (line in header) {
            val candidate = extractLocation(line.text)
            if (candidate != null) {
                location = candidate
                break
            }
        }
        return StructuredCvProfile(
            fullName = extractName(header),
            contactEmail = email,
            phone = phone,
            location = location,
            linkedinUrl = linkedin,
            githubUrl = github,
        )
    }

    private fun merge(layout: StructuredCvProfile, patterns: StructuredCvProfile): StructuredCvProfile {
        val experiences = layout.experiences
        return layout.copy(
            fullName = layout.fullName.ifBlank { patterns.fullName },
            contactEmail = layout.contactEmail.ifBlank { patterns.contactEmail },
            phone = layout.phone.ifBlank { patterns.phone },
            location = layout.location.ifBlank { patterns.location },
            linkedinUrl = layout.linkedinUrl.ifBlank { patterns.linkedinUrl },
            githubUrl = layout.githubUrl.ifBlank { patterns.githubUrl },
            bullets = if (layout.bullets.isNotEmpty()) layout.bullets else experiences.flatMap { it.bullets },
        )
    }

    // ------------------------------------------------------------------
    // Audit gate
    // ------------------------------------------------------------------

    private data class AuditResult(val confidence: Int, val gaps: List<AuditGap>)

    private fun audit(profile: StructuredCvProfile, raw: List<StyledLine>): AuditResult {
        val gaps = mutableListOf<AuditGap>()
        val rawText = raw.joinToString("\n") { it.text }

        if (profile.experiences.flatMap { it.bullets }.any { bulletLooksCutOff(it, raw) }) {
            gaps.add(AuditGap.TRUNCATED_BULLET)
        }
        if (profile.experiences.any { it.employer.isBlank() }) {
            gaps.add(AuditGap.MISSING_COMPANY)
        }
        if (YEAR.containsMatchIn(rawText) && profile.experiences.any { it.dateRange.isBlank() }) {
            gaps.add(AuditGap.MISSING_DATE_RANGE)
        }
        if (hasHeading(raw, Section.SUMMARY) && profile.summary.isBlank()) {
            gaps.add(AuditGap.MISSING_SUMMARY)
        }
        if (hasHeading(raw, Section.SKILLS) && profile.skills.isEmpty()) {
            gaps.add(AuditGap.MISSING_SKILLS)
        }
        if (profile.education.any { hasMangledDate(it) }) {
            gaps.add(AuditGap.MANGLED_EDUCATION_DATE)
        }
        if (certificationsMixedWithAchievements(profile)) {
            gaps.add(AuditGap.MIXED_CERTIFICATIONS_ACHIEVEMENTS)
        }

        val distinct = gaps.distinct()
        val confidence = (100 - distinct.size * 12).coerceIn(0, 100)
        return AuditResult(confidence, distinct)
    }

    private fun bulletLooksCutOff(bullet: String, raw: List<StyledLine>): Boolean {
        if (bullet.isBlank()) return false
        if (TRUNCATED_END.containsMatchIn(bullet.trim())) return true
        val needle = bullet.trim().takeLast(40)
        if (needle.length < 12) return false
        val index = raw.indexOfFirst { it.text.trim().endsWith(needle) }
        if (index < 0 || index + 1 >= raw.size) return false
        val nextStyled = raw[index + 1]
        val next = nextStyled.text.trim()
        if (next.isEmpty() || BULLET_PREFIX.containsMatchIn(next)) return false
        if (detectSection(next, nextStyled) != null) return false
        if (parseCompanyLine(next) != null) return false
        return next.firstOrNull()?.isLowerCase() == true
    }

    private fun hasMangledDate(entry: EducationEntry): Boolean {
        val value = "${entry.startYm} ${entry.endYm}".trim()
        if (value.isEmpty()) return false
        if (Regex("""(?<!\d)0\d{2}(?!\d)""").containsMatchIn(value)) return true
        if (Regex("""\b(?:19|20)\d{1,3}[-–—]""").containsMatchIn(value)) return true
        if (value.endsWith("-") || value.endsWith("–") || value.endsWith("—")) return true
        return false
    }

    private fun certificationsMixedWithAchievements(profile: StructuredCvProfile): Boolean {
        if (profile.certifications.any { AWARD_WORDS.containsMatchIn(it) }) return true
        if (profile.achievements.any { CERT_WORDS.containsMatchIn(it) }) return true
        return false
    }

    private fun hasHeading(raw: List<StyledLine>, section: Section): Boolean =
        raw.any { detectSection(it.text.trim(), it) == section }

    // ------------------------------------------------------------------
    // Pass 3: targeted reparse
    // ------------------------------------------------------------------

    private fun reparseGaps(
        profile: StructuredCvProfile,
        raw: List<StyledLine>,
        gaps: List<AuditGap>,
        diagnostics: MutableList<String>,
    ): StructuredCvProfile {
        var result = profile
        if (AuditGap.TRUNCATED_BULLET in gaps) {
            result = restitchBullets(result, raw)
            diagnostics.add("Re-stitched wrapped bullets against the raw layout.")
        }
        if (AuditGap.MISSING_COMPANY in gaps || AuditGap.MISSING_DATE_RANGE in gaps) {
            result = repairExperience(result, raw)
            diagnostics.add("Re-scanned company and date lines below flagged role titles.")
        }
        if (AuditGap.MISSING_SUMMARY in gaps) {
            val summary = extractSection(raw, Section.SUMMARY).joinToString(" ").trim()
            if (summary.isNotBlank()) result = result.copy(summary = summary)
        }
        if (AuditGap.MISSING_SKILLS in gaps) {
            val recovered = extractSection(raw, Section.SKILLS).flatMap { splitSkills(it) }
            if (recovered.isNotEmpty()) result = result.copy(skills = (result.skills + recovered).distinct())
        }
        if (AuditGap.MANGLED_EDUCATION_DATE in gaps) {
            val repaired = extractSection(raw, Section.EDUCATION)
                .map { parseEducation(it) }
                .filter { it.institution.isNotBlank() }
            if (repaired.isNotEmpty()) result = result.copy(education = repaired)
        }
        if (AuditGap.MIXED_CERTIFICATIONS_ACHIEVEMENTS in gaps) {
            val certLines = extractSection(raw, Section.CERTIFICATIONS)
            val achievementLines = extractSection(raw, Section.ACHIEVEMENTS)
            result = result.copy(
                certifications = certLines.filter { !AWARD_WORDS.containsMatchIn(it) },
                achievements = achievementLines.filter { !CERT_WORDS.containsMatchIn(it) } + certLines.filter { AWARD_WORDS.containsMatchIn(it) },
            )
        }
        return result.copy(bullets = result.experiences.flatMap { it.bullets })
    }

    private fun restitchBullets(profile: StructuredCvProfile, raw: List<StyledLine>): StructuredCvProfile {
        val repaired = profile.experiences.map { entry ->
            entry.copy(bullets = entry.bullets.map { stitchBullet(it, raw) })
        }
        return profile.copy(experiences = repaired)
    }

    private fun stitchBullet(bullet: String, raw: List<StyledLine>): String {
        val needle = bullet.trim().take(60)
        if (needle.isEmpty()) return bullet
        val start = raw.indexOfFirst {
            val text = it.text.trim()
            text.startsWith(needle) || text.contains(needle)
        }
        if (start < 0) return bullet.trim()
        val builder = StringBuilder(bullet.trim())
        var index = start + 1
        while (index < raw.size) {
            val styled = raw[index]
            val next = styled.text.trim()
            if (next.isEmpty()) {
                index++
                continue
            }
            if (BULLET_PREFIX.containsMatchIn(next)) break
            if (detectSection(next, styled) != null) break
            if (parseCompanyLine(next) != null) break
            if (next.firstOrNull()?.isLowerCase() != true) break
            builder.append(' ').append(next)
            index++
        }
        return builder.toString().trim()
    }

    private fun repairExperience(profile: StructuredCvProfile, raw: List<StyledLine>): StructuredCvProfile {
        val repaired = profile.experiences.map { entry -> repairEntry(entry, raw) }
        return profile.copy(experiences = repaired)
    }

    private fun repairEntry(entry: ExperienceEntry, raw: List<StyledLine>): ExperienceEntry {
        if (entry.employer.isNotBlank() && entry.dateRange.isNotBlank()) return entry
        if (entry.title.isBlank()) return entry
        val titleIndex = raw.indexOfFirst { it.text.contains(entry.title, ignoreCase = true) }
        if (titleIndex < 0) return entry
        var company = entry.employer
        var start = entry.startYm
        var end = entry.endYm
        for (offset in 1..3) {
            val line = raw.getOrNull(titleIndex + offset)?.text?.trim().orEmpty()
            if (line.isEmpty()) continue
            val parsed = parseCompanyLine(line) ?: continue
            if (company.isBlank()) company = parsed.employer
            if (start.isBlank()) start = parsed.start
            if (end.isBlank()) end = parsed.end
            break
        }
        return entry.copy(employer = company, startYm = start, endYm = end)
    }

    private fun extractSection(raw: List<StyledLine>, section: Section): List<String> {
        val out = mutableListOf<String>()
        var active = false
        for (line in raw) {
            val detected = detectSectionWide(line.text.trim())
            if (detected != null) {
                active = detected == section
                continue
            }
            if (active) out.add(cleanInline(line.text))
        }
        return out
    }

    // ------------------------------------------------------------------
    // Shared parsing helpers
    // ------------------------------------------------------------------

    private data class CompanyLine(val employer: String, val start: String, val end: String, val remainder: String)

    private fun parseCompanyLine(text: String): CompanyLine? {
        val range = DATE_RANGE.find(text) ?: return null
        val parts = text.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        var employer = ""
        var remainder = ""
        if (parts.size >= 2) {
            val dateIndex = parts.indexOfFirst { DATE_RANGE.containsMatchIn(it) }
            if (dateIndex >= 0) {
                employer = parts.take(dateIndex).joinToString(", ")
                remainder = parts.drop(dateIndex + 1).joinToString(" | ").trim()
            }
        }
        if (employer.isBlank()) {
            employer = DATE_RANGE.replace(text, " ").trim(' ', ',', '|', '-', '–', '—')
        }
        val (start, end) = splitDateRange(range.value)
        return CompanyLine(
            employer = stripEmployerLocation(employer.trim().trim('|', ',').trim()),
            start = start,
            end = end,
            remainder = remainder,
        )
    }

    private fun parseCombinedHeader(text: String): ExperienceEntry? {
        if (!text.contains('|')) return null
        val parts = text.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 3) return null
        val dateIndex = parts.indexOfFirst { DATE_RANGE.containsMatchIn(it) }
        if (dateIndex < 2) return null
        val (start, end) = splitDateRange(parts[dateIndex])
        return ExperienceEntry(
            employer = stripEmployerLocation(parts.subList(1, dateIndex).joinToString(", ").trim()),
            title = parts.first(),
            startYm = start,
            endYm = end,
        )
    }

    /** "Qatar Airways, Doha, Qatar" -> "Qatar Airways"; the city is not the employer. */
    private fun stripEmployerLocation(employer: String): String {
        val parts = employer.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return employer.trim()
        val kept = parts.dropLastWhile { part ->
            part.length <= 30 && (LOCATION_WORDS.containsMatchIn(part) || part.equals("Remote", true))
        }
        return if (kept.isEmpty()) parts.first() else kept.joinToString(", ")
    }

    /** `Cloud & Big Data: Azure, Databricks, Spark` is a skills row, not a role. */
    private fun isCategorizedList(text: String): Boolean {
        val colon = text.indexOf(':')
        if (colon !in 1..48) return false
        if (text.substring(0, colon).split(' ').size > 7) return false
        val tail = text.substring(colon + 1)
        return tail.count { it == ',' || it == ';' || it == '|' } >= 2
    }

    private fun splitDateRange(range: String): Pair<String, String> {
        val cleaned = range.trim()
        val separator = DATE_SPLIT.find(cleaned) ?: return cleaned to ""
        val start = cleaned.substring(0, separator.range.first).trim()
        val end = cleaned.substring(separator.range.last + 1).trim()
        return start to end
    }

    private fun parseEducation(text: String): EducationEntry {
        val range = DATE_RANGE.find(text)
        val dateText = range?.value.orEmpty()
        val withoutDate = if (range != null) {
            text.replaceRange(range.range, " | ")
        } else {
            text
        }
        val parts = withoutDate.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        val institution = parts.firstOrNull().orEmpty()
        val credential = parts.drop(1).joinToString(" | ").trim()
        val (start, end) = if (dateText.isNotBlank()) splitDateRange(dateText) else "" to ""
        return EducationEntry(
            institution = institution,
            credential = credential,
            startYm = start,
            endYm = end,
        )
    }

    private fun splitSkills(line: String): List<String> {
        val trimmed = cleanInline(line)
        if (trimmed.isEmpty()) return emptyList()
        var body = trimmed
        val colon = trimmed.indexOf(':')
        if (colon in 1..48 && trimmed.substring(0, colon).split(' ').size <= 6) {
            body = trimmed.substring(colon + 1)
        }
        return body.split(',', ';', '|', '•')
            .map { it.replace(Regex("""\s+"""), " ").trim().lowercase() }
            .map { it.trim(',', '.', '-', '–', '—', '*', ' ') }
            .filter { it.isNotEmpty() && it.any { ch -> ch.isLetter() } }
            .filterNot { looksLikeProseToken(it) }
            .distinct()
    }

    private fun looksLikeProseToken(token: String): Boolean {
        if (token.length > 40 || token.contains('@')) return true
        if (token.count { it == '(' } != token.count { it == ')' }) return true
        val words = token.split(' ').filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > 5) return true
        if (words.first() in SKILL_PROSE_STARTERS) return true
        if (token.count { it == '.' } > 1) return true
        return false
    }

    private fun bulletText(text: String): String? {
        if (!BULLET_PREFIX.containsMatchIn(text)) return null
        return cleanInline(text).ifBlank { null }
    }

    private fun cleanInline(text: String): String {
        var value = text.trim()
        while (BULLET_PREFIX.containsMatchIn(value)) {
            value = value.replaceFirst(BULLET_PREFIX, "").trim()
        }
        return value.replace(Regex("""\s+"""), " ").trim()
    }

    /** The first non-empty header line on page 1 that looks like a person's name. */
    private fun extractName(header: List<StyledLine>): String {
        val pageOne = header.filter { it.page <= 1 }
        val scope = pageOne.ifEmpty { header }
        val chosen = scope.take(6).firstOrNull { line ->
            val text = line.text.trim()
            text.isNotEmpty() &&
                !EMAIL.containsMatchIn(text) &&
                !PHONE.containsMatchIn(text) &&
                !URL.containsMatchIn(text) &&
                !text.contains('@') &&
                text.none { it.isDigit() } &&
                detectSection(text, line) == null &&
                plausibleName(text)
        }
        return chosen?.text?.trim().orEmpty()
    }

    private fun plausibleName(text: String): Boolean {
        val words = text.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (words.size !in 2..5) return false
        if (words.any { word -> word.any { it.isDigit() } }) return false
        return words.all { word -> word.all { it.isLetter() || it == '-' || it == '\'' || it == '.' } }
    }

    private fun extractLocation(text: String): String? {
        val parts = text.split('|', '•').map { it.trim() }.filter { it.isNotEmpty() }
        for (part in parts) {
            if (EMAIL.containsMatchIn(part) || URL.containsMatchIn(part) || PHONE.containsMatchIn(part)) continue
            if (part.count { it.isLetter() } < 3) continue
            if (part.length > 60) continue
            if (part.any { it.isDigit() } && !part.contains(',')) continue
            if (part.contains(',') || LOCATION_WORDS.containsMatchIn(part)) return part
        }
        return null
    }

    private fun nextContent(lines: List<StyledLine>, index: Int): StyledLine? {
        var cursor = index + 1
        while (cursor < lines.size) {
            if (lines[cursor].text.isNotBlank()) return lines[cursor]
            cursor++
        }
        return null
    }

    /**
     * Whole-line headings only. A prose sentence that merely contains "skill",
     * "technology" or "experience" must never switch sections.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun detectSection(text: String, line: StyledLine): Section? {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return null
        return sectionAlias(normalized)
    }

    private fun detectSectionWide(text: String): Section? {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return null
        return sectionAlias(normalized)
    }

    private val SECTION_RULES: List<Pair<Regex, Section>> = listOf(
        Regex("""^(?:professional |executive |career |personal |profile )?summary$""") to Section.SUMMARY,
        Regex("""^(?:career |professional )?objective$""") to Section.SUMMARY,
        Regex("""^(?:about me|profile|professional profile|personal profile)$""") to Section.SUMMARY,
        Regex("""^summary of (?:experience|qualifications|profile)$""") to Section.SUMMARY,
        Regex(
            """^(?:core |key |technical |professional |it |soft )?skills(?: (?:and )?(?:technologies|tools|competencies|proficiencies))?$""",
        ) to Section.SKILLS,
        Regex("""^(?:technologies|tech stack|technical proficiencies|competencies|areas of expertise|tools and technologies)$""") to Section.SKILLS,
        Regex("""^(?:professional |work |employment |career |relevant )?(?:experience|history)$""") to Section.EXPERIENCE,
        Regex("""^(?:experience summary|professional background|roles|employment)$""") to Section.EXPERIENCE,
        Regex("""^education(?: (?:and training|background|qualifications))?$""") to Section.EDUCATION,
        Regex("""^(?:academic background|academic qualifications|qualifications|educational background)$""") to Section.EDUCATION,
        Regex(
            """^certifications?(?: (?:and )?(?:training|licenses))?$""",
        ) to Section.CERTIFICATIONS,
        Regex(
            """^(?:licenses?(?: and certifications?)?|training(?: and certifications?)?|professional development|courses)$""",
        ) to Section.CERTIFICATIONS,
        Regex(
            """^(?:key )?achievements?$""",
        ) to Section.ACHIEVEMENTS,
        Regex(
            """^awards?(?: (?:and )?(?:achievements|honors|honours|recognition))?$""",
        ) to Section.ACHIEVEMENTS,
        Regex("""^(?:honors|honours|accomplishments|recognitions)$""") to Section.ACHIEVEMENTS,
        Regex("""^(?:projects|selected projects|personal projects|portfolio|publications)$""") to Section.PROJECTS,
    )

    private fun sectionAlias(normalized: String): Section? =
        SECTION_RULES.firstOrNull { (pattern, _) -> pattern.matches(normalized) }?.second

    private fun normalize(text: String): String =
        text.trim()
            .trim(':', '-', '–', '—', '|')
            .lowercase()
            .replace(Regex("""[^a-z0-9 ]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    private fun isAllCaps(text: String): Boolean {
        val letters = text.count { it.isLetter() }
        return letters > 0 && text == text.uppercase()
    }
}
