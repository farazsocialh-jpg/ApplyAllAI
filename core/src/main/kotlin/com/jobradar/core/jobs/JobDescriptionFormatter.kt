package com.jobradar.core.jobs

/**
 * Pure HTML-to-sections parser for job descriptions. ATS postings (Greenhouse,
 * Lever, Ashby) arrive as double-escaped HTML; this decodes, sanitises and
 * organises them into the structured sections shown by the Job Deep Dive.
 */
data class NamedSection(
    val name: String,
    val paragraphs: List<String> = emptyList(),
    val bullets: List<String> = emptyList(),
)

object JobDescriptionFormatter {

    private val namedEntities = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "nbsp" to " ", "ndash" to "–", "mdash" to "—", "hellip" to "…",
        "rsquo" to "’", "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“",
    )

    fun parse(raw: String): ParsedJobDescription {
        val decoded = decodeEntities(raw)
        val text = htmlToText(decoded)
        return organise(text, decoded)
    }

    /** Decode HTML entities recursively (up to two passes). */
    fun decodeEntities(input: String): String {
        var current = input
        repeat(2) { current = decodeOnce(current) }
        return current
    }

    private fun decodeOnce(s: String): String {
        val named = Regex("&([a-zA-Z]+);").replace(s) { m ->
            namedEntities[m.groupValues[1].lowercase()] ?: m.value
        }
        val decimal = Regex("&#(\\d+);").replace(named) { m ->
            m.groupValues[1].toIntOrNull()?.let { code -> code.toChar().toString() } ?: m.value
        }
        return Regex("&#x([0-9a-fA-F]+);").replace(decimal) { m ->
            m.groupValues[1].toIntOrNull(16)?.let { code -> code.toChar().toString() } ?: m.value
        }
    }

    /** Convert tags to text markers, then strip every remaining tag. */
    private fun htmlToText(html: String): String {
        var s = html
        s = s.replace(Regex("<\\s*br\\s*/?\\s*>", RegexOption.IGNORE_CASE), "\n")
        s = s.replace(Regex("<\\s*/\\s*p\\s*>", RegexOption.IGNORE_CASE), "\n\n")
        s = s.replace(Regex("<\\s*p[^>]*>", RegexOption.IGNORE_CASE), "\n\n")
        s = s.replace(Regex("<\\s*/\\s*li\\s*>", RegexOption.IGNORE_CASE), "\n")
        s = s.replace(Regex("<\\s*li[^>]*>", RegexOption.IGNORE_CASE), "\n• ")
        s = s.replace(Regex("<\\s*h[1-6][^>]*>", RegexOption.IGNORE_CASE), "\n\n## ")
        s = s.replace(Regex("<\\s*/\\s*h[1-6]\\s*>", RegexOption.IGNORE_CASE), "\n")
        s = s.replace(Regex("<\\s*/\\s*tr\\s*>", RegexOption.IGNORE_CASE), "\n")
        s = s.replace(Regex("<\\s*td[^>]*>", RegexOption.IGNORE_CASE), "  ")
        // Strip every remaining tag (div, span, a, attributes, ...).
        s = s.replace(Regex("<[^>]+>"), " ")
        // Drop noisy inline social/EEO URLs that clutter the body.
        s = s.replace(Regex("https?://(?:www\\.)?(?:facebook|twitter|x|linkedin|instagram)\\.com/[^\\s]*", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("[ \\t\\u00a0]{2,}"), " ")
        s = s.replace(Regex("\\n{3,}"), "\n\n")
        return s.trim()
    }

    private fun organise(text: String, rawDecoded: String): ParsedJobDescription {
        val blocks = JobDescription.blocks(text)
        // Group blocks by the most recent heading.
        val groups = linkedMapOf<String, MutableList<DescriptionBlock>>()
        var current = "Overview"
        groups[current] = mutableListOf()
        for (block in blocks) {
            if (block is DescriptionBlock.Heading) {
                val cleanHeading = block.text
                    .replace(Regex("""\*{2,3}"""), "")
                    .trim()
                    .trimEnd(':')
                    .trim()
                if (cleanHeading.isNotEmpty()) {
                    current = cleanHeading
                    groups.getOrPut(current) { mutableListOf() }
                }
            } else {
                groups.getOrPut(current) { mutableListOf() }.add(block)
            }
        }

        val compensation = extractCompensation(rawDecoded.ifBlank { text })

        val responsibilities = mutableListOf<String>()
        val requirements = mutableListOf<String>()
        val companyInfo = mutableListOf<String>()
        val legal = mutableListOf<String>()
        val additional = mutableListOf<NamedSection>()
        var summary = ""

        for ((heading, content) in groups) {
            val key = heading.lowercase()
            val type = classify(key)
            val bullets = content.flatMap { blockToBullets(it) }
            val paragraphs = content.filterIsInstance<DescriptionBlock.Paragraph>().map { it.text }
            if (paragraphs.isEmpty() && bullets.isEmpty()) continue
            when (type) {
                SectionType.SUMMARY -> {
                    if (summary.isBlank()) summary = paragraphs.joinToString("\n\n").ifBlank { bullets.joinToString(" ") }
                }
                SectionType.RESPONSIBILITIES -> responsibilities += bullets.ifEmpty { paragraphs }
                SectionType.REQUIREMENTS -> requirements += bullets.ifEmpty { paragraphs }
                SectionType.COMPANY -> companyInfo += paragraphs.ifEmpty { bullets }
                SectionType.LEGAL -> legal += paragraphs.ifEmpty { bullets }
                SectionType.COMPENSATION -> { /* handled by regex */ }
                SectionType.OTHER -> {
                    if (heading != "Overview" && (paragraphs.isNotEmpty() || bullets.isNotEmpty())) {
                        additional += NamedSection(heading, paragraphs, bullets)
                    } else if (heading == "Overview") {
                        if (summary.isBlank()) summary = paragraphs.take(2).joinToString("\n\n")
                        // Leftover overview bullets become responsibilities only if nothing else.
                    }
                }
            }
        }

        // Fallback: if nothing classified, split the whole text into paragraphs/bullets.
        if (responsibilities.isEmpty() && requirements.isEmpty() && summary.isBlank()) {
            val paras = text.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotBlank() }
            summary = paras.take(2).joinToString("\n\n")
            if (paras.size > 2) {
                responsibilities += paras.drop(2).take(4).map { it }
            }
        }

        // Overview paragraphs that were not consumed: use as summary if empty.
        if (summary.isBlank()) {
            summary = groups["Overview"]
                ?.filterIsInstance<DescriptionBlock.Paragraph>()
                ?.map { it.text }?.take(2)?.joinToString("\n\n").orEmpty()
        }

        // EEO/legal footer detection from the original JobDescription parser as a backup.
        val parsed = JobDescription.parse(text)
        if (legal.isEmpty() && parsed.eeo != null) {
            legal += parsed.eeo.map { it.plainText() }
        }

        return ParsedJobDescription(
            roleSummary = summary.trim(),
            responsibilities = responsibilities.distinct().filter { it.isNotBlank() },
            requirements = requirements.distinct().filter { it.isNotBlank() },
            compensation = compensation,
            companyInfo = companyInfo.distinct().filter { it.isNotBlank() },
            legalAndEeo = legal.distinct().filter { it.isNotBlank() },
            additionalSections = additional,
        )
    }

    private enum class SectionType { SUMMARY, RESPONSIBILITIES, REQUIREMENTS, COMPANY, LEGAL, COMPENSATION, OTHER }

    private fun classify(key: String): SectionType = when {
        key.contains("responsib") || key.contains("what you") || key.contains("impact") ||
            key.contains("duties") -> SectionType.RESPONSIBILITIES
        key.contains("requirement") || key.contains("qualification") || key.contains("what we") ||
            key.contains("skills") || key.contains("who you") || key.contains("experience") ||
            key.contains("must have") || key.contains("nice to have") -> SectionType.REQUIREMENTS
        key.contains("about") || key.contains("company") || key.contains("mission") ||
            key.contains("who we are") || key.contains("our team") -> SectionType.COMPANY
        key.contains("benefit") || key.contains("compensation") || key.contains("perks") ||
            key.contains("salary") || key.contains("pay") -> SectionType.COMPENSATION
        key.contains("legal") || key.contains("eeo") || key.contains("equal") ||
            key.contains("compliance") || key.contains("export") || key.contains("diversity") -> SectionType.LEGAL
        key.contains("overview") || key.contains("summary") || key.contains("the role") ||
            key == "role" || key == "overview" -> SectionType.SUMMARY
        else -> SectionType.OTHER
    }

    private fun blockToBullets(block: DescriptionBlock): List<String> =
        when (block) {
            is DescriptionBlock.Bullet -> listOf(block.text)
            is DescriptionBlock.Paragraph -> splitSentences(block.text)
            is DescriptionBlock.Heading -> emptyList()
        }

    private fun splitSentences(text: String): List<String> {
        val parts = text.split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.isNotBlank() }
        return if (parts.size <= 1) listOf(text.trim()) else parts
    }

    private fun extractCompensation(text: String): String? {
        val patterns = listOf(
            Regex("""\$[\d,]+(?:\.\d+)?\s*(?:k|K)?\s*(?:[-–—]|to)\s*\$[\d,]+(?:\.\d+)?\s*(?:k|K)?(?:\s*/?\s*(?:yr|year|annually|per year|hour|hr))?""", RegexOption.IGNORE_CASE),
            Regex("""(?:USD|EUR|GBP)\s*[\d,]+(?:\.\d+)?\s*(?:[-–—]|to)\s*(?:USD|EUR|GBP)?\s*[\d,]+(?:\.\d+)?""", RegexOption.IGNORE_CASE),
        )
        for (p in patterns) {
            val m = p.find(text)
            if (m != null) {
                var value = m.value.trim().replace(Regex("\\s+"), " ")
                // Strip pay-transparency legal boilerplate trailing.
                value = value.replace(Regex("(?i)\\s*(pay transparency|eeo|equal).*"), "").trim()
                if (value.isNotBlank()) return value
            }
        }
        return null
    }

    private fun DescriptionBlock.plainText(): String = when (this) {
        is DescriptionBlock.Heading -> text
        is DescriptionBlock.Paragraph -> text
        is DescriptionBlock.Bullet -> text
    }
}
