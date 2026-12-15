package com.jobradar.app.data

import com.jobradar.core.match.ConsensusStatus
import com.jobradar.core.match.DomainConsensusResult

data class ParseQualityReport(
    /** True when at least one field or stage needs user review. */
    val needsStage3: Boolean,
    val failedChecks: List<String> = emptyList(),
    val degraded: Boolean = false,
    val unavailableStages: List<String> = emptyList(),
    val fieldStatusCounts: Map<FieldValidationStatus, Int> = emptyMap(),
    val unresolvedConflicts: Int = 0,
)

object CvQualityGate {

    fun evaluate(
        profile: StructuredCvProfile,
        lines: List<StyledLine>,
        nerConf: Float?,
        conflicts: List<ReconciliationConflict> = emptyList(),
        domainConsensus: DomainConsensusResult? = null,
    ): ParseQualityReport {
        val failed = mutableListOf<String>()
        val statuses = profile.provenance.groupBy { it.validationStatus }
            .mapValues { (_, entries) -> entries.size }
        val nameStatus = profile.provenance.firstOrNull { it.field == "fullName" }?.validationStatus
        if (profile.fullName.isBlank() || nameStatus in setOf(
                FieldValidationStatus.CONFLICT,
                FieldValidationStatus.NEEDS_REVIEW,
                FieldValidationStatus.NOT_FOUND,
            )
        ) {
            failed += "name"
        }
        if (profile.experiences.isEmpty() ||
            profile.provenance.any {
                it.field.startsWith("experiences[") && it.validationStatus == FieldValidationStatus.CONFLICT
            }
        ) {
            failed += "experiences"
        }
        if (profile.skills.isEmpty()) failed += "skills"
        if (profile.summary.isBlank() && lines.any { it.text.contains("summary", ignoreCase = true) }) {
            failed += "summary"
        }
        if (nerConf != null && nerConf < 0.6f) failed += "low_ner_confidence"
        if (profile.degradedStages.isNotEmpty()) failed += "ner_incomplete"
        if (conflicts.any { !it.resolved }) failed += "conflicts"
        if (statuses[FieldValidationStatus.NEEDS_REVIEW] != null) failed += "review_fields"
        if (domainConsensus != null &&
            (domainConsensus.status == ConsensusStatus.CONFLICT_RESOLVED || domainConsensus.confidence < 0.60f)
        ) {
            failed += "domain_review"
        }
        val distinct = failed.distinct()
        return ParseQualityReport(
            needsStage3 = distinct.isNotEmpty(),
            failedChecks = distinct,
            degraded = profile.degradedStages.isNotEmpty(),
            unavailableStages = profile.degradedStages,
            fieldStatusCounts = statuses,
            unresolvedConflicts = conflicts.count { !it.resolved },
        )
    }
}
