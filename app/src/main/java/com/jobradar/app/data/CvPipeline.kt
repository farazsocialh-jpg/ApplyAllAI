package com.jobradar.app.data

import android.content.Context
import com.jobradar.core.match.ConsensusStatus
import com.jobradar.core.match.CvDomainConsensus
import com.jobradar.core.match.DomainConsensusResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PipelineResult(
    val profile: StructuredCvProfile,
    val stageLabel: String,
    val quality: ParseQualityReport,
    val domainConsensus: DomainConsensusResult? = null,
)

/**
 * One automatic CV pipeline. There are no selectable parsing modes: Fast
 * layout extraction always runs first and NER runs when the device and the
 * bundled model allow it. Later stages reconcile both outputs.
 */
object CvPipeline {

    suspend fun parse(
        context: Context,
        lines: List<StyledLine>,
        onDownloadProgress: (Float) -> Unit = {},
    ): PipelineResult = withContext(Dispatchers.Default) {
        val s1 = GoldStandardCvParser.parseDetailed(lines)
        var profile = s1.profile
        var nerConf: Float? = null
        var stageLabel = "Fast layout parser · ${s1.confidence}%"

        if (ResumeNerParser.canRunOnDevice(context)) {
            val dl = ResumeNerParser.ensureModelDownloaded(context, onDownloadProgress)
            if (dl.isSuccess) {
                runCatching {
                    ResumeNerParser.parseAndClose(context, lines, profile)
                }.onSuccess { ner ->
                    profile = ner.profile
                    nerConf = ner.avgConfidence
                    stageLabel = "Layout + Resume-NER (63 MB)"
                }.onFailure { err ->
                    stageLabel = "Fast layout parser (NER fallback: ${err.javaClass.simpleName})"
                }
            }
        }

        // Two independent domain opinions: extracted fields and raw CV text.
        val rawText = lines.joinToString("\n") { it.text }
        val op1 = CvDomainConsensus.analyzeExtracted(
            titles = profile.experiences.map { it.title },
            skills = profile.skills,
            education = profile.education.map { "${it.credential} ${it.institution}".trim() },
            summary = profile.summary,
        )
        val op2 = CvDomainConsensus.analyzeRawText(rawText)
        val consensus = CvDomainConsensus.reconcile(op1, op2, profile.experiences.size)

        val baseQuality = CvQualityGate.evaluate(profile, lines, nerConf)
        val failedChecks = buildList {
            addAll(baseQuality.failedChecks)
            if (consensus.status == ConsensusStatus.CONFLICT_RESOLVED || consensus.confidence < 0.60f) {
                add("domain_review")
            }
        }.distinct()

        val diagnostics = buildList {
            addAll(profile.diagnostics)
            consensus.conflictWarning?.let { add(it) }
        }.distinct()

        profile = profile.copy(diagnostics = diagnostics)
        val quality = ParseQualityReport(
            needsStage3 = failedChecks.isNotEmpty(),
            failedChecks = failedChecks,
        )

        PipelineResult(
            profile = profile,
            stageLabel = stageLabel,
            quality = quality,
            domainConsensus = consensus,
        )
    }
}
