package com.jobradar.app.data

import android.app.ActivityManager
import android.content.Context
import com.jobradar.core.match.ConsensusStatus
import com.jobradar.core.match.CvDomainConsensus
import com.jobradar.core.match.DomainConsensusResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class CvParseMode { FAST, ACCURATE, DEEP }

data class PipelineResult(
    val profile: StructuredCvProfile,
    val stageLabel: String,
    val quality: ParseQualityReport,
    val domainConsensus: DomainConsensusResult? = null,
)

object CvPipeline {

    suspend fun parse(
        context: Context,
        lines: List<StyledLine>,
        mode: CvParseMode,
        onDownloadProgress: (Float) -> Unit = {},
    ): PipelineResult = withContext(Dispatchers.Default) {
        val s1 = GoldStandardCvParser.parseDetailed(lines)
        var profile = s1.profile
        var nerConf: Float? = null
        var stageLabel = "Fast layout parser · ${s1.confidence}%"

        if (mode != CvParseMode.FAST && ResumeNerParser.canRunOnDevice(context)) {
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
            if (mode == CvParseMode.DEEP) {
                add("Qwen3-0.6B local refinement is deferred; used Layout + Resume-NER.")
            }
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

    fun hasRamForSlm(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val totalGb = info.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val availMb = info.availMem / (1024L * 1024L)
        return totalGb >= 3.5 && !info.lowMemory && availMb >= 1200L
    }
}
