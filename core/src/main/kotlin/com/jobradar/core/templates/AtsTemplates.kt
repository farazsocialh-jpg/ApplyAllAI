package com.jobradar.core.templates

import com.jobradar.core.audit.BulletHeuristics
import com.jobradar.core.factdiff.FactDiffResult

enum class AtsTemplate(
    val id: String,
    val label: String,
    val description: String,
    val bodySize: Float,
    val headingSize: Float,
    val sectionSpacing: Float,
) {
    SWISS_CLASSIC("swiss-classic", "Swiss Classic", "Single column, generous leading, understated headings.", 11f, 15f, 18f),
    TECHNICAL("technical", "Technical", "Single column with a projects and stack section.", 10.5f, 14f, 16f),
    COMPACT("compact", "Compact", "Tighter leading for dense, metric-heavy histories.", 10f, 13f, 13f),
    EXECUTIVE("executive", "Executive", "Summary-led with leadership outcomes first.", 11.5f, 16f, 20f),
    ANALYTICAL("analytical", "Analytical", "Evidence-forward layout with measurement up front.", 11f, 15f, 18f),
    ACADEMIC("academic", "Academic", "Education and publications before experience.", 11f, 15f, 18f),
    INTERNATIONAL("international", "International", "Neutral headings, no local-only conventions.", 11f, 15f, 18f),
}

enum class FindingSeverity { INFO, WARNING, CRITICAL }

/**
 * One preflight finding. [evidence] carries property-only counts, never CV text.
 */
data class TemplateFinding(
    val message: String,
    val severity: FindingSeverity,
    val check: String = "",
    val evidence: String = "",
)

data class TemplateValidation(
    val template: AtsTemplate,
    val passes: Boolean,
    val findings: List<TemplateFinding>,
    val exportAllowed: Boolean = passes,
) {
    /** Never claims a pass; structural checks are always reported as tested, with findings. */
    val label: String get() = "Tested against internal parser checks"

    val blockers: List<TemplateFinding>
        get() = findings.filter { it.severity == FindingSeverity.CRITICAL }
}

/**
 * Single-column ATS template studio.
 *
 * The checks are the product's own parser heuristics; the studio never claims
 * universal ATS compatibility. The wording is deliberately "tested against
 * internal parser checks" everywhere it is surfaced.
 *
 * [validateExportedPdf] is the preflight after export: it compares the text
 * extracted from the PDF with the intended content and rechecks Fact-Diff.
 */
object AtsTemplateStudio {

    const val DISCLAIMER = "Tested against internal parser checks — not a universal ATS compatibility guarantee."

    private val STANDARD_HEADERS = setOf("experience", "work experience", "education", "skills", "summary", "projects")

    private val WORD = Regex("""[A-Za-z0-9+#]+""")

    val templates: List<AtsTemplate> get() = AtsTemplate.entries

    fun template(id: String): AtsTemplate =
        templates.firstOrNull { it.id == id } ?: AtsTemplate.SWISS_CLASSIC

    fun contentTokens(text: String): Set<String> =
        WORD.findAll(text.lowercase()).map { it.value }.filter { it.length > 1 }.toSet()

    /** Fraction of the intended content words that survive PDF text extraction. */
    fun contentRetention(intendedText: String, extractedText: String): Double {
        val intended = contentTokens(intendedText)
        if (intended.isEmpty()) return if (extractedText.isBlank()) 1.0 else 0.0
        val extracted = contentTokens(extractedText)
        // A single extracted token can cover several intended tokens (e.g. "Kotlin, PostgreSQL").
        val retained = intended.count { token -> extracted.any { it.contains(token) || token.contains(it) } }
        return retained.toDouble() / intended.size
    }

    fun validate(
        template: AtsTemplate,
        text: String,
        contactEmailPresent: Boolean = true,
    ): TemplateValidation {
        val findings = mutableListOf<TemplateFinding>()
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

        if (text.trim().length < 60) {
            findings += TemplateFinding(
                message = "Less than 60 characters of readable text were found; parsers may see an empty CV.",
                severity = FindingSeverity.CRITICAL,
                check = "extracted_text_present",
                evidence = "characters=${text.trim().length}",
            )
        }

        val tableLikeLines = lines.count { it.contains("|") || it.contains("\t") }
        if (tableLikeLines > 0) {
            findings += TemplateFinding(
                message = "Two-column table markers found; reading order may scramble.",
                severity = FindingSeverity.CRITICAL,
                check = "single_column_layout",
                evidence = "table_like_lines=$tableLikeLines",
            )
        }

        val wideGapLines = lines.count { line -> Regex("""\S {6,}\S""").containsMatchIn(line) }
        if (wideGapLines > 0) {
            findings += TemplateFinding(
                message = "Wide gaps inside lines suggest columns that a parser may read out of order.",
                severity = FindingSeverity.WARNING,
                check = "wide_gap_lines",
                evidence = "wide_gap_lines=$wideGapLines",
            )
        }

        val headers = lines.count { line -> line.lowercase() in STANDARD_HEADERS }
        if (headers < 2) {
            findings += TemplateFinding(
                message = "Standard section headers (Experience, Education, Skills) are missing.",
                severity = FindingSeverity.WARNING,
                check = "standard_section_headers",
                evidence = "headers_found=$headers",
            )
        }

        if (!contactEmailPresent) {
            findings += TemplateFinding(
                message = "No contact email detected.",
                severity = FindingSeverity.WARNING,
                check = "contact_email_present",
                evidence = "contact_email_present=false",
            )
        }

        val overlong = lines.count { line ->
            BulletHeuristics.isOverlong(line.removePrefix("- ").removePrefix("• "))
        }
        if (overlong > 0) {
            findings += TemplateFinding(
                message = "$overlong line(s) exceed 35 words and may wrap badly.",
                severity = FindingSeverity.WARNING,
                check = "overlong_lines",
                evidence = "overlong_lines=$overlong",
            )
        }

        if (template == AtsTemplate.COMPACT && lines.size > 90) {
            findings += TemplateFinding(
                message = "Compact template with a very long history; consider cutting it down.",
                severity = FindingSeverity.INFO,
                check = "compact_length",
                evidence = "lines=${lines.size}",
            )
        }

        val passes = findings.none { it.severity == FindingSeverity.WARNING || it.severity == FindingSeverity.CRITICAL }
        return TemplateValidation(
            template = template,
            passes = passes,
            findings = findings,
            exportAllowed = findings.none { it.severity == FindingSeverity.CRITICAL },
        )
    }

    /**
     * Layer B–E preflight after a PDF is rendered.
     *
     * [extractedText] is the text read back from the exported PDF. The preflight
     * checks structure, compares the extracted text with [intendedText], and
     * rechecks [factDiff] so an unresolved claim blocks the export.
     */
    fun validateExportedPdf(
        template: AtsTemplate,
        intendedText: String,
        extractedText: String,
        contactEmailPresent: Boolean = true,
        factDiff: FactDiffResult? = null,
    ): TemplateValidation {
        val base = validate(template, extractedText, contactEmailPresent)
        val findings = base.findings.toMutableList()

        if (extractedText.contains('\uFFFD') || extractedText.any { it.code in 1..8 || it.code in 14..31 }) {
            findings += TemplateFinding(
                message = "Extracted PDF text contains unreadable characters; a parser may drop them.",
                severity = FindingSeverity.WARNING,
                check = "readable_characters",
                evidence = "replacement_characters=true",
            )
        }

        if (extractedText.isNotBlank() && intendedText.isNotBlank()) {
            val retention = contentRetention(intendedText, extractedText)
            if (retention < 0.90) {
                findings += TemplateFinding(
                    message = "Extracted PDF text is missing content from the intended CV.",
                    severity = FindingSeverity.CRITICAL,
                    check = "content_round_trip",
                    evidence = "retention=${"%.2f".format(retention)}",
                )
            } else if (retention < 0.98) {
                findings += TemplateFinding(
                    message = "Some intended words were not found in the extracted PDF text.",
                    severity = FindingSeverity.WARNING,
                    check = "content_round_trip",
                    evidence = "retention=${"%.2f".format(retention)}",
                )
            }
        }

        if (factDiff != null) {
            if (!factDiff.exportAllowed) {
                findings += TemplateFinding(
                    message = "Fact-Diff blocks export: ${factDiff.rejected.size} claim(s) are unsupported or contradicted.",
                    severity = FindingSeverity.CRITICAL,
                    check = "fact_diff_export_gate",
                    evidence = "blocked_claims=${factDiff.rejected.size},contradicted=${factDiff.contradicted.size}",
                )
            } else if (factDiff.ambiguous.isNotEmpty()) {
                findings += TemplateFinding(
                    message = "${factDiff.ambiguous.size} claim(s) rest on supplied evidence, not on a source bullet.",
                    severity = FindingSeverity.INFO,
                    check = "fact_diff_evidence_source",
                    evidence = "ambiguous_claims=${factDiff.ambiguous.size}",
                )
            }
        }

        val critical = findings.any { it.severity == FindingSeverity.CRITICAL }
        val passes = findings.none { it.severity == FindingSeverity.WARNING || it.severity == FindingSeverity.CRITICAL }
        return TemplateValidation(
            template = template,
            passes = passes,
            findings = findings,
            exportAllowed = !critical,
        )
    }
}
