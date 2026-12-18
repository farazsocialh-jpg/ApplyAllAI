package com.jobradar.app.data

import com.jobradar.core.match.CvSkillTaxonomy
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class BenchmarkExpectedExperience(
    val title: String,
    val employer: String,
    val start: String,
    val end: String,
)

data class BenchmarkExpectedEducation(
    val institution: String,
    val credential: String,
    val start: String,
    val end: String,
)

data class BenchmarkExpected(
    val fullName: String,
    val email: String,
    val phone: String,
    val location: String,
    val domain: String,
    val skills: List<String>,
    val experiences: List<BenchmarkExpectedExperience>,
    val education: List<BenchmarkExpectedEducation>,
)

data class BenchmarkCase(
    val id: String,
    val category: String,
    val format: String,
    val ocrRequired: Boolean,
    val text: String,
    val expected: BenchmarkExpected,
)

data class BenchmarkOutput(
    val profile: StructuredCvProfile,
    val domain: String,
    val failed: Boolean = false,
    val failureMessage: String = "",
    val nerCompleted: Boolean = true,
)

data class BenchmarkMetrics(
    val name: String,
    val cases: Int,
    val scalarPrecision: Double,
    val scalarRecall: Double,
    val entityPrecision: Double,
    val entityRecall: Double,
    val employmentPrecision: Double,
    val employmentRecall: Double,
    val educationPrecision: Double,
    val educationRecall: Double,
    val skillPrecision: Double,
    val skillRecall: Double,
    val datePrecision: Double,
    val dateRecall: Double,
    val domainAccuracy: Double,
    val duplicateRate: Double,
    val unsupportedFieldRate: Double,
    val completeness: Double,
    val endToEndSuccessRate: Double,
    val details: List<String> = emptyList(),
) {
    fun markdown(): String = buildString {
        appendLine("| Metric | $name |")
        appendLine("| --- | ---: |")
        appendLine("| Cases | $cases |")
        appendLine("| Scalar field precision | ${pct(scalarPrecision)} |")
        appendLine("| Scalar field recall | ${pct(scalarRecall)} |")
        appendLine("| Entity precision | ${pct(entityPrecision)} |")
        appendLine("| Entity recall | ${pct(entityRecall)} |")
        appendLine("| Employment history precision | ${pct(employmentPrecision)} |")
        appendLine("| Employment history recall | ${pct(employmentRecall)} |")
        appendLine("| Education precision | ${pct(educationPrecision)} |")
        appendLine("| Education recall | ${pct(educationRecall)} |")
        appendLine("| Skill precision | ${pct(skillPrecision)} |")
        appendLine("| Skill recall | ${pct(skillRecall)} |")
        appendLine("| Date precision | ${pct(datePrecision)} |")
        appendLine("| Date recall | ${pct(dateRecall)} |")
        appendLine("| Domain classification accuracy | ${pct(domainAccuracy)} |")
        appendLine("| Duplicate extraction rate | ${pct(duplicateRate)} |")
        appendLine("| Unsupported/hallucinated field rate | ${pct(unsupportedFieldRate)} |")
        appendLine("| Profile completeness | ${pct(completeness)} |")
        appendLine("| End-to-end success rate | ${pct(endToEndSuccessRate)} |")
    }

    private fun pct(value: Double): String = String.format(Locale.ROOT, "%.2f%%", value * 100.0)
}

private data class Tally(var tp: Int = 0, var fp: Int = 0, var fn: Int = 0) {
    fun precision(): Double = if (tp + fp == 0) 1.0 else tp.toDouble() / (tp + fp)
    fun recall(): Double = if (tp + fn == 0) 1.0 else tp.toDouble() / (tp + fn)
}

/**
 * Label-based CV benchmark. It measures both a Fast-only baseline and the
 * sequential Fast -> NER -> reconciliation result with the same code.
 */
object CvBenchmark {

    fun loadCases(resource: String = "cv_benchmark.json"): List<BenchmarkCase> {
        val raw = checkNotNull(javaClass.classLoader?.getResourceAsStream(resource)) {
            "missing benchmark resource $resource"
        }.use { it.readBytes().toString(Charsets.UTF_8) }
        return Json.parseToJsonElement(raw).jsonArray.map { element ->
            val obj = element.jsonObject
            val exp = obj.getValue("expected").jsonObject
            BenchmarkCase(
                id = obj.str("id"),
                category = obj.str("category"),
                format = obj.str("format"),
                ocrRequired = obj["ocr_required"]?.jsonPrimitive?.booleanOrNull ?: false,
                text = obj.str("text"),
                expected = BenchmarkExpected(
                    fullName = exp.str("fullName"),
                    email = exp.str("email"),
                    phone = exp.str("phone"),
                    location = exp.str("location"),
                    domain = exp.str("domain"),
                    skills = exp.strings("skills"),
                    experiences = exp.objects("experiences").map {
                        BenchmarkExpectedExperience(
                            title = it.str("title"),
                            employer = it.str("employer"),
                            start = it.str("start"),
                            end = it.str("end"),
                        )
                    },
                    education = exp.objects("education").map {
                        BenchmarkExpectedEducation(
                            institution = it.str("institution"),
                            credential = it.str("credential"),
                            start = it.str("start"),
                            end = it.str("end"),
                        )
                    },
                ),
            )
        }
    }

    fun toLines(text: String): List<StyledLine> = text.lines().mapIndexed { index, value ->
        StyledLine(
            text = value,
            page = if (index < 18) 1 else 2,
            x = 0f,
            y = index * 18f,
            fontSize = 10f,
            isBold = index == 0 || value == value.uppercase(Locale.ROOT) && value.any { it.isLetter() },
        )
    }

    fun evaluate(
        name: String,
        cases: List<BenchmarkCase>,
        outputs: Map<String, BenchmarkOutput>,
    ): BenchmarkMetrics {
        val scalars = Tally()
        val entities = Tally()
        val employment = Tally()
        val education = Tally()
        val skills = Tally()
        val dates = Tally()
        val completeness = Tally()
        var domainCorrect = 0
        var duplicateItems = 0
        var predictedItems = 0
        var unsupportedFields = 0
        var totalFields = 0
        var success = 0
        val details = mutableListOf<String>()

        for (case in cases) {
            val output = outputs[case.id] ?: BenchmarkOutput(StructuredCvProfile(), "", failed = true, failureMessage = "no output")
            if (!output.failed && output.profile.fullName.isNotBlank() &&
                (output.profile.experiences.isNotEmpty() || output.profile.skills.isNotEmpty())
            ) {
                success++
            }
            if (output.domain.equals(case.expected.domain, ignoreCase = true)) domainCorrect++
            val pred = output.profile
            val exp = case.expected
            val lines = toLines(case.text)

            // Scalar fields.
            val expectedScalars = setOf(
                "fullName:${scalarKey("fullName", exp.fullName)}",
                "email:${scalarKey("email", exp.email)}",
                "phone:${scalarKey("phone", exp.phone)}",
                "location:${scalarKey("location", exp.location)}",
            )
            val predictedScalars = setOf(
                "fullName:${scalarKey("fullName", pred.fullName)}",
                "email:${scalarKey("email", pred.contactEmail)}",
                "phone:${scalarKey("phone", pred.phone)}",
                "location:${scalarKey("location", pred.location)}",
            ).filterNot { it.endsWith(":") }.toSet()
            apply(scalars, expectedScalars, predictedScalars)

            // Skills after deterministic synonym normalisation.
            val expectedSkills = exp.skills.map(::skillKey).filter { it.isNotBlank() }.toSet()
            val predictedSkills = pred.skills.map(::skillKey).filter { it.isNotBlank() }.toSet()
            apply(skills, expectedSkills, predictedSkills)

            // Atomic entities: skills, employers, titles, institutions, degrees.
            val expectedEntities = buildSet {
                addAll(expectedSkills)
                exp.experiences.forEach {
                    add("employer:${norm(it.employer)}")
                    add("title:${norm(it.title)}")
                }
                exp.education.forEach {
                    add("institution:${norm(it.institution)}")
                    add("degree:${norm(it.credential)}")
                }
            }
            val predictedEntities = buildSet {
                addAll(predictedSkills)
                pred.experiences.forEach {
                    add("employer:${norm(it.employer)}")
                    add("title:${norm(it.title)}")
                }
                pred.education.forEach {
                    add("institution:${norm(it.institution)}")
                    add("degree:${norm(it.credential)}")
                }
            }.filterNot { it.endsWith(":") }.toSet()
            apply(entities, expectedEntities, predictedEntities)

            // Whole employment and education entries, including dates.
            val expectedEmployment = exp.experiences.map {
                listOf(it.title, it.employer, it.start, it.end).joinToString("|") { part -> norm(part) }
            }.toSet()
            val predictedEmployment = pred.experiences.map {
                listOf(it.title, it.employer, it.startYm, it.endYm).joinToString("|") { part -> norm(part) }
            }.toSet()
            apply(employment, expectedEmployment, predictedEmployment)

            val expectedEducation = exp.education.map {
                listOf(it.institution, it.credential, it.start, it.end).joinToString("|") { part -> norm(part) }
            }.toSet()
            val predictedEducation = pred.education.map {
                listOf(it.institution, it.credential, it.startYm, it.endYm).joinToString("|") { part -> norm(part) }
            }.toSet()
            apply(education, expectedEducation, predictedEducation)

            // Date values as a multiset so duplicate dates are not ignored.
            val expectedDates = buildList {
                exp.experiences.forEach {
                    if (it.start.isNotBlank()) add(norm(it.start))
                    if (it.end.isNotBlank()) add(norm(it.end))
                }
                exp.education.forEach {
                    if (it.start.isNotBlank()) add(norm(it.start))
                    if (it.end.isNotBlank()) add(norm(it.end))
                }
            }
            val predictedDates = buildList {
                pred.experiences.forEach {
                    if (it.startYm.isNotBlank()) add(norm(it.startYm))
                    if (it.endYm.isNotBlank()) add(norm(it.endYm))
                }
                pred.education.forEach {
                    if (it.startYm.isNotBlank()) add(norm(it.startYm))
                    if (it.endYm.isNotBlank()) add(norm(it.endYm))
                }
            }
            dateTally(dates, expectedDates, predictedDates)

            // Completeness uses the expected fields and entries that matched.
            val expectedAll = buildSet {
                addAll(expectedScalars)
                addAll(expectedSkills)
                addAll(expectedEmployment.map { "exp:$it" })
                addAll(expectedEducation.map { "edu:$it" })
            }
            val predictedAll = buildSet {
                addAll(predictedScalars)
                addAll(predictedSkills)
                addAll(predictedEmployment.map { "exp:$it" })
                addAll(predictedEducation.map { "edu:$it" })
            }
            completeness.tp += expectedAll.intersect(predictedAll).size
            completeness.fn += expectedAll.size - expectedAll.intersect(predictedAll).size

            // Duplicate extraction within one profile.
            duplicateItems += duplicateExtras(pred.skills.map(::skillKey))
            duplicateItems += duplicateExtras(pred.experiences.map {
                listOf(it.title, it.employer, it.startYm, it.endYm).joinToString("|") { part -> norm(part) }
            })
            duplicateItems += duplicateExtras(pred.education.map {
                listOf(it.institution, it.credential, it.startYm, it.endYm).joinToString("|") { part -> norm(part) }
            })
            predictedItems += pred.skills.size + pred.experiences.size + pred.education.size

            // Unsupported values: the value or a taxonomy alias must appear in the source.
            val fields = mutableListOf<String>()
            listOf(pred.fullName, pred.contactEmail, pred.phone, pred.location, pred.headline, pred.summary)
                .filter { it.isNotBlank() }.forEach { fields += it }
            pred.skills.filter { it.isNotBlank() }.forEach { fields += it }
            pred.experiences.forEach { expItem ->
                if (expItem.title.isNotBlank()) fields += expItem.title
                if (expItem.employer.isNotBlank()) fields += expItem.employer
            }
            pred.education.forEach { edu ->
                if (edu.institution.isNotBlank()) fields += edu.institution
                if (edu.credential.isNotBlank()) fields += edu.credential
            }
            totalFields += fields.size
            fields.forEach { value ->
                val supported = if (value in pred.skills) skillSupported(value, lines, case.text)
                else CvReconciler.findEvidence(value, lines, case.text) != null
                if (!supported) unsupportedFields++
            }
            if (output.failed) details += "${case.id}: ${output.failureMessage}"
            if (!output.nerCompleted) {
                details += "${case.id}: NER stage did not complete: " +
                    output.failureMessage.ifBlank { output.profile.diagnostics.lastOrNull().orEmpty() }
            }
            if (!output.domain.equals(case.expected.domain, ignoreCase = true)) {
                details += "${case.id}: domain expected ${case.expected.domain}, got ${output.domain.ifBlank { "none" }}"
            }
            if (name.contains("NER")) {
                val extraSkills = predictedSkills - expectedSkills
                if (extraSkills.isNotEmpty()) details += "${case.id}: extra skills $extraSkills"
                val extraEmployment = predictedEmployment - expectedEmployment
                if (extraEmployment.isNotEmpty()) details += "${case.id}: extra employment $extraEmployment"
                val extraEducation = predictedEducation - expectedEducation
                if (extraEducation.isNotEmpty()) details += "${case.id}: extra education $extraEducation"
            }
        }

        return BenchmarkMetrics(
            name = name,
            cases = cases.size,
            scalarPrecision = scalars.precision(),
            scalarRecall = scalars.recall(),
            entityPrecision = entities.precision(),
            entityRecall = entities.recall(),
            employmentPrecision = employment.precision(),
            employmentRecall = employment.recall(),
            educationPrecision = education.precision(),
            educationRecall = education.recall(),
            skillPrecision = skills.precision(),
            skillRecall = skills.recall(),
            datePrecision = dates.precision(),
            dateRecall = dates.recall(),
            domainAccuracy = if (cases.isEmpty()) 0.0 else domainCorrect.toDouble() / cases.size,
            duplicateRate = if (predictedItems == 0) 0.0 else duplicateItems.toDouble() / predictedItems,
            unsupportedFieldRate = if (totalFields == 0) 0.0 else unsupportedFields.toDouble() / totalFields,
            completeness = completeness.recall(),
            endToEndSuccessRate = if (cases.isEmpty()) 0.0 else success.toDouble() / cases.size,
            details = details,
        )
    }

    private fun apply(tally: Tally, expected: Set<String>, predicted: Set<String>) {
        tally.tp += expected.intersect(predicted).size
        tally.fp += (predicted - expected).size
        tally.fn += (expected - predicted).size
    }

    private fun dateTally(tally: Tally, expected: List<String>, predicted: List<String>) {
        val expCounts = expected.groupingBy { it }.eachCount()
        val predCounts = predicted.groupingBy { it }.eachCount()
        var tp = 0
        for ((value, count) in expCounts) {
            tp += minOf(count, predCounts[value] ?: 0)
        }
        tally.tp += tp
        tally.fn += expected.size - tp
        tally.fp += (predicted.size - tp).coerceAtLeast(0)
    }

    private fun duplicateExtras(values: List<String>): Int {
        val valid = values.filter { it.isNotBlank() }
        return valid.size - valid.toSet().size
    }

    private fun scalarKey(field: String, value: String): String = when (field) {
        "email" -> norm(value)
        "phone" -> value.filter(Char::isDigit)
        else -> norm(value)
    }

    private fun skillKey(value: String): String = CvSkillTaxonomy.normalize(value).lowercase(Locale.ROOT)

    private fun skillSupported(value: String, lines: List<StyledLine>, source: String): Boolean {
        val term = CvSkillTaxonomy.find(value)
        val candidates = buildList {
            add(value)
            add(CvSkillTaxonomy.normalize(value))
            if (term != null) {
                add(term.canonical)
                addAll(term.aliases)
            }
        }.filter { it.isNotBlank() }
        return candidates.any { CvReconciler.findEvidence(it, lines, source) != null }
    }

    private fun norm(value: String): String =
        value.trim().lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")

    private fun JsonObject.str(key: String): String = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()

    private fun JsonObject.strings(key: String): List<String> =
        (this[key] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()

    private fun JsonObject.objects(key: String): List<JsonObject> =
        (this[key] as? JsonArray)?.map { it.jsonObject } ?: emptyList()
}
