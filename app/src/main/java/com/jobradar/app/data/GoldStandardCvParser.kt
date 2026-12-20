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

    /** ML Kit confidence below this value is shown to the user as uncertain. */
    private const val OCR_CONFIDENCE_THRESHOLD = 0.70f

    private enum class Section {
        HEADER, SUMMARY, SKILLS, EXPERIENCE, EDUCATION, CERTIFICATIONS, ACHIEVEMENTS, AWARDS,
        PROJECTS, LANGUAGES, MEMBERSHIPS, PUBLICATIONS, TEACHING, RESEARCH, FUNDING, OTHER, NONE,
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
    private val BULLET_PREFIX = Regex("""^\s*(?:[•▪◦‣·>*+\-–—]|\d+[.)])\s+""")
    private val MONTH = """(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*"""
    private val DATE_RANGE = Regex(
        """(?:$MONTH\s+)?\b(?:19|20)\d{2}\b\s*(?:–|—|-|to|bis)\s*""" +
            """(?:Present|Current|Now|Ongoing|Heute|Aujourd'hui|Actualidad|(?:$MONTH\s+)?\b(?:19|20)\d{2}\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val YEAR = Regex("""\b(?:19|20)\d{2}\b""")
    private val SINGLE_YEAR_PAREN = Regex("""\(\s*((?:19|20)\d{2})\s*\)\s*$""")
    private val ROLE_WORD = Regex(
        """(?i)\b(lecturer|instructor|professor|teacher|fellow|researcher|engineer|developer|analyst|manager|director|coordinator|specialist|consultant|assistant|associate|intern|officer|lead|head|scientist|technician|administrator|advisor)\b""",
    )
    private val DATE_SPLIT = Regex("""\s*(?:–|—|-)\s*|\s+(?:to|bis)\s+""", RegexOption.IGNORE_CASE)
    private val SKILL_PROSE_STARTERS = setOf(
        "i", "we", "my", "our", "and", "or", "to", "with", "the", "a", "an", "for",
        "across", "delivered", "led", "built", "responsible", "using", "including",
    )
    private val TRUNCATED_END = Regex("""(?i)(?:[,;:]|\b(?:and|for|with|using|across|to|of|in))$""")
    private val LOCATION_WORDS = Regex(
        "(?i)\\b(Pakistan|India|United Kingdom|UK|USA|United States|Canada|Germany|France|Spain|Netherlands|" +
            "UAE|United Arab Emirates|Emirates|Dubai|Abu Dhabi|Sharjah|Saudi Arabia|Riyadh|Jeddah|Qatar|Doha|" +
            "Kuwait|Bahrain|Oman|Muscat|Egypt|Cairo|Jordan|Amman|Lebanon|Turkey|Türkiye|" +
            "Australia|Singapore|Ireland|Poland|Sweden|Norway|Denmark|Switzerland|Italy|Portugal|Malaysia|" +
            "Philippines|Bangladesh|Sri Lanka|New Zealand|South Africa|Kenya|Nigeria|Japan|China|" +
            "Lahore|Karachi|Islamabad|Rawalpindi|Faisalabad|London|Manchester|Birmingham|Berlin|Amsterdam|" +
            "Toronto|Vancouver|New York|Austin|Seattle|Remote|Hybrid|Onsite)\\b",
    )
    private val SKILL_WORDS = Regex(
        "(?i)\\b(sql|power\\s*bi|python|etl|elt|data|cloud|azure|aws|gcp|spark|tableau|excel|bi|analytics|" +
            "engineering|databricks|snowflake|kafka|airflow|dbt|scala|java|looker|ssis|ssrs|nifi|bigquery|" +
            "warehousing|orchestration|programming|reporting)\\b",
    )
    private val CITY_COUNTRY = Regex(
        "^[A-Z][A-Za-z.'\\-]+(?: [A-Z][A-Za-z.'\\-]+){0,3}, ?(?:[A-Z]{2}|[A-Z][A-Za-z.'\\-]+(?: [A-Z][A-Za-z.'\\-]+){0,2})$",
    )
    private val EMPLOYER_SUFFIX = Regex(
        "(?i)\\b(ltd|pvt|pvt\\.|inc|llc|airways|authority|limited|corporation|company|consulting)\\b",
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
        val ocrPages = content.filter { it.ocr }.map { it.page }.distinct().sorted()
        val lowConfidence = content.count { it.ocr && (it.confidence ?: 1f) < OCR_CONFIDENCE_THRESHOLD }
        if (ocrPages.isNotEmpty()) {
            diagnostics.add(
                "OCR text used on page(s) ${ocrPages.joinToString(", ")}; " +
                    "$lowConfidence line(s) are below ${(OCR_CONFIDENCE_THRESHOLD * 100).toInt()}% confidence. " +
                    "Check names, employers and dates in review.",
            )
        }
        val withEvidence = attachProvenance(repaired, content)
        return GoldParseResult(
            profile = withEvidence.copy(
                diagnostics = diagnostics,
                ocrPages = ocrPages,
                ocrLowConfidenceLines = lowConfidence,
            ),
            confidence = finalAudit.confidence,
            gaps = finalAudit.gaps,
            diagnostics = diagnostics,
        )
    }

    /**
     * Records where each extracted field came from: the page of the source
     * line, the active section, the parser pass and whether the value was
     * printed in the file or derived from it.
     */
    private fun attachProvenance(profile: StructuredCvProfile, raw: List<StyledLine>): StructuredCvProfile {
        val sections = sectionByIndex(raw)
        val entries = mutableListOf<FieldProvenance>()

        fun add(field: String, value: String?, pass: String, origin: FieldOrigin = FieldOrigin.EXPLICIT) {
            if (value.isNullOrBlank()) return
            val needle = value.trim().take(48)
            val index = raw.indexOfFirst { it.text.contains(needle, ignoreCase = true) }
            val page = raw.getOrNull(index)?.page
            entries += FieldProvenance(
                field = field,
                page = page,
                section = sections.getOrNull(index)?.let { it.name.lowercase() }.orEmpty(),
                pass = pass,
                origin = if (page == null) FieldOrigin.INFERRED else origin,
            )
        }

        add("fullName", profile.fullName, "patterns")
        add("headline", profile.headline, "layout", FieldOrigin.INFERRED)
        add("contactEmail", profile.contactEmail, "patterns")
        add("phone", profile.phone, "patterns")
        add("location", profile.location, "patterns")
        add("linkedinUrl", profile.linkedinUrl, "patterns")
        add("githubUrl", profile.githubUrl, "patterns")
        add("summary", profile.summary.split(Regex("""\s+""")).take(5).joinToString(" "), "layout")
        profile.skills.firstOrNull()?.let { add("skills", it, "layout") }
        profile.experiences.forEachIndexed { index, entry ->
            add("experiences[$index]", entry.title.ifBlank { entry.employer }, "layout")
        }
        profile.education.forEachIndexed { index, entry ->
            add("education[$index]", entry.institution, "layout")
        }
        profile.certifications.firstOrNull()?.let { add("certifications", it, "layout") }
        profile.achievements.firstOrNull()?.let { add("achievements", it, "layout") }
        profile.projects.firstOrNull()?.let { add("projects", it, "layout") }
        profile.languages.firstOrNull()?.let { add("languages", it, "layout") }
        profile.memberships.firstOrNull()?.let { add("memberships", it, "layout") }
        profile.publications.firstOrNull()?.let { add("publications", it, "layout") }
        profile.teaching.firstOrNull()?.let { add("teaching", it, "layout") }
        profile.research.firstOrNull()?.let { add("research", it, "layout") }
        profile.funding.firstOrNull()?.let { add("funding", it, "layout") }
        return profile.copy(provenance = entries)
    }

    private fun sectionByIndex(raw: List<StyledLine>): List<Section> {
        var current = Section.NONE
        return raw.map { line ->
            detectSectionWide(line.text.trim())?.let { current = it }
            current
        }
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
        val awards = mutableListOf<String>()
        val projects = mutableListOf<String>()
        val languages = mutableListOf<String>()
        val memberships = mutableListOf<String>()
        val publications = mutableListOf<String>()
        val teaching = mutableListOf<String>()
        val research = mutableListOf<String>()
        val funding = mutableListOf<String>()

        val bodyFontSize = lines.map { it.fontSize }.filter { it > 0f }.sorted()
            .let { sizes -> if (sizes.isEmpty()) 11f else sizes[sizes.size / 2] }

        var section = Section.NONE
        var currentIndex = -1
        var awaitingCompany = false

        for ((index, styled) in lines.withIndex()) {
            val text = styled.text.trim()
            if (text.isEmpty()) continue
            val detected = detectSection(text, styled, bodyFontSize, section)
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
                Section.CERTIFICATIONS -> certifications.addAll(splitCertItems(text))
                Section.ACHIEVEMENTS -> achievements.addAll(splitCertItems(text))
                Section.AWARDS -> awards.addAll(splitCertItems(text))
                Section.PROJECTS -> projects.add(cleanInline(text))
                Section.LANGUAGES -> languages.addAll(splitListItems(text))
                Section.MEMBERSHIPS -> memberships.addAll(splitCertItems(text))
                Section.PUBLICATIONS -> publications.addAll(splitCertItems(text))
                Section.TEACHING -> teaching.addAll(splitCertItems(text))
                Section.RESEARCH -> research.addAll(splitCertItems(text))
                Section.FUNDING -> funding.addAll(splitCertItems(text))
                Section.EDUCATION -> {
                    if (text.any { it.isLetter() }) education.add(parseEducation(text))
                }
                Section.EXPERIENCE -> {
                    val bullet = bulletText(text)
                    if (bullet != null) {
                        if (currentIndex >= 0) {
                            experiences[currentIndex] = appendBullet(experiences[currentIndex], bullet)
                        } else {
                            experiences.add(ExperienceEntry(title = "", bullets = listOf(bullet)))
                            currentIndex = experiences.lastIndex
                        }
                        awaitingCompany = false
                        continue
                    }
                    val openBeforeCombined = experiences.getOrNull(currentIndex)
                    val combined = parseCombinedHeader(text, openBeforeCombined)
                    if (combined != null) {
                        if (combined.mergedIntoOpen && currentIndex >= 0) {
                            experiences[currentIndex] = combined.entry
                        } else {
                            experiences.add(combined.entry)
                            currentIndex = experiences.lastIndex
                        }
                        awaitingCompany = false
                        continue
                    }
                    val companyLine = parseCompanyLine(text)
                    if (companyLine != null) {
                        if (currentIndex >= 0) {
                            experiences[currentIndex] = mergeCompanyLine(experiences[currentIndex], companyLine)
                        } else {
                            experiences.add(
                                ExperienceEntry(
                                    title = companyLine.remainder,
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

                    // A bare "January 2024 – June 2025" row is the period of the
                    // role above it, never a new role.
                    val dates = dateOnlyRange(text)
                    if (dates != null && currentIndex >= 0) {
                        val role = experiences[currentIndex]
                        experiences[currentIndex] = role.copy(startYm = dates.first, endYm = dates.second)
                        awaitingCompany = false
                        continue
                    }

                    // "Qatar Airways · Doha": an employer row for the role that is
                    // still open (title seen, no employer or bullets yet).
                    val employerRow = splitEmployerLine(text)
                    val openRole = experiences.getOrNull(currentIndex)
                    if (openRole != null && isOpenRole(openRole) && employerRow != null &&
                        (isLocationPhrase(employerRow.second) || containsEmployerSuffix(employerRow.first))
                    ) {
                        experiences[currentIndex] = openRole.copy(employer = stripEmployerLocation(employerRow.first))
                        awaitingCompany = false
                        continue
                    }

                    // The same employer row repeated after a title that already
                    // carries the employer: keep no duplicate, wait for the date.
                    if (openRole != null && openRole.employer.isNotBlank() && openRole.bullets.isEmpty() &&
                        employerRow != null && sameEmployer(openRole.employer, employerRow.first)
                    ) {
                        awaitingCompany = false
                        continue
                    }

                    // A "Category: item1, item2" line is a stray skills row,
                    // never a job title; and a full sentence is prose.
                    if (isCategorizedList(text)) {
                        awaitingCompany = false
                        continue
                    }

                    val nextText = nextContent(lines, index)?.text?.trim()
                    val nextIsCompany = nextText != null &&
                        (parseCompanyLine(nextText) != null ||
                            parseCombinedHeader(nextText, null) != null ||
                            dateOnlyRange(nextText) != null ||
                            splitEmployerLine(nextText)?.let {
                                isLocationPhrase(it.second) || containsEmployerSuffix(it.first)
                            } == true)
                    // "Role · Employer, City" is a title row even when it is long.
                    val titleWithEmployer = employerRow != null &&
                        (isLocationPhrase(employerRow.second) || containsEmployerSuffix(employerRow.first))
                    val looksLikeTitle = (text.length <= 80 || titleWithEmployer) &&
                        !text.endsWith(".") &&
                        !text.first().isLowerCase() &&
                        !isProseLine(text) &&
                        text.split(Regex("""\s+""")).size in 2..(if (titleWithEmployer) 20 else 10) &&
                        (nextIsCompany ||
                            (styled.isBold && openRole != null &&
                                (openRole.bullets.isNotEmpty() || openRole.employer.isNotBlank())))

                    if (currentIndex < 0) {
                        experiences.add(ExperienceEntry(title = text))
                        currentIndex = experiences.lastIndex
                        awaitingCompany = true
                    } else if (looksLikeTitle) {
                        val entry = if (titleWithEmployer && employerRow != null) {
                            ExperienceEntry(
                                title = employerRow.first.trim(),
                                employer = stripEmployerLocation(employerRow.second),
                            )
                        } else {
                            ExperienceEntry(title = text)
                        }
                        experiences.add(entry)
                        currentIndex = experiences.lastIndex
                        awaitingCompany = entry.employer.isBlank()
                    } else if (awaitingCompany && openRole != null && openRole.employer.isBlank() && !isProseLine(text)) {
                        experiences[currentIndex] = openRole.copy(employer = stripEmployerLocation(text))
                        awaitingCompany = false
                    } else if (openRole != null && openRole.title.isBlank()) {
                        experiences[currentIndex] = openRole.copy(title = cleanInline(text))
                    } else if (openRole != null) {
                        // Prose after a role header is a bullet even when PDFBox
                        // dropped the glyph. Never discard and never reset title.
                        experiences[currentIndex] = appendBullet(openRole, text)
                    }
                }
                Section.OTHER -> { }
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
            headline = extractHeadline(header, name),
            summary = summaryLines.joinToString(" ").trim(),
            experiences = dedupeExperiences(experiences),
            education = education,
            certifications = certifications,
            achievements = achievements + awards,
            projects = projects,
            skills = skills.distinct(),
            bullets = experiences.flatMap { it.bullets },
            languages = languages.distinct(),
            memberships = memberships.distinct(),
            publications = publications.distinct(),
            teaching = teaching.distinct(),
            research = research.distinct(),
            funding = funding.distinct(),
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
            headline = extractHeadline(header, extractName(header)),
            contactEmail = email,
            phone = phone,
            location = location,
            linkedinUrl = linkedin,
            githubUrl = github,
        )
    }

    private fun merge(layout: StructuredCvProfile, patterns: StructuredCvProfile): StructuredCvProfile {
        val experiences = dedupeExperiences(layout.experiences)
        return layout.copy(
            fullName = layout.fullName.ifBlank { patterns.fullName },
            headline = layout.headline.ifBlank { patterns.headline },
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
            val awardLines = extractSection(raw, Section.AWARDS)
            result = result.copy(
                certifications = certLines.filter { !AWARD_WORDS.containsMatchIn(it) },
                achievements = achievementLines.filter { !CERT_WORDS.containsMatchIn(it) } +
                    awardLines +
                    certLines.filter { AWARD_WORDS.containsMatchIn(it) },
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
        val range = DATE_RANGE.find(text)
        val singleYear = if (range == null) SINGLE_YEAR_PAREN.find(text) else null
        val dateMatch = range ?: singleYear ?: return null

        // Ignore trailing notes after the closing paren like "- One year Extraordinary Leave"
        val beforeDate = text.substring(0, dateMatch.range.first)
            .trim(' ', ',', '|', '-', '–', '—', '(')

        val (start, end) = if (range != null) splitDateRange(range.value) else (singleYear!!.groupValues[1] to singleYear.groupValues[1])

        val commaParts = beforeDate.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val firstPart = commaParts.firstOrNull().orEmpty()
        val looksLikeTitle = commaParts.size >= 2 &&
            (ROLE_WORD.containsMatchIn(firstPart) ||
                firstPart.contains('(') || firstPart.contains('–') || firstPart.contains('-'))
        val (title, employer) = if (looksLikeTitle) {
            firstPart to stripEmployerLocation(commaParts.drop(1).joinToString(", "))
        } else {
            "" to stripEmployerLocation(beforeDate)
        }

        return CompanyLine(
            employer = employer,
            start = start,
            end = end,
            remainder = title,
        )
    }

    private data class CombinedHeaderResult(
        val entry: ExperienceEntry,
        val mergedIntoOpen: Boolean,
    )

    private fun parseCombinedHeader(
        text: String,
        openRole: ExperienceEntry?,
    ): CombinedHeaderResult? {
        if (!text.contains('|')) return null
        val parts = text.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 3) return null
        val dateIndex = parts.indexOfFirst { DATE_RANGE.containsMatchIn(it) }
        if (dateIndex < 2) return null
        val (start, end) = splitDateRange(parts[dateIndex])

        val first = parts.first()
        val middle = parts.subList(1, dateIndex).joinToString(", ").trim()
        val middleIsLocation = isLocationPhrase(middle)
        val firstLooksLikeCompany =
            (openRole != null && isOpenRole(openRole) && middleIsLocation) ||
                containsEmployerSuffix(first) ||
                (middleIsLocation && !ROLE_WORD.containsMatchIn(first))

        if (firstLooksLikeCompany) {
            val employer = stripEmployerLocation(first)
            return if (openRole != null && isOpenRole(openRole)) {
                CombinedHeaderResult(
                    entry = openRole.copy(
                        employer = employer,
                        startYm = start,
                        endYm = end,
                    ),
                    mergedIntoOpen = true,
                )
            } else {
                CombinedHeaderResult(
                    entry = ExperienceEntry(
                        title = "",
                        employer = employer,
                        startYm = start,
                        endYm = end,
                    ),
                    mergedIntoOpen = false,
                )
            }
        }

        return CombinedHeaderResult(
            entry = ExperienceEntry(
                employer = stripEmployerLocation(middle),
                title = first,
                startYm = start,
                endYm = end,
            ),
            mergedIntoOpen = false,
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
        // Table rows like "Languages | Python, SQL, R" have a category cell,
        // not a skill called "Languages". A plain "SQL | Python" row stays.
        val pipe = body.indexOf('|')
        if (pipe in 1..40) {
            val head = body.substring(0, pipe).trim()
            val tail = body.substring(pipe + 1).trim()
            if (head.isNotEmpty() && !head.contains(',') && tail.contains(',') &&
                head.split(Regex("""\s+""")).size <= 4
            ) {
                body = tail
            }
        }
        return body.split(',', ';', '|', '•')
            .map { it.replace(Regex("""\s+"""), " ").trim() }
            .map { it.trim(',', '.', '-', '–', '—', '*', ' ') }
            .filter { it.isNotEmpty() && it.any { ch -> ch.isLetter() } }
            .filterNot { looksLikeProseToken(it) }
            // Keep the CV's own casing; only fix the well-known tech labels.
            .map { canonicalSkill(it) }
            .distinctBy { it.lowercase() }
    }

    private val CANONICAL_SKILLS = mapOf(
        "sql" to "SQL", "power bi" to "Power BI", "etl" to "ETL", "elt" to "ELT",
        "etl/elt" to "ETL/ELT", "ssis" to "SSIS", "ssrs" to "SSRS", "ci/cd" to "CI/CD",
        "aws" to "AWS", "gcp" to "GCP", "gcp bigquery" to "GCP BigQuery", "bigquery" to "BigQuery",
        "apache nifi" to "Apache NiFi", "nifi" to "Apache NiFi", "azure" to "Azure",
        "apache airflow" to "Apache Airflow", "airflow" to "Apache Airflow", "python" to "Python",
        "tableau" to "Tableau", "spark" to "Spark", "excel" to "Excel", "postgresql" to "PostgreSQL",
        "snowflake" to "Snowflake", "scala" to "Scala", "java" to "Java", "git" to "Git",
        "github" to "GitHub", "kafka" to "Kafka", "looker" to "Looker", "databricks" to "Databricks",
        "mysql" to "MySQL", "nosql" to "NoSQL", "javascript" to "JavaScript",
        "typescript" to "TypeScript", "kotlin" to "Kotlin", "docker" to "Docker",
        "kubernetes" to "Kubernetes", "terraform" to "Terraform", "pmp" to "PMP",
    )

    private fun canonicalSkill(raw: String): String {
        val collapsed = raw.replace(Regex("""\s+"""), " ").trim()
        return CANONICAL_SKILLS[collapsed.lowercase()] ?: collapsed
    }

    private fun looksLikeProseToken(token: String): Boolean {
        if (token.length > 40 || token.contains('@')) return true
        if (token.count { it == '(' } != token.count { it == ')' }) return true
        val words = token.split(' ').filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > 5) return true
        if (words.first().lowercase() in SKILL_PROSE_STARTERS) return true
        if (token.count { it == '.' } > 1) return true
        return false
    }

    private fun bulletText(text: String): String? {
        if (!BULLET_PREFIX.containsMatchIn(text)) return null
        return cleanInline(text).ifBlank { null }
    }

    /** Appends [text] as a new bullet, or continues the last one on a wrap. */
    private fun appendBullet(entry: ExperienceEntry, text: String): ExperienceEntry {
        val cleaned = cleanInline(text)
        if (cleaned.isEmpty()) return entry
        val bullets = entry.bullets.toMutableList()
        val last = bullets.lastOrNull()
        if (last != null && continuesLastBullet(cleaned)) {
            bullets[bullets.lastIndex] = "$last $cleaned".trim()
        } else {
            bullets.add(cleaned)
        }
        return entry.copy(bullets = bullets)
    }

    private fun continuesLastBullet(text: String): Boolean {
        val first = text.firstOrNull() ?: return false
        if (first.isLowerCase()) return true
        if (first == ',' || first == ';' || first == ')') return true
        val word = text.takeWhile { it.isLetter() }.lowercase()
        return word in setOf(
            "and", "or", "with", "while", "across", "to", "for", "including", "using",
            "of", "in", "that", "which", "plus", "delivering",
        )
    }

    private fun mergeCompanyLine(entry: ExperienceEntry, line: CompanyLine): ExperienceEntry = entry.copy(
        employer = if (entry.employer.isBlank()) line.employer else entry.employer,
        startYm = if (entry.startYm.isBlank()) line.start else entry.startYm,
        endYm = if (entry.endYm.isBlank()) line.end else entry.endYm,
        title = if (entry.title.isBlank()) line.remainder else entry.title,
    )

    private fun isOpenRole(entry: ExperienceEntry): Boolean =
        entry.title.isNotBlank() && entry.employer.isBlank() && entry.bullets.isEmpty()

    /** A full sentence, not a role title or an employer. */
    private fun isProseLine(text: String): Boolean {
        val words = text.trim().split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (text.trim().endsWith('.')) return true
        if (words.size > 14) return true
        return words.firstOrNull()?.lowercase() in SKILL_PROSE_STARTERS
    }

    /** "Qatar Airways · Doha" -> ("Qatar Airways", "Doha"). */
    private fun splitEmployerLine(text: String): Pair<String, String>? {
        for (separator in listOf(" · ", " • ", " | ")) {
            val at = text.indexOf(separator)
            if (at > 0) {
                val head = text.substring(0, at).trim()
                val tail = text.substring(at + separator.length).trim()
                if (head.isNotEmpty() && tail.isNotEmpty()) return head to tail
            }
        }
        val parts = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size in 2..3) {
            val head = parts.first()
            val tail = parts.drop(1).joinToString(", ")
            if (containsEmployerSuffix(head) && isLocationPhrase(tail)) return head to tail
        }
        return null
    }

    private fun containsEmployerSuffix(text: String): Boolean = EMPLOYER_SUFFIX.containsMatchIn(text)

    private fun isLocationPhrase(text: String): Boolean {
        val value = text.trim().trim(',', ';', '/', '-')
        if (value.isEmpty() || value.length > 60) return false
        if (value.count { it == ',' } >= 3) return false
        if (SKILL_WORDS.containsMatchIn(value)) return false
        if (LOCATION_WORDS.containsMatchIn(value)) return true
        return CITY_COUNTRY.matches(value)
    }

    private fun sameEmployer(a: String, b: String): Boolean {
        val left = normalizedKey(a)
        val right = normalizedKey(b)
        return left.isNotEmpty() && (left == right || left.contains(right) || right.contains(left))
    }

    private fun normalizedKey(text: String): String =
        text.lowercase().replace(Regex("""[^a-z0-9]"""), "")

    /** A line that is only a date range, e.g. "January 2024 – June 2025". */
    private fun dateOnlyRange(text: String): Pair<String, String>? {
        val range = DATE_RANGE.find(text) ?: return null
        val leftover = text.removeRange(range.range).replace(Regex("""[\s|,()\-–—]"""), "")
        if (leftover.length > 3) return null
        return splitDateRange(range.value)
    }

    /** Languages stay separate items, for example "English, Arabic". */
    private fun splitListItems(text: String): List<String> = cleanInline(text)
        .split(',', ';', '•', '|')
        .map { it.trim().trim('-', '–', '—', '*', '·') }
        .filter { item -> item.any { ch -> ch.isLetter() } }
        .filterNot { item -> item.lowercase().matches(Regex("""(?:native|fluent|proficient|basic|advanced|intermediate|working knowledge|c1|c2|b1|b2|a1|a2)""")) }
        .distinct()

    /** One certification per item, never one mashed "a • b" string. */
    private fun splitCertItems(text: String): List<String> = cleanInline(text)
        .split('•', '|', ';')
        .map { it.trim().trim('-', '–', '—', '*', '·') }
        .filter { it.any { ch -> ch.isLetter() } }
        .filterNot { it.equals("honors & awards", true) || it.equals("honors and awards", true) }
        .distinct()

    private fun dedupeExperiences(entries: List<ExperienceEntry>): List<ExperienceEntry> {
        val out = mutableListOf<ExperienceEntry>()
        for (entry in entries) {
            if (entry.title.isBlank() && entry.employer.isBlank() && entry.bullets.isEmpty()) continue
            val employer = normalizedKey(entry.employer)
            val role = normalizedKey(entry.title)
            val start = entry.startYm.trim().lowercase()
            val end = entry.endYm.trim().lowercase()

            val duplicate = out.indexOfFirst { existing ->
                val sameEmployer = employer.isNotEmpty() && normalizedKey(existing.employer) == employer
                val sameRole = role.isNotEmpty() && normalizedKey(existing.title) == role
                val sameDates = existing.startYm.trim().lowercase() == start &&
                    existing.endYm.trim().lowercase() == end
                val looseDates = sameDates || existing.dateRange.isBlank() || entry.dateRange.isBlank()
                (sameEmployer && (sameDates || looseDates)) || (sameRole && sameDates)
            }
            val echo = out.indexOfFirst { existing ->
                normalizedKey(existing.employer).isNotEmpty() &&
                    normalizedKey(existing.employer) == role &&
                    existing.startYm.trim().lowercase() == start
            }
            when {
                duplicate >= 0 -> out[duplicate] = unionExperience(out[duplicate], entry)
                echo >= 0 && employer.isBlank() -> out[echo] = unionExperience(out[echo], entry.copy(title = out[echo].title))
                else -> out.add(entry)
            }
        }
        return out.sortedByDescending { entry ->
            val end = entry.endYm.lowercase()
            when {
                end in setOf("present", "current", "now", "ongoing", "heute", "actualidad", "actuel", "maintenant") -> 999999
                else -> Regex("""(19|20)\d{2}""").find(end)?.value?.toIntOrNull() ?: 0
            }
        }
    }

    private fun unionExperience(base: ExperienceEntry, extra: ExperienceEntry): ExperienceEntry {
        val bullets = mutableListOf<String>()
        (base.bullets + extra.bullets).forEach { bullet ->
            val cleaned = bullet.trim()
            if (cleaned.isNotEmpty() && bullets.none { normalizedKey(it) == normalizedKey(cleaned) }) bullets.add(cleaned)
        }
        return base.copy(
            employer = base.employer.ifBlank { extra.employer },
            title = base.title.ifBlank { extra.title },
            startYm = base.startYm.ifBlank { extra.startYm },
            endYm = base.endYm.ifBlank { extra.endYm },
            bullets = bullets,
        )
    }

    private fun extractHeadline(header: List<StyledLine>, name: String): String {
        val chosen = header.firstOrNull { line ->
            val text = line.text.trim()
            text.isNotEmpty() &&
                !text.equals(name, true) &&
                !EMAIL.containsMatchIn(text) &&
                !PHONE.containsMatchIn(text) &&
                !URL.containsMatchIn(text) &&
                text.none { it.isDigit() } &&
                extractLocation(text) == null &&
                detectSection(text, line) == null &&
                text.length <= 80 &&
                text.split(Regex("""\s+""")).size in 2..8
        }
        return chosen?.text?.trim().orEmpty()
    }

    private fun cleanInline(text: String): String {
        var value = text.trim()
        while (BULLET_PREFIX.containsMatchIn(value)) {
            value = value.replaceFirst(BULLET_PREFIX, "").trim()
        }
        return value.replace(Regex("""\s+"""), " ").trim()
    }

    private val NAME_PREFIXES = Regex("""^(?:Dr|Prof|Mr|Ms|Mrs|Engr)\.?\s+""", RegexOption.IGNORE_CASE)
    private val CREDENTIAL_SUFFIX = Regex("""(?:,\s*(?:PhD|Ph\.D|MD|FHEA|MSc|MPhil|BSc|MBBS|PE|PMP|MBA|CPA|CFA)(?:\s*\([^)]*\))?)+$""", RegexOption.IGNORE_CASE)

    private fun cleanPersonName(text: String): String =
        NAME_PREFIXES.replace(CREDENTIAL_SUFFIX.replace(text.trim(), "").trim().trim(','), "").trim()

    private fun extractName(header: List<StyledLine>): String {
        val scope = header.filter { it.page <= 1 }.ifEmpty { header }
        val chosen = scope.take(6).firstOrNull { line ->
            val text = line.text.trim()
            text.isNotEmpty() && !EMAIL.containsMatchIn(text) && !PHONE.containsMatchIn(text) &&
                !URL.containsMatchIn(text) && !text.contains('@') && text.none { it.isDigit() } &&
                detectSection(text, line) == null && plausibleName(cleanPersonName(text))
        }
        return chosen?.text?.trim()?.let { CREDENTIAL_SUFFIX.replace(it, "").trim().trim(',') }.orEmpty()
    }

    private fun plausibleName(text: String): Boolean {
        val words = text.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (words.size !in 2..5) return false
        if (words.any { word -> word.any { it.isDigit() } }) return false
        return words.all { word -> word.all { it.isLetter() || it == '-' || it == '\'' || it == '.' } }
    }

    private fun extractLocation(text: String): String? {
        if (CREDENTIAL_SUFFIX.containsMatchIn(text) || NAME_PREFIXES.containsMatchIn(text)) return null
        val parts = text.split('|', '•', '·').map { it.trim() }.filter { it.isNotEmpty() }
        for (part in parts) {
            if (EMAIL.containsMatchIn(part) || URL.containsMatchIn(part) || PHONE.containsMatchIn(part)) continue
            val cleaned = part.replace(Regex("""\([^)]*available[^)]*\)""", RegexOption.IGNORE_CASE), "").trim()
            if (cleaned.count { it.isLetter() } < 3 || cleaned.length > 60) continue
            if (cleaned.any { it.isDigit() } && !cleaned.contains(',')) continue
            if (cleaned.count { it == ',' } >= 3 || SKILL_WORDS.containsMatchIn(cleaned)) continue
            if (isLocationPhrase(cleaned)) return cleaned.trim(' ', ',', ';', '/')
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
    private fun detectSection(
        text: String,
        line: StyledLine,
        bodyFontSize: Float = 11f,
        currentSection: Section = Section.NONE,
    ): Section? {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return null
        sectionAlias(normalized)?.let { return it }

        val words = normalized.split(' ').filter { it.isNotBlank() }
        val looksLikeHeading = (line.isBold || line.fontSize >= bodyFontSize * 1.15f) &&
            words.size in 1..6 &&
            !text.trim().endsWith('.') &&
            !DATE_RANGE.containsMatchIn(text) &&
            !EMAIL.containsMatchIn(text) &&
            !PHONE.containsMatchIn(text)
        return if (looksLikeHeading && currentSection == Section.SKILLS) Section.OTHER else null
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
        Regex("""^(?:professional |work |employment |career |relevant |academic |research |teaching |clinical )?(?:experience|history)$""") to Section.EXPERIENCE,
        Regex("""^(?:experience summary|professional background|roles|employment)$""") to Section.EXPERIENCE,
        Regex("""^education(?: (?:and training|background|qualifications))?$""") to Section.EDUCATION,
        Regex("""^(?:academic background|academic qualifications|qualifications|educational background)$""") to Section.EDUCATION,
        Regex(
            """^(?:certifications?|licenses?|safety trainings?|professional(?: & academic)? development).*$""",
        ) to Section.CERTIFICATIONS,
        Regex(
            """^.*?\btrainings?\b$""",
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
        Regex(
            """^(?:awards?|honors?|honours?)(?: and | )?(?:awards?|honors?|honours?)?$""",
        ) to Section.AWARDS,
        Regex("""^(?:volunteer(?:ing| experience)?|community involvement)$""") to Section.AWARDS,
        Regex("""^(?:projects|selected projects|personal projects|portfolio)$""") to Section.PROJECTS,
        Regex("""^(?:languages?|language skills|sprachen|langues|idiomas)$""") to Section.LANGUAGES,
        Regex("""^(?:professional memberships?|memberships?|affiliations?|professional affiliations?|mitgliedschaften)$""") to Section.MEMBERSHIPS,
        Regex("""^(?:(?:q[1-4]\s+)?publications?(?:.*)?|patents?(?:.*)?|selected publications|peer-reviewed publications)$""") to Section.PUBLICATIONS,
        Regex("""^(?:teaching(?: experience| portfolio)?|courses taught|subjects taught|supervision|academic supervision)$""") to Section.TEACHING,
        Regex("""^(?:research(?: interests| areas| experience| projects)?|research focus)$""") to Section.RESEARCH,
        Regex("""^(?:funding|research grants?(?: projects)?|grants?(?: and funding)?|awards? and funding)$""") to Section.FUNDING,
        // German, French and Spanish headings. Accents are removed by normalize().
        Regex("""^(?:berufserfahrung|beruflicher werdegang|arbeitserfahrung|praxis)$""") to Section.EXPERIENCE,
        Regex("""^(?:ausbildung|bildung|schulbildung|studium)$""") to Section.EDUCATION,
        Regex("""^(?:kenntnisse|fahigkeiten|kompetenzen|fertigkeiten)$""") to Section.SKILLS,
        Regex("""^(?:zusammenfassung|berufsprofil|profil|uber mich)$""") to Section.SUMMARY,
        Regex("""^(?:zertifikate|zertifizierungen|weiterbildung|kurse)$""") to Section.CERTIFICATIONS,
        Regex("""^(?:erfolge|auszeichnungen|leistungen)$""") to Section.ACHIEVEMENTS,
        Regex("""^(?:experience professionnelle|parcours professionnel|emplois)$""") to Section.EXPERIENCE,
        Regex("""^(?:formation|education|diplomes|etudes)$""") to Section.EDUCATION,
        Regex("""^(?:competences|aptitudes|savoir faire)$""") to Section.SKILLS,
        Regex("""^(?:resume|profil professionnel|a propos)$""") to Section.SUMMARY,
        Regex("""^(?:certifications|formations complementaires)$""") to Section.CERTIFICATIONS,
        Regex("""^(?:experiencia profesional|experiencia laboral|trayectoria)$""") to Section.EXPERIENCE,
        Regex("""^(?:formacion academica|formacion|educacion|estudios)$""") to Section.EDUCATION,
        Regex("""^(?:habilidades|competencias|aptitudes|conocimientos)$""") to Section.SKILLS,
        Regex("""^(?:resumen|perfil profesional|perfil|sobre mi)$""") to Section.SUMMARY,
        Regex("""^(?:certificaciones|certificados)$""") to Section.CERTIFICATIONS,
        Regex("""^(?:logros|reconocimientos)$""") to Section.ACHIEVEMENTS,
        Regex("""^(?:research impact|references|referees)$""") to Section.OTHER,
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
