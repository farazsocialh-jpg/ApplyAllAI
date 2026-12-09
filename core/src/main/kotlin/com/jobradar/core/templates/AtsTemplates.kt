package com.jobradar.core.templates

import com.jobradar.core.audit.BulletHeuristics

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

enum class FindingSeverity { INFO, WARNING }

data class TemplateFinding(val message: String, val severity: FindingSeverity)

data class TemplateValidation(
    val template: AtsTemplate,
    val passes: Boolean,
    val findings: List<TemplateFinding>,
) {
    /** Never claims a pass; structural checks are always reported as tested, with findings. */
    val label: String get() = "Tested against internal parser checks"
}

/**
 * Single-column ATS template studio.
 *
 * The checks are the product's own parser heuristics; the studio never claims
 * universal ATS compatibility. The wording is deliberately "tested against
 * internal parser checks" everywhere it is surfaced.
 */
object AtsTemplateStudio {

    const val DISCLAIMER = "Tested against internal parser checks — not a universal ATS compatibility guarantee."

    val templates: List<AtsTemplate> get() = AtsTemplate.entries

    fun template(id: String): AtsTemplate =
        templates.firstOrNull { it.id == id } ?: AtsTemplate.SWISS_CLASSIC

    fun validate(
        template: AtsTemplate,
        text: String,
        contactEmailPresent: Boolean = true,
    ): TemplateValidation {
        val findings = mutableListOf<TemplateFinding>()
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

        if (lines.any { it.contains("|") || it.contains("\t") }) {
            findings += TemplateFinding("Two-column table markers found; reading order may scramble.", FindingSeverity.WARNING)
        }

        val headers = lines.count { line ->
            val normalized = line.lowercase()
            normalized in setOf("experience", "work experience", "education", "skills", "summary", "projects")
        }
        if (headers < 2) {
            findings += TemplateFinding("Standard section headers (Experience, Education, Skills) are missing.", FindingSeverity.WARNING)
        }

        if (!contactEmailPresent) {
            findings += TemplateFinding("No contact email detected.", FindingSeverity.WARNING)
        }

        val overlong = lines.count { line ->
            BulletHeuristics.isOverlong(line.removePrefix("- ").removePrefix("• "))
        }
        if (overlong > 0) {
            findings += TemplateFinding("$overlong line(s) exceed 35 words and may wrap badly.", FindingSeverity.WARNING)
        }

        if (template == AtsTemplate.COMPACT && lines.size > 90) {
            findings += TemplateFinding("Compact template with a very long history; consider cutting it down.", FindingSeverity.INFO)
        }

        return TemplateValidation(
            template = template,
            passes = findings.none { it.severity == FindingSeverity.WARNING },
            findings = findings,
        )
    }
}
