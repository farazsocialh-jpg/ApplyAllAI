package com.jobradar.app.data

import android.app.ActivityManager
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class CvParseMode { FAST, ACCURATE, DEEP }

data class PipelineResult(
    val profile: StructuredCvProfile,
    val stageLabel: String,
    val quality: ParseQualityReport,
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

        val quality = CvQualityGate.evaluate(profile, lines, nerConf)

        if (mode == CvParseMode.DEEP && quality.needsStage3 && hasRamForSlm(context)) {
            // Optional Qwen3-0.6B hook (runs strictly after ResumeNerParser.session.close())
            // profile = LocalSlmRefiner.repairFailedFields(context, lines, profile, quality.failedChecks)
            // stageLabel = "Layout + NER + SLM repair"
        }

        PipelineResult(profile = profile, stageLabel = stageLabel, quality = quality)
    }

    fun hasRamForSlm(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val totalGb = info.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val availMb = info.availMem / (1024L * 1024L)
        return totalGb >= 3.5 && !info.lowMemory && availMb >= 1200L
    }
}