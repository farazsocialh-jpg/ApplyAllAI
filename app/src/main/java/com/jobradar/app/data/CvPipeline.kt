package com.jobradar.app.data

import android.content.Context
import com.jobradar.core.match.CvDomainConsensus
import com.jobradar.core.match.DomainConsensusResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Stages shown to the user as one automatic progress flow. */
enum class CvPipelineStage(val progress: Float, val userLabel: String) {
    FAST(0.15f, "Step 1 of 3 · Reading your CV"),
    NER(0.50f, "Step 2 of 3 · Analysing details on this device"),
    RECONCILIATION(0.80f, "Step 3 of 3 · Checking and building your profile"),
    COMPLETE(1f, "Your profile is ready"),
}

data class PipelineResult(
    val profile: StructuredCvProfile,
    val stageLabel: String,
    val quality: ParseQualityReport,
    val domainConsensus: DomainConsensusResult? = null,
    val nerCompleted: Boolean = false,
    val conflicts: List<ReconciliationConflict> = emptyList(),
    val rejectedNerEntities: Int = 0,
)

class CvParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * One automatic on-device CV pipeline:
 *
 * Fast layout parser -> NER on the original CV -> reconciliation -> canonical
 * profile -> domain consensus.
 *
 * NER always runs after Fast completes. If NER is unavailable or fails, the
 * result is marked degraded and names the incomplete validation stage. No CV
 * text is logged or sent to a network service.
 */
object CvPipeline {

    suspend fun parse(
        context: Context,
        lines: List<StyledLine>,
        onStage: (CvPipelineStage) -> Unit = {},
    ): PipelineResult = parseWith(
        lines = lines,
        fastProvider = { GoldStandardCvParser.parseDetailed(it) },
        nerProvider = { sourceLines, fastProfile ->
            if (!ResumeNerParser.canRunOnDevice(context)) {
                NerAnalysis(
                    completed = false,
                    failureReason = "This device does not have enough memory or storage for the on-device NER model.",
                )
            } else {
                runCatching {
                    val ready = ResumeNerParser.ensureModelDownloaded(context) {}
                    if (ready.isFailure) {
                        NerAnalysis(
                            completed = false,
                            failureReason = "The on-device NER model could not be loaded.",
                        )
                    } else {
                        // The original lines and the Fast profile both go to NER.
                        ResumeNerParser.parseAndClose(context, sourceLines, fastProfile)
                    }
                }.getOrElse { err ->
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    NerAnalysis(
                        completed = false,
                        failureReason = "NER analysis failed (${err.javaClass.simpleName}).",
                    )
                }
            }
        },
        onStage = onStage,
    )

    /**
     * The ordered stage runner. It has no Android dependency so JVM tests can
     * prove the Fast -> NER -> reconciliation order and the degraded state.
     */
    internal suspend fun parseWith(
        lines: List<StyledLine>,
        fastProvider: suspend (List<StyledLine>) -> GoldParseResult,
        nerProvider: suspend (List<StyledLine>, StructuredCvProfile) -> NerAnalysis,
        onStage: (CvPipelineStage) -> Unit = {},
    ): PipelineResult = withContext(Dispatchers.Default) {
        val rawText = lines.joinToString("\n") { it.text }
        val timings = linkedMapOf<String, Long>()

        ensureActive()
        onStage(CvPipelineStage.FAST)
        var started = System.nanoTime()
        val fast = try {
            fastProvider(lines)
        } catch (err: Exception) {
            if (err is kotlinx.coroutines.CancellationException) throw err
            throw CvParseException("Fast CV parsing failed. The previous profile was kept.", err)
        }
        timings["fast_ms"] = elapsedMs(started)
        ensureActive()

        onStage(CvPipelineStage.NER)
        started = System.nanoTime()
        val ner = try {
            nerProvider(lines, fast.profile)
        } catch (err: Exception) {
            if (err is kotlinx.coroutines.CancellationException) throw err
            NerAnalysis(
                completed = false,
                failureReason = "NER analysis failed (${err.javaClass.simpleName}).",
            )
        }
        timings["ner_ms"] = elapsedMs(started)
        ensureActive()

        onStage(CvPipelineStage.RECONCILIATION)
        started = System.nanoTime()
        val reconciled = CvReconciler.reconcile(lines, rawText, fast, ner)
        timings["reconciliation_ms"] = elapsedMs(started)
        ensureActive()

        var profile = reconciled.profile.copy(
            degradedStages = if (ner.completed) emptyList() else listOf("ner"),
            stageTimingsMs = timings.toMap(),
        )

        // Two independent domain opinions on the reconciled profile.
        val op1 = CvDomainConsensus.analyzeExtracted(
            titles = profile.experiences.map { it.title },
            skills = profile.skills,
            education = profile.education.map { "${it.credential} ${it.institution}".trim() },
            summary = profile.summary,
        )
        val op2 = CvDomainConsensus.analyzeRawText(rawText)
        val consensus = CvDomainConsensus.reconcile(op1, op2, profile.experiences.size)

        val quality = CvQualityGate.evaluate(
            profile = profile,
            lines = lines,
            nerConf = ner.avgConfidence.takeIf { ner.completed },
            conflicts = reconciled.conflicts,
            domainConsensus = consensus,
        )

        val diagnostics = buildList {
            addAll(profile.diagnostics)
            consensus.conflictWarning?.let { add(it) }
        }.distinct()
        profile = profile.copy(
            diagnostics = diagnostics,
            careerDomain = consensus.primaryDomain.name,
            nerModelVersion = if (ner.completed) ner.modelVersion else "",
            reconciliationVersion = CvReconciler.PARSER_VERSION,
        )

        onStage(CvPipelineStage.COMPLETE)
        PipelineResult(
            profile = profile,
            stageLabel = if (ner.completed) {
                "On-device profile checked with detailed analysis"
            } else {
                "On-device profile · detailed analysis did not complete"
            },
            quality = quality,
            domainConsensus = consensus,
            nerCompleted = ner.completed,
            conflicts = reconciled.conflicts,
            rejectedNerEntities = reconciled.rejectedNerEntities,
        )
    }

    private fun elapsedMs(startedNanos: Long): Long =
        ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0L)
}
