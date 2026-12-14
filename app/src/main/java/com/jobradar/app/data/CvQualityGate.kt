package com.jobradar.app.data

data class ParseQualityReport(
    val needsStage3: Boolean,
    val failedChecks: List<String> = emptyList(),
)

object CvQualityGate {

    fun evaluate(
        profile: StructuredCvProfile,
        lines: List<StyledLine>,
        nerConf: Float?,
    ): ParseQualityReport {
        val failed = mutableListOf<String>()
        if (profile.fullName.isBlank()) failed += "name"
        if (profile.experiences.isEmpty()) failed += "experiences"
        if (profile.skills.isEmpty()) failed += "skills"
        if (profile.summary.isBlank() && lines.any { it.text.contains("summary", ignoreCase = true) }) {
            failed += "summary"
        }
        if (nerConf != null && nerConf < 0.6f) failed += "low_ner_confidence"
        return ParseQualityReport(needsStage3 = failed.isNotEmpty(), failedChecks = failed)
    }
}