package com.jobradar.core.jobs

/**
 * Pure job-description structure parsing shared by the Job Deep Dive screen.
 *
 * Backend ingestion emits Markdown-ish text (`## Heading`, `• bullet`, blank
 * line paragraphs), but descriptions also arrive as plain text from older
 * postings.  This keeps headings, paragraphs and bullets instead of rendering
 * one flattened wall of text, and isolates long EEO boilerplate at the bottom.
 */
sealed interface DescriptionBlock {
    data class Heading(val text: String) : DescriptionBlock
    data class Paragraph(val text: String) : DescriptionBlock
    data class Bullet(val text: String) : DescriptionBlock
}

data class ParsedJobDescription(
    val body: List<DescriptionBlock> = emptyList(),
    /** Trailing equal-opportunity boilerplate, collapsed behind a toggle. */
    val eeo: List<DescriptionBlock>? = null,
    // Structured sections produced by JobDescriptionFormatter.
    val roleSummary: String = "",
    val responsibilities: List<String> = emptyList(),
    val requirements: List<String> = emptyList(),
    val compensation: String? = null,
    val companyInfo: List<String> = emptyList(),
    val legalAndEeo: List<String> = emptyList(),
    val additionalSections: List<NamedSection> = emptyList(),
) {
    val isEmpty: Boolean get() =
        body.isEmpty() && eeo.isNullOrEmpty() && roleSummary.isBlank() &&
            responsibilities.isEmpty() && requirements.isEmpty() && compensation == null &&
            companyInfo.isEmpty() && legalAndEeo.isEmpty() && additionalSections.isEmpty()
}

object JobDescription {

    private val markdownHeading = Regex("^#{1,6}\\s+(.+)$")
    private val bulletPrefix = Regex("^[•·\\-*–—]\\s+(.+)$")
    private val numberedBullet = Regex("^\\d{1,2}[.)]\\s+(.+)$")
    private val nestedBulletPrefix = Regex("^(?:[•·*\\-–—]\\s+){2,}")
    private val strayMarkdown = Regex("(\\*{2,}|__|~~|`)")

    private val knownHeading = Regex(
        "^(about( us| the (role|team|company|position|job))?|the role|role overview|" +
            "responsibilities|what you.?ll do|what you will do|key responsibilities|" +
            "requirements|qualifications|minimum qualifications|preferred qualifications|" +
            "nice to have|who you are|what we.?re looking for|what we look for|skills( and experience)?|" +
            "experience|benefits( and perks)?|perks|compensation|" +
            "why (join us|apply|work (with|for) us)|how to apply|about you|the team|" +
            "your impact|equal employment opportunity|equal opportunity( employer)?|" +
            "eeo( statement| notice)?|affirmative action|about( [A-Za-z]+)?|" +
            "compensation|benefits)\\s*:?$",
        RegexOption.IGNORE_CASE,
    )

    private val eeoPattern = Regex(
        "(equal (employment )?opportunity|\\beeo\\b|affirmative action|" +
            "all qualified applicants|without regard to (race|religion|sex|gender|age))",
        RegexOption.IGNORE_CASE,
    )

    fun parse(raw: String): ParsedJobDescription {
        val blocks = blockify(raw)
        if (blocks.isEmpty()) return ParsedJobDescription(emptyList())
        val threshold = maxOf(2, blocks.size / 2)
        val eeoStart = blocks.indices.firstOrNull { index ->
            index >= threshold &&
                eeoPattern.containsMatchIn(blocks[index].plainText()) &&
                blocks.drop(index).sumOf { it.plainText().length } >= 120
        } ?: return ParsedJobDescription(blocks)
        return ParsedJobDescription(
            body = blocks.subList(0, eeoStart).toList(),
            eeo = blocks.subList(eeoStart, blocks.size).toList(),
        )
    }

    fun blocks(raw: String): List<DescriptionBlock> = blockify(raw)

    private fun stripEmphasis(s: String): String =
        s.replace(Regex("""(\*{2,3}|__)([^*_]+?)\1"""), "$2")
            .replace(Regex("""^\*{1,3}|\*{1,3}$"""), "")
            .replace(strayMarkdown, "")
            .replace(Regex(" {2,}"), " ")
            .trim()

    private fun collapseBulletPrefixes(s: String): String =
        if (nestedBulletPrefix.containsMatchIn(s)) nestedBulletPrefix.replace(s, "- ").trim() else s

    private fun blockify(raw: String): List<DescriptionBlock> {
        val blocks = mutableListOf<DescriptionBlock>()
        val paragraph = StringBuilder()

        fun flush() {
            val text = paragraph.toString().trim()
            if (text.isNotEmpty()) blocks += DescriptionBlock.Paragraph(text)
            paragraph.clear()
        }

        for (rawLine in raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            var line = rawLine.replace(Regex("[\\t\\u00a0\\u200b]+"), " ")
                .replace(Regex(" {2,}"), " ")
                .trim()
            line = collapseBulletPrefixes(stripEmphasis(line))
            if (line.isEmpty()) {
                flush()
                continue
            }
            // Split inline headings such as "About Acme: We build...".
            val colonIdx = line.indexOf(':')
            if (colonIdx in 1..40) {
                val head = stripEmphasis(line.substring(0, colonIdx).trim())
                val rest = stripEmphasis(line.substring(colonIdx + 1).trim())
                if (rest.isNotEmpty() &&
                    (knownHeading.matches(head.trimEnd(':')) ||
                        (head.split(' ').size <= 4 && head.length <= 32 && !head.contains('.')))) {
                    flush()
                    blocks += DescriptionBlock.Heading(head.trimEnd(':'))
                    line = rest
                    if (line.isEmpty()) continue
                }
            }
            val mdHeading = markdownHeading.matchEntire(line)
            if (mdHeading != null) {
                flush()
                blocks += DescriptionBlock.Heading(stripEmphasis(mdHeading.groupValues[1].trim()))
                continue
            }
            val mdBullet = bulletPrefix.matchEntire(line)
            if (mdBullet != null) {
                flush()
                blocks += DescriptionBlock.Bullet(stripEmphasis(mdBullet.groupValues[1].trim()))
                continue
            }
            if (line.length <= 4 && line.first().isDigit()) continue
            val numBullet = numberedBullet.matchEntire(line)
            if (numBullet != null) {
                flush()
                blocks += DescriptionBlock.Bullet(stripEmphasis(numBullet.groupValues[1].trim()))
                continue
            }
            val headingLine = stripEmphasis(line)
            if (looksLikeHeading(headingLine)) {
                flush()
                blocks += DescriptionBlock.Heading(headingLine.trimEnd(':'))
                continue
            }
            if (paragraph.isNotEmpty()) paragraph.append(' ')
            paragraph.append(line)
        }
        flush()
        return blocks
    }

    private fun looksLikeHeading(line: String): Boolean {
        if (line.length > 72) return false
        val trimmed = line.trimEnd(':').trim()
        if (knownHeading.matches(trimmed)) return true
        // Short lines that end with a colon are almost always sub-headings in ATS text.
        if (line.trim().endsWith(':') && line.trim().length <= 60 &&
            line.trim().split(' ').size <= 8) return true
        val words = trimmed.split(' ').filter { it.isNotBlank() }
        if (words.size > 8) return false
        val letters = line.filter { it.isLetter() }
        return letters.length >= 4 && letters.all { it.isUpperCase() }
    }

    private fun DescriptionBlock.plainText(): String = when (this) {
        is DescriptionBlock.Heading -> text
        is DescriptionBlock.Paragraph -> text
        is DescriptionBlock.Bullet -> text
    }
}
