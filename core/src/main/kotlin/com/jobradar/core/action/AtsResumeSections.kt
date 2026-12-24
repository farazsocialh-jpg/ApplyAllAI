package com.jobradar.core.action

/** The real resume sections shown in the ATS Check editor and targeted by fixes. */
enum class AtsSection(val label: String) {
    SKILLS("Skills"),
    SUMMARY("Summary"),
    EXPERIENCE("Experience"),
}

/**
 * Section-aware resume text editing. The same plain text is what gets exported
 * and what the audit reads, so editing a tab edits the real CV section.
 */
object AtsResumeSections {

    private val HEADINGS: Map<AtsSection, Regex> = mapOf(
        AtsSection.SUMMARY to Regex(
            """^\s*(#{1,3}\s*)?(summary|professional\s+summary|profile|headline|about\s+me|objective)\s*:?\s*$""",
            RegexOption.IGNORE_CASE,
        ),
        AtsSection.EXPERIENCE to Regex(
            """^\s*(#{1,3}\s*)?(experience|work\s+experience|professional\s+experience|employment(\s+history)?|work\s+history|projects?)\s*:?\s*$""",
            RegexOption.IGNORE_CASE,
        ),
        AtsSection.SKILLS to Regex(
            """^\s*(#{1,3}\s*)?(skills|technical\s+skills|core\s+skills|key\s+skills|competencies|tech\s+stack)\s*:?\s*$""",
            RegexOption.IGNORE_CASE,
        ),
    )

    private val OTHER_HEADINGS: List<Regex> = listOf(
        Regex("""^\s*(#{1,3}\s*)?(education|academic\s+background|qualifications)\s*:?\s*$""", RegexOption.IGNORE_CASE),
        Regex("""^\s*(#{1,3}\s*)?(certifications?|licen[cs]es?|projects?|publications?|awards?|languages?|interests?|volunteer(ing)?)\s*:?\s*$""", RegexOption.IGNORE_CASE),
        Regex("""^\s*(#{1,3}\s*)?(contact|contact\s+information)\s*:?\s*$""", RegexOption.IGNORE_CASE),
        Regex("""^\s*(#{1,3}\s*)?(references?)\s*:?\s*$""", RegexOption.IGNORE_CASE),
    )

    private val EDUCATION = OTHER_HEADINGS.first()

    private fun isAnyHeading(line: String): Boolean {
        val trimmed = line.trim()
        return HEADINGS.values.any { it.matches(trimmed) } || OTHER_HEADINGS.any { it.matches(trimmed) }
    }

    /** True when a line is the heading for [section]. */
    fun hasHeading(text: String, section: AtsSection): Boolean =
        text.lines().any { HEADINGS.getValue(section).matches(it.trim()) }

    /** True when the resume has a standard heading with this display label. */
    fun hasStandardHeading(text: String, label: String): Boolean = when (label) {
        "Summary" -> hasHeading(text, AtsSection.SUMMARY)
        "Experience" -> hasHeading(text, AtsSection.EXPERIENCE)
        "Skills" -> hasHeading(text, AtsSection.SKILLS)
        "Education" -> text.lines().any { EDUCATION.matches(it.trim()) }
        else -> text.lines().any { it.trim().equals(label, ignoreCase = true) }
    }

    /** True when a standard education heading exists. */
    fun hasEducationHeading(text: String): Boolean =
        text.lines().any { EDUCATION.matches(it.trim()) }

    /** Body text of one section, without its heading and without the next section. */
    fun body(text: String, section: AtsSection): String {
        val lines = text.lines()
        val start = lines.indexOfFirst { HEADINGS.getValue(section).matches(it.trim()) }
        if (start < 0) return ""
        val body = mutableListOf<String>()
        for (index in start + 1 until lines.size) {
            if (isAnyHeading(lines[index])) break
            body += lines[index]
        }
        return body.joinToString("\n").trim()
    }

    /** Replace a section body while keeping every other line of the resume. */
    fun replaceBody(text: String, section: AtsSection, newBody: String): String {
        val lines = text.lines().toMutableList()
        val start = lines.indexOfFirst { HEADINGS.getValue(section).matches(it.trim()) }
        val heading = section.label
        val trimmedBody = newBody.trim()
        if (start < 0) {
            val base = text.trimEnd()
            val block = if (trimmedBody.isEmpty()) heading else "$heading\n$trimmedBody"
            return if (base.isEmpty()) block else "$base\n\n$block"
        }
        var end = start + 1
        while (end < lines.size && !isAnyHeading(lines[end])) end++
        val replacement = mutableListOf(heading)
        if (trimmedBody.isNotEmpty()) replacement += trimmedBody.lines()
        if (end < lines.size) replacement += ""
        val updated = lines.subList(0, start) + replacement + lines.subList(end, lines.size)
        return updated.joinToString("\n").trim()
    }

    /** Insert one line right after the section heading, creating the section if needed. */
    fun addLine(text: String, section: AtsSection, line: String): String {
        val headingPattern = HEADINGS.getValue(section)
        val lines = text.lines().toMutableList()
        val index = lines.indexOfFirst { headingPattern.matches(it.trim()) }
        if (index < 0) {
            val base = text.trimEnd()
            val block = "${section.label}\n$line"
            return if (base.isEmpty()) block else "$base\n\n$block"
        }
        var insertAt = index + 1
        while (insertAt < lines.size && lines[insertAt].isBlank()) insertAt++
        lines.add(insertAt, line)
        return lines.joinToString("\n").trim()
    }

    /** Append a heading at the end when it is not already present. */
    fun appendHeading(text: String, heading: String): String {
        val clean = heading.trim()
        if (clean.isEmpty()) return text
        if (text.lines().any { it.trim().equals(clean, ignoreCase = true) }) return text
        val base = text.trimEnd()
        return if (base.isEmpty()) clean else "$base\n\n$clean"
    }
}
