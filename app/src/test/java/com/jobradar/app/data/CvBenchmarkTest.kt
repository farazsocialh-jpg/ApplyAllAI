package com.jobradar.app.data

import com.jobradar.core.match.CvDomainConsensus
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real benchmark over the labelled corpus. The sequential path runs the same
 * bundled quantized ONNX model as the app, through the JVM ONNX runtime.
 */
class CvBenchmarkTest {

    private fun modelDir(): File {
        val candidates = listOf(
            File("src/main/assets/models/resume-ner"),
            File("app/src/main/assets/models/resume-ner"),
        )
        return candidates.firstOrNull { File(it, "onnx/model_quantized.onnx").isFile }
            ?: error("Bundled resume-ner model not found from ${File(".").absolutePath}")
    }

    private fun domainOf(text: String, profile: StructuredCvProfile): String {
        val op1 = CvDomainConsensus.analyzeExtracted(
            titles = profile.experiences.map { it.title },
            skills = profile.skills,
            education = profile.education.map { "${it.credential} ${it.institution}".trim() },
            summary = profile.summary,
        )
        val op2 = CvDomainConsensus.analyzeRawText(text)
        return CvDomainConsensus.reconcile(op1, op2, profile.experiences.size).primaryDomain.name
    }

    @Test
    fun `fast baseline and sequential pipeline are measured on the labelled corpus`() = runBlocking {
        val cases = CvBenchmark.loadCases()
        assertEquals(14, cases.size)
        assertEquals(14, cases.map { it.id }.distinct().size)
        assertTrue(
            cases.map { it.category }.containsAll(
                listOf(
                    "academic_researcher", "environmental_scientist", "chemistry_professional",
                    "data_engineer", "software_engineer", "healthcare_professional",
                    "finance_professional", "experienced_manager", "entry_level",
                    "education_teaching", "skilled_trades", "complex_multipage",
                    "complex_table_columns", "scanned_document",
                ),
            ),
        )
        val dir = modelDir()

        val baseline = mutableMapOf<String, BenchmarkOutput>()
        val sequential = mutableMapOf<String, BenchmarkOutput>()
        for (case in cases) {
            val lines = CvBenchmark.toLines(case.text)
            val fast = runCatching { GoldStandardCvParser.parseDetailed(lines) }
            baseline[case.id] = fast.fold(
                onSuccess = { result ->
                    BenchmarkOutput(
                        profile = result.profile,
                        domain = domainOf(case.text, result.profile),
                    )
                },
                onFailure = { err ->
                    BenchmarkOutput(
                        profile = StructuredCvProfile(),
                        domain = "",
                        failed = true,
                        failureMessage = "${err.javaClass.simpleName}: ${err.message}",
                    )
                },
            )
            var nerFailure = ""
            sequential[case.id] = runCatching {
                CvPipeline.parseWith(
                    lines = lines,
                    fastProvider = { GoldStandardCvParser.parseDetailed(it) },
                    nerProvider = { sourceLines, fastProfile ->
                        // The same files bundled in the APK, with real ONNX inference.
                        try {
                            ResumeNerParser.analyzeModel(dir, sourceLines, fastProfile)
                        } catch (err: Throwable) {
                            nerFailure = err.stackTraceToString()
                            throw err
                        }
                    },
                )
            }.fold(
                onSuccess = { result ->
                    BenchmarkOutput(
                        profile = result.profile,
                        domain = result.domainConsensus?.primaryDomain?.name.orEmpty(),
                        nerCompleted = result.nerCompleted,
                        failureMessage = nerFailure,
                    )
                }, 
                onFailure = { err ->
                    BenchmarkOutput(
                        profile = StructuredCvProfile(),
                        domain = "",
                        failed = true,
                        failureMessage = "${err.javaClass.simpleName}: ${err.message}",
                    )
                },
            )
        }

        val fastMetrics = CvBenchmark.evaluate("Fast-only baseline", cases, baseline)
        val sequentialMetrics = CvBenchmark.evaluate("Fast + NER + reconciliation", cases, sequential)
        val report = buildString {
            appendLine("# CV parsing benchmark results")
            appendLine()
            appendLine("Measured by `CvBenchmarkTest` on ${cases.size} labelled synthetic CVs.")
            appendLine("The sequential run uses the bundled quantized ONNX NER model.")
            appendLine()
            appendLine(fastMetrics.markdown())
            appendLine(sequentialMetrics.markdown())
            if (fastMetrics.details.isNotEmpty() || sequentialMetrics.details.isNotEmpty()) {
                appendLine()
                appendLine("Failures:")
                (fastMetrics.details + sequentialMetrics.details).forEach { appendLine("- $it") }
            }
        }
        val reportFile = File("build/reports/cv-benchmark.md")
        reportFile.parentFile?.mkdirs()
        reportFile.writeText(report)
        println(report)

        assertEquals(cases.size, fastMetrics.cases)
        assertEquals(cases.size, sequentialMetrics.cases)
        assertEquals("Fast-only baseline", fastMetrics.name)
        assertEquals("Fast + NER + reconciliation", sequentialMetrics.name)
        assertEquals(1.0, fastMetrics.endToEndSuccessRate, 0.0001)
        assertEquals(1.0, sequentialMetrics.endToEndSuccessRate, 0.0001)
        assertTrue(
            "NER did not complete in every benchmark case:" +
                sequential.filterValues { !it.nerCompleted }.keys.joinToString(),
            sequential.values.all { it.nerCompleted },
        )
        // Regression floors. They are below the measured values so a small
        // corpus change does not fail the build, while a real drop does.
        assertTrue("scalar precision dropped", sequentialMetrics.scalarPrecision >= 0.95)
        assertTrue("entity precision dropped", sequentialMetrics.entityPrecision >= 0.95)
        assertTrue("employment precision dropped", sequentialMetrics.employmentPrecision >= 0.95)
        assertTrue("education precision dropped", sequentialMetrics.educationPrecision >= 0.95)
        assertTrue("skill precision dropped", sequentialMetrics.skillPrecision >= 0.95)
        assertTrue("date precision dropped", sequentialMetrics.datePrecision >= 0.95)
        assertTrue("domain accuracy dropped", sequentialMetrics.domainAccuracy >= 0.90)
        assertTrue("completeness dropped", sequentialMetrics.completeness >= 0.95)
        assertTrue("unsupported fields rose", sequentialMetrics.unsupportedFieldRate <= 0.02)
        assertTrue("duplicate rate rose", sequentialMetrics.duplicateRate <= 0.02)
        assertTrue("NER added more errors than the baseline", sequentialMetrics.skillPrecision >= fastMetrics.skillPrecision - 0.05)
        assertTrue("NER added more errors than the baseline", sequentialMetrics.entityPrecision >= fastMetrics.entityPrecision - 0.05)
    }
}
