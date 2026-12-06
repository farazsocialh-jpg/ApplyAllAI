package com.jobradar.app.data

/**
 * Deterministic, local pasted-text parser. It is deliberately conservative:
 * bullets are only taken from an Experience section, and header/contact/LinkedIn
 * lines are never copied into bullets. Anything it cannot see becomes a
 * diagnostic so the Structured Review step can ask the user to confirm it.
 */
interface OcrEngine {
    fun extractText(bytes: ByteArray): String
}

object CvTextParser {

    /** True when selectable text density is below 50 chars/page (scanned/image PDF). */
    fun lowTextDensity(text: String, pageCount: Int): Boolean {
        if (pageCount <= 0) return text.length < 50
        return (text.length.toDouble() / pageCount) < 50.0
    }

    private val EMAIL = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
    private val PHONE = Regex("""(?:\+?\d[\d\s().\-]{6,}\d)""")
    private val LINKEDIN = Regex(
        """https?://(?:[a-z]{2,3}\.)?linkedin\.com/in/[A-Za-z0-9._%\-/]+""",
        RegexOption.IGNORE_CASE,
    )
    private val DATE = Regex("""(?:19|20)\d{2}\s*[/\-]\s*(?:0?[1-9]|1[0-2])""")
    private val BULLET = Regex("""^\s*(?:[-•*–—]|\d+[.)])\s+""")
    private val ROLE_WORD = Regex(
        """\b(engineer|developer|manager|lead|architect|designer|analyst|intern|consultant|director|scientist|administrator|officer)\b""",
        RegexOption.IGNORE_CASE,
    )

    private enum class Section { NONE, EXPERIENCE, EDUCATION, SKILLS, CERTIFICATIONS, PROJECTS, SUMMARY, CONTACT }

    fun parse(text: String): StructuredCvProfile {
        val lines = text.lines().map { it.trim() }.filter { it.isNotBlank() }
        val diagnostics = mutableListOf<String>()
        if (lines.isEmpty()) {
            return StructuredCvProfile(
                diagnostics = listOf("No CV text was provided. Paste text or build the profile manually."),
            )
        }

        val fullName = firstLineName(lines, diagnostics)
        val contactEmail = EMAIL.find(text)?.value.orEmpty()
        val linkedinUrl = LINKEDIN.find(text)?.value.orEmpty()
        val phone = PHONE.findAll(text)
            .map { it.value.trim() }
            .firstOrNull { candidate -> !EMAIL.containsMatchIn(candidate) }
            .orEmpty()
        val location = extractLocation(lines)

        var section = Section.NONE
        var currentRole: ExperienceEntry? = null
        val experiences = mutableListOf<ExperienceEntry>()
        val education = mutableListOf<EducationEntry>()
        val certifications = mutableListOf<String>()
        val projects = mutableListOf<String>()
        val skills = mutableListOf<String>()
        val summaryLines = mutableListOf<String>()
        var headerCount = 0

        lines.forEach { line ->
            val detected = sectionOf(line)
            if (detected != null) {
                headerCount += 1
                section = detected
                if (detected != Section.EXPERIENCE) currentRole = null
                return@forEach
            }
            if (isContactLine(line)) return@forEach

            when (section) {
                Section.EXPERIENCE -> {
                    if (BULLET.containsMatchIn(line)) {
                        val bullet = BULLET.replace(line, "").trim()
                        if (currentRole != null && bullet.isNotBlank()) {
                            val index = experiences.indexOf(currentRole)
                            val role = currentRole!!
                            currentRole = role.copy(bullets = role.bullets + bullet)
                            if (index >= 0) experiences[index] = currentRole!!
                        } else {
                            diagnostics.add("A bullet before the first role header was ignored.")
                        }
                    } else if (looksLikeRoleHeader(line)) {
                        val dates = DATE.findAll(line)
                            .map { it.value.replace(Regex("""\s*[/\\-]\s*"""), "-") }
                            .toList()
                        val (employer, title) = splitRole(line)
                        val role = ExperienceEntry(
                            employer = employer,
                            title = title,
                            startYm = dates.getOrNull(0).orEmpty(),
                            endYm = dates.getOrNull(1).orEmpty(),
                        )
                        experiences.add(role)
                        currentRole = role
                    }
                }

                Section.EDUCATION -> {
                    val dates = DATE.findAll(line)
                        .map { it.value.replace(Regex("""\s*[/\\-]\s*"""), "-") }
                        .toList()
                    val cleaned = DATE.replace(line, "").trim(' ', ',', '-', '–', '—', '|')
                    val parts = cleaned.split(Regex("""\s+(?:[-–—|,]\s+|\bat\b\s+)"""), limit = 2)
                    education.add(
                        EducationEntry(
                            institution = parts.getOrNull(0).orEmpty().trim(),
                            credential = parts.getOrNull(1).orEmpty().trim(),
                            startYm = dates.getOrNull(0).orEmpty(),
                            endYm = dates.getOrNull(1).orEmpty(),
                        ),
                    )
                }

                Section.SKILLS -> line
                    .split(Regex("""[,;|/•\-]"""))
                    .map { it.trim().lowercase() }
                    .filter { it.isNotBlank() && it.length <= 40 && !it.contains('@') }
                    .forEach { skill -> if (skill !in skills) skills.add(skill) }

                Section.CERTIFICATIONS -> certifications.add(line)
                Section.PROJECTS -> projects.add(line)
                Section.SUMMARY -> summaryLines.add(line)
                Section.CONTACT, Section.NONE -> Unit
            }
        }

        if (headerCount == 0) {
            diagnostics.add("No section headers were detected. Add Experience / Education / Skills headings or build the profile manually.")
        }
        val bullets = experiences.flatMap { it.bullets }
        if (bullets.isEmpty()) {
            diagnostics.add("No bullets were found inside an Experience section; header and contact lines were not copied into bullets.")
        }
        if (experiences.none { it.startYm.isNotBlank() }) {
            diagnostics.add("No YYYY-MM dates were found; add dates in review for recency scoring.")
        }
        if (contactEmail.isEmpty()) diagnostics.add("No email address was detected; confirm it in review.")
        if (fullName.isEmpty()) diagnostics.add("No name was detected on the first line; add it in review.")
        diagnostics.add(
            if (headerCount == 0) "Local parser found no usable structure."
            else "Local parser found $headerCount section header(s), ${experiences.size} role(s) and ${bullets.size} bullet(s).",
        )

        return StructuredCvProfile(
            fullName = fullName,
            contactEmail = contactEmail,
            phone = phone,
            location = location,
            linkedinUrl = linkedinUrl,
            summary = summaryLines.joinToString(" ").trim(),
            experiences = experiences,
            education = education,
            certifications = certifications,
            projects = projects,
            skills = skills,
            bullets = bullets,
            diagnostics = diagnostics,
        )
    }

    private fun firstLineName(lines: List<String>, diagnostics: MutableList<String>): String {
        val first = lines.firstOrNull() ?: return ""
        if (sectionOf(first) != null || isContactLine(first)) return ""
        val words = first.split(Regex("""\s+""")).filter { it.isNotBlank() }
        val plausible = words.size in 2..5 && words.all { word ->
            word.all { char -> char.isLetter() || char == '-' || char == '\'' || char == '.' }
        }
        if (!plausible) diagnostics.add("The first line does not look like a name; add your name in review.")
        return if (plausible) first else ""
    }

    private fun extractLocation(lines: List<String>): String {
        val explicit = lines.firstOrNull { line ->
            line.contains(Regex("""\b(location|based in|city|located in)\b""", RegexOption.IGNORE_CASE))
        }
        if (explicit != null) {
            val value = explicit.substringAfter(':').trim().ifBlank { explicit }
            if (value.length <= 80) return value
        }
        return ""
    }

    private fun sectionOf(line: String): Section? {
        val normalised = line.trim().trimEnd(':').lowercase()
        if (normalised.length > 48) return null
        return when {
            normalised.contains("experience") || normalised.contains("employment") ||
                normalised.contains("work history") || normalised == "roles" -> Section.EXPERIENCE
            normalised.contains("education") || normalised.contains("academic") -> Section.EDUCATION
            normalised.contains("skill") -> Section.SKILLS
            normalised.contains("certification") || normalised.contains("certificates") ||
                normalised.contains("licen") -> Section.CERTIFICATIONS
            normalised.contains("project") -> Section.PROJECTS
            normalised.contains("summary") || normalised.contains("objective") ||
                normalised == "profile" -> Section.SUMMARY
            normalised.contains("contact") || normalised.contains("details") -> Section.CONTACT
            else -> null
        }
    }

    private fun isContactLine(line: String): Boolean =
        EMAIL.containsMatchIn(line) || LINKEDIN.containsMatchIn(line) ||
            line.contains(Regex("""\b(location|based in|phone|mobile|email|linkedin)\b""", RegexOption.IGNORE_CASE))

    private fun looksLikeRoleHeader(line: String): Boolean =
        line.length <= 120 && (DATE.containsMatchIn(line) || ROLE_WORD.containsMatchIn(line))

    private fun splitRole(line: String): Pair<String, String> {
        val withoutDates = DATE.replace(line, "").trim(' ', ',', '|', '-', '–', '—')
        val separator = Regex("""\s+(?:at|@|—|–|\||,)\s+""").find(withoutDates)
        return if (separator != null) {
            val left = withoutDates.substring(0, separator.range.first).trim()
            val right = withoutDates.substring(separator.range.last + 1).trim()
            if (ROLE_WORD.containsMatchIn(left)) right to left else left to right
        } else {
            "" to withoutDates
        }
    }
}
