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
    val body: List<DescriptionBlock>,
    /** Trailing equal-opportunity boilerplate, collapsed behind a toggle. */
    val eeo: List<DescriptionBlock>? = null,
) {
    val isEmpty: Boolean get() = body.isEmpty() && eeo.isNullOrEmpty()
}

object JobDescription {

    private val markdownHeading = Regex("^#{1,6}\\s+(.+)$")
    private val bulletPrefix = Regex("^[•·\\-*–—]\\s+(.+)$")
    private val numberedBullet = Regex("^\\d{1,2}[.)]\\s+(.+)$")

    private val knownHeading = Regex(
        "^(about( us| the (role|team|company|position|job))?|the role|role overview|" +
            "responsibilities|what you.?ll do|what you will do|key responsibilities|" +
            "requirements|qualifications|minimum qualifications|preferred qualifications|" +
            "nice to have|who you are|what we.?re looking for|skills( and experience)?|" +
            "experience|benefits( and perks)?|perks|compensation|" +
            "why (join us|apply|work (with|for) us)|how to apply|about you|the team|" +
            "your impact|equal employment opportunity|equal opportunity( employer)?|" +
            "eeo( statement| notice)?|affirmative action)\\s*:?$",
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

    private fun blockify(raw: String): List<DescriptionBlock> {
        val blocks = mutableListOf<DescriptionBlock>()
        val paragraph = StringBuilder()

        fun flush() {
            val text = paragraph.toString().trim()
            if (text.isNotEmpty()) blocks += DescriptionBlock.Paragraph(text)
            paragraph.clear()
        }

        for (rawLine in raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val line = rawLine.replace(Regex("[\\t\\u00a0\\u200b]+"), " ")
                .replace(Regex(" {2,}"), " ")
                .trim()
            if (line.isEmpty()) {
                flush()
                continue
            }
            val mdHeading = markdownHeading.matchEntire(line)
            if (mdHeading != null) {
                flush()
                blocks += DescriptionBlock.Heading(mdHeading.groupValues[1].trim())
                continue
            }
            val mdBullet = bulletPrefix.matchEntire(line)
            if (mdBullet != null) {
                flush()
                blocks += DescriptionBlock.Bullet(mdBullet.groupValues[1].trim())
                continue
            }
            if (line.length <= 4 && line.first().isDigit()) continue
            val numBullet = numberedBullet.matchEntire(line)
            if (numBullet != null) {
                flush()
                blocks += DescriptionBlock.Bullet(numBullet.groupValues[1].trim())
                continue
            }
            if (looksLikeHeading(line)) {
                flush()
                blocks += DescriptionBlock.Heading(line.trimEnd(':'))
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
        val trimmed = line.trimEnd(':')
        if (knownHeading.matches(trimmed)) return true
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
