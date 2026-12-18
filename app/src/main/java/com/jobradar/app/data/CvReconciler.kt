package com.jobradar.app.data

import com.jobradar.core.match.CvSkillTaxonomy
import java.time.Year
import java.util.Locale

/** One disagreement between the Fast parser and NER. */
data class ReconciliationConflict(
    val field: String,
    val values: List<String>,
    val resolved: Boolean,
    val resolution: String,
)

data class ReconciliationResult(
    val profile: StructuredCvProfile,
    val conflicts: List<ReconciliationConflict>,
    val rejectedNerEntities: Int,
)

/**
 * Stage C: reconciles the Fast profile and the independent NER output against
 * the original CV text.
 *
 * Rules:
 * - NER entities need source evidence and enough confidence.
 * - Values are compared field by field, never concatenated.
 * - A disagreement is resolved only when the source supports one side.
 * - An unresolved disagreement keeps the first evidence-backed value and
 *   records both values with status CONFLICT.
 * - Missing values stay empty with status NOT_FOUND.
 */
object CvReconciler {

    const val PARSER_VERSION = "cv-sequential/1"
    private const val MIN_NER_CONFIDENCE = 0.55f

    internal data class SourceEvidence(val excerpt: String, val page: Int?)

    private data class Choice(
        val value: String,
        val status: FieldValidationStatus,
        val confidence: Float,
        val parsers: List<String>,
        val evidence: SourceEvidence?,
        val conflictValues: List<String> = emptyList(),
        val issue: String = "",
    )

    fun reconcile(
        lines: List<StyledLine>,
        rawText: String,
        fast: GoldParseResult,
        ner: NerAnalysis?,
    ): ReconciliationResult {
        val sourceText = rawText.ifBlank { lines.joinToString("\n") { it.text } }
        val evidence = mutableListOf<FieldProvenance>()
        val conflicts = mutableListOf<ReconciliationConflict>()
        val diagnostics = mutableListOf<String>()

        val allNer = if (ner?.completed == true) ner.entities else emptyList()
        val usableNer = allNer.filter { entity ->
            entity.confidence >= MIN_NER_CONFIDENCE &&
                entity.text.trim().length >= 2 &&
                findEvidence(entity.text, lines, sourceText) != null
        }
        val rejectedNer = allNer.size - usableNer.size
        val byLabel = usableNer.groupBy { it.label.uppercase(Locale.ROOT) }
        fun nerTop(label: String): NerEntity? =
            byLabel[label].orEmpty().maxByOrNull { it.confidence }
        fun nerAll(label: String): List<NerEntity> = byLabel[label].orEmpty()

        if (ner == null || !ner.completed) {
            val reason = ner?.failureReason?.takeIf { it.isNotBlank() }
                ?: "The second analysis stage did not run."
            diagnostics += "Degraded result: $reason Validation is incomplete."
        } else if (rejectedNer > 0) {
            diagnostics += "$rejectedNer NER entit(y/ies) had no source evidence or low confidence and were not used."
        }

        val fullName = choose(
            "fullName",
            fast.profile.fullName,
            nerTop("NAME")?.text.orEmpty(),
            nerTop("NAME")?.confidence,
            lines,
            sourceText,
            explicit = true,
        )
        val email = choose(
            "contactEmail",
            fast.profile.contactEmail,
            nerTop("EMAIL")?.text.orEmpty(),
            nerTop("EMAIL")?.confidence,
            lines,
            sourceText,
            explicit = true,
        )
        val phone = choose(
            "phone",
            fast.profile.phone,
            nerTop("PHONE")?.text.orEmpty(),
            nerTop("PHONE")?.confidence,
            lines,
            sourceText,
            explicit = true,
        )
        val location = choose(
            "location",
            fast.profile.location,
            nerTop("LOCATION")?.text.orEmpty(),
            nerTop("LOCATION")?.confidence,
            lines,
            sourceText,
            explicit = true,
        )
        val headline = choose(
            "headline",
            fast.profile.headline,
            "",
            null,
            lines,
            sourceText,
            explicit = false,
        )
        val summary = choose(
            "summary",
            fast.profile.summary,
            "",
            null,
            lines,
            sourceText,
            explicit = false,
        )
        val linkedin = choose(
            "linkedinUrl",
            fast.profile.linkedinUrl,
            "",
            null,
            lines,
            sourceText,
            explicit = true,
        )
        val github = choose(
            "githubUrl",
            fast.profile.githubUrl,
            "",
            null,
            lines,
            sourceText,
            explicit = true,
        )

        listOf(fullName, email, phone, location, headline, summary, linkedin, github)
            .zip(listOf(
                "fullName", "contactEmail", "phone", "location", "headline",
                "summary", "linkedinUrl", "githubUrl",
            ))
            .forEach { (choice, field) ->
                recordChoice(evidence, field, choice)
                if (choice.status == FieldValidationStatus.CONFLICT) {
                    conflicts += ReconciliationConflict(
                        field = field,
                        values = (listOf(choice.value) + choice.conflictValues).distinct(),
                        resolved = false,
                        resolution = "Kept the first evidence-backed value. Both values need review.",
                    )
                }
            }

        val experiences = reconcileExperiences(
            fast.profile.experiences,
            usableNer,
            ner?.relationships.orEmpty(),
            lines,
            sourceText,
            evidence,
            conflicts,
        )
        val education = reconcileEducation(
            fast.profile.education,
            usableNer,
            ner?.relationships.orEmpty(),
            lines,
            sourceText,
            evidence,
            conflicts,
        )
        val skillLists = reconcileSkills(
            fast.profile,
            usableNer,
            lines,
            sourceText,
            evidence,
        )
        val skills = skillLists.all
        val verifiedSkills = skillLists.verified
        val inferredSkills = skillLists.inferred
        val uncertainSkills = skillLists.uncertain
        val certifications = reconcileSimpleList(
            "certifications",
            fast.profile.certifications,
            nerAll("CERT").map { it.text to it.confidence },
            lines,
            sourceText,
            evidence,
        )
        val languages = reconcileSimpleList(
            "languages",
            fast.profile.languages,
            nerAll("LANGUAGE").map { it.text to it.confidence },
            lines,
            sourceText,
            evidence,
        )
        val memberships = fastOnlyList("memberships", fast.profile.memberships, lines, sourceText, evidence)
        val publications = fastOnlyList("publications", fast.profile.publications, lines, sourceText, evidence)
        val teaching = fastOnlyList("teaching", fast.profile.teaching, lines, sourceText, evidence)
        val research = fastOnlyList("research", fast.profile.research, lines, sourceText, evidence)
        val funding = fastOnlyList("funding", fast.profile.funding, lines, sourceText, evidence)
        val projects = fastOnlyList("projects", fast.profile.projects, lines, sourceText, evidence)
        val achievements = fastOnlyList("achievements", fast.profile.achievements, lines, sourceText, evidence)

        if (conflicts.any { !it.resolved }) {
            val count = conflicts.count { !it.resolved }
            diagnostics += "$count field conflict(s) need review. Conflicting values were kept separate."
        }
        if (education.any { it.institution.isBlank() || it.credential.isBlank() }) {
            diagnostics += "One or more education entries are incomplete. Check the credential and institution."
        }

        val canonical = fast.profile.copy(
            fullName = fullName.value,
            contactEmail = email.value,
            phone = phone.value,
            location = location.value,
            linkedinUrl = linkedin.value,
            githubUrl = github.value,
            headline = headline.value,
            summary = summary.value,
            experiences = experiences,
            education = education,
            skills = skills,
            verifiedSkills = verifiedSkills,
            inferredSkills = inferredSkills,
            uncertainSkills = uncertainSkills,
            certifications = certifications,
            languages = languages,
            memberships = memberships,
            publications = publications,
            teaching = teaching,
            research = research,
            funding = funding,
            projects = projects,
            achievements = achievements,
            diagnostics = (fast.profile.diagnostics + diagnostics).distinct(),
            provenance = evidence.toList(),
            parserVersion = PARSER_VERSION,
        )
        return ReconciliationResult(
            profile = canonical,
            conflicts = conflicts,
            rejectedNerEntities = rejectedNer,
        )
    }

    private fun choose(
        field: String,
        fastValue: String,
        nerValue: String,
        nerConfidence: Float?,
        lines: List<StyledLine>,
        sourceText: String,
        explicit: Boolean,
    ): Choice {
        val f = fastValue.trim()
        val n = nerValue.trim()
        val fSource = if (f.isNotBlank()) findEvidence(f, lines, sourceText) else null
        val nSource = if (n.isNotBlank()) findEvidence(n, lines, sourceText) else null

        if (f.isBlank() && n.isBlank()) {
            return Choice("", FieldValidationStatus.NOT_FOUND, 0f, emptyList(), null, issue = "Not found in the CV.")
        }
        if (f.isNotBlank() && n.isNotBlank() && normalizeValue(f) == normalizeValue(n)) {
            val supported = fSource != null || nSource != null
            val status = when {
                !supported -> FieldValidationStatus.NEEDS_REVIEW
                explicit -> FieldValidationStatus.VERIFIED
                else -> FieldValidationStatus.HIGH_CONFIDENCE
            }
            return Choice(
                value = f,
                status = status,
                confidence = if (supported) 0.95f else 0.5f,
                parsers = listOf("fast", "ner"),
                evidence = fSource ?: nSource,
                issue = if (supported) "" else "Both parsers agree, but no source line was found.",
            )
        }
        if (f.isNotBlank() && n.isNotBlank()) {
            return when {
                fSource != null && nSource == null -> Choice(
                    value = f,
                    status = FieldValidationStatus.VERIFIED,
                    confidence = 0.9f,
                    parsers = listOf("fast"),
                    evidence = fSource,
                    issue = "NER gave a different value without source evidence.",
                )
                fSource == null && nSource != null -> Choice(
                    value = n,
                    status = FieldValidationStatus.HIGH_CONFIDENCE,
                    confidence = 0.6f + 0.3f * (nerConfidence ?: 0.6f),
                    parsers = listOf("ner"),
                    evidence = nSource,
                    issue = "Fast parser gave a different value without source evidence.",
                )
                else -> Choice(
                    value = f,
                    status = FieldValidationStatus.CONFLICT,
                    confidence = 0.5f,
                    parsers = listOf("fast", "ner"),
                    evidence = fSource ?: nSource,
                    conflictValues = listOf(n),
                    issue = "Fast parser and NER disagree; the source supports both forms.",
                )
            }
        }
        if (f.isNotBlank()) {
            return when {
                fSource == null -> Choice(
                    value = f,
                    status = FieldValidationStatus.NEEDS_REVIEW,
                    confidence = 0.45f,
                    parsers = listOf("fast"),
                    evidence = null,
                    issue = "No matching source line was found.",
                )
                explicit -> Choice(
                    value = f,
                    status = FieldValidationStatus.VERIFIED,
                    confidence = 0.9f,
                    parsers = listOf("fast"),
                    evidence = fSource,
                )
                else -> Choice(
                    value = f,
                    status = FieldValidationStatus.HIGH_CONFIDENCE,
                    confidence = 0.82f,
                    parsers = listOf("fast"),
                    evidence = fSource,
                )
            }
        }
        return Choice(
            value = n,
            status = FieldValidationStatus.HIGH_CONFIDENCE,
            confidence = 0.6f + 0.3f * (nerConfidence ?: 0.6f),
            parsers = listOf("ner"),
            evidence = nSource,
        )
    }

    private fun recordChoice(evidence: MutableList<FieldProvenance>, field: String, choice: Choice) {
        evidence += FieldProvenance(
            field = field,
            page = choice.evidence?.page,
            section = "",
            pass = choice.parsers.joinToString("+"),
            origin = if (choice.evidence != null) FieldOrigin.EXPLICIT else FieldOrigin.INFERRED,
            value = choice.value,
            confidence = choice.confidence,
            validationStatus = choice.status,
            parsers = choice.parsers,
            evidence = choice.evidence?.excerpt.orEmpty(),
            conflictingValues = choice.conflictValues,
            issue = choice.issue,
            reconciliationStatus = when {
                choice.conflictValues.isNotEmpty() -> ReconciliationStatus.UNRESOLVED
                choice.parsers.size > 1 -> ReconciliationStatus.AGREED
                choice.parsers == listOf("fast") -> ReconciliationStatus.FAST_ONLY
                choice.parsers == listOf("ner") -> ReconciliationStatus.NER_ONLY
                choice.status == FieldValidationStatus.NEEDS_REVIEW ||
                    choice.status == FieldValidationStatus.NOT_FOUND ->
                    ReconciliationStatus.INSUFFICIENT_EVIDENCE
                else -> ReconciliationStatus.EVIDENCE_RESOLVED
            },
        )
    }

    private fun reconcileExperiences(
        fastExperiences: List<ExperienceEntry>,
        usableNer: List<NerEntity>,
        relationships: List<NerRelationship>,
        lines: List<StyledLine>,
        sourceText: String,
        evidence: MutableList<FieldProvenance>,
        conflicts: MutableList<ReconciliationConflict>,
    ): List<ExperienceEntry> {
        val supportedCompanies = usableNer.filter { it.label.equals("COMPANY", true) }
            .map { normalizeValue(it.text) }.toSet()
        val titleRelations = relationships.filter { it.type == "title_at_employer" }
        val out = mutableListOf<ExperienceEntry>()
        val parsersByIndex = mutableMapOf<Int, MutableSet<String>>()

        fastExperiences.forEachIndexed { index, entry ->
            var exp = entry
            val parsers = mutableSetOf("fast")
            if (exp.employer.isBlank() && exp.title.isNotBlank()) {
                val rel = titleRelations.firstOrNull {
                    compatibleText(it.targetText, exp.title) &&
                        normalizeValue(it.sourceText) in supportedCompanies &&
                        it.sourceText.trim().length >= 3
                }
                if (rel != null) {
                    exp = exp.copy(employer = rel.sourceText.trim())
                    parsers += "ner"
                }
            }
            out += exp
            parsersByIndex[index] = parsers
        }

        for (rel in titleRelations) {
            if (normalizeValue(rel.sourceText) !in supportedCompanies) continue
            if (rel.sourceText.trim().length < 3) continue
            val titleMatch = out.indexOfFirst { compatibleText(it.title, rel.targetText) }
            val employerMatch = out.indexOfFirst {
                it.employer.isNotBlank() && compatibleText(it.employer, rel.sourceText)
            }
            if (titleMatch >= 0 || employerMatch >= 0) {
                if (titleMatch >= 0 && titleMatch == employerMatch) {
                    parsersByIndex.getOrPut(titleMatch) { mutableSetOf("fast") } += "ner"
                } else {
                    conflicts += ReconciliationConflict(
                        field = "experiences",
                        values = listOf("${rel.targetText.trim()} at ${rel.sourceText.trim()}"),
                        resolved = false,
                        resolution = "NER paired a title and employer that do not match a Fast entry. No new role was added.",
                    )
                }
                continue
            }
            out += ExperienceEntry(title = rel.targetText.trim(), employer = rel.sourceText.trim())
            parsersByIndex[out.lastIndex] = mutableSetOf("ner")
        }

        val nowYear = Year.now().value
        out.forEachIndexed { index, exp ->
            val parsers = parsersByIndex[index].orEmpty().ifEmpty { setOf("fast") }.toList()
            val dateProblem = dateIssue(exp.startYm, exp.endYm, nowYear)
            if (dateProblem != null && (exp.startYm.isNotBlank() || exp.endYm.isNotBlank())) {
                val rawRange = listOf(exp.startYm, exp.endYm).filter { it.isNotBlank() }.joinToString(" - ")
                evidence += FieldProvenance(
                    field = "experiences[$index].dates",
                    page = findEvidence(exp.employer.ifBlank { exp.title }, lines, sourceText)?.page,
                    pass = parsers.joinToString("+"),
                    origin = FieldOrigin.EXPLICIT,
                    value = rawRange,
                    confidence = 0.35f,
                    validationStatus = FieldValidationStatus.NEEDS_REVIEW,
                    parsers = parsers,
                    evidence = findEvidence(rawRange, lines, sourceText)?.excerpt.orEmpty(),
                    issue = dateProblem,
                )
                conflicts += ReconciliationConflict(
                    field = "experiences[$index].dates",
                    values = listOf(rawRange),
                    resolved = false,
                    resolution = "$dateProblem The dates were cleared from the canonical entry.",
                )
            }
            recordValue(
                evidence, "experiences[$index].title", exp.title, lines, sourceText, parsers,
                preferredStatus = if (parsers.contains("ner") && !parsers.contains("fast")) {
                    FieldValidationStatus.HIGH_CONFIDENCE
                } else null,
            )
            recordValue(
                evidence, "experiences[$index].employer", exp.employer, lines, sourceText, parsers,
                preferredStatus = if (parsers.contains("ner") && !parsers.contains("fast")) {
                    FieldValidationStatus.HIGH_CONFIDENCE
                } else null,
            )
            val safeRange = if (dateProblem == null) exp.dateRange else ""
            recordValue(
                evidence, "experiences[$index].dates", safeRange, lines, sourceText, parsers,
                preferredStatus = if (dateProblem != null) FieldValidationStatus.NEEDS_REVIEW else null,
                issue = dateProblem.orEmpty(),
            )
        }

        // Canonical entries never keep dates that failed validation.
        return out.mapIndexed { index, exp ->
            val problem = dateIssue(exp.startYm, exp.endYm, nowYear)
            if (problem == null) exp else exp.copy(startYm = "", endYm = "")
        }
    }

    private fun reconcileEducation(
        fastEducation: List<EducationEntry>,
        usableNer: List<NerEntity>,
        relationships: List<NerRelationship>,
        lines: List<StyledLine>,
        sourceText: String,
        evidence: MutableList<FieldProvenance>,
        conflicts: MutableList<ReconciliationConflict>,
    ): List<EducationEntry> {
        val supportedInstitutions = usableNer.filter { it.label.equals("INSTITUTION", true) }
            .map { normalizeValue(it.text) }.toSet()
        val degreeRelations = relationships.filter { it.type == "degree_at_institution" }
        val out = mutableListOf<EducationEntry>()
        val parsersByIndex = mutableMapOf<Int, MutableSet<String>>()

        fastEducation.forEachIndexed { index, entry ->
            var edu = entry
            val parsers = mutableSetOf("fast")
            if (edu.institution.isBlank() && edu.credential.isNotBlank()) {
                val rel = degreeRelations.firstOrNull {
                    compatibleText(it.targetText, edu.credential) &&
                        normalizeValue(it.sourceText) in supportedInstitutions
                }
                if (rel != null) {
                    edu = edu.copy(institution = rel.sourceText.trim())
                    parsers += "ner"
                }
            }
            out += edu
            parsersByIndex[index] = parsers
        }

        for (rel in degreeRelations) {
            if (normalizeValue(rel.sourceText) !in supportedInstitutions) continue
            val match = out.indexOfFirst {
                compatibleText(it.institution, rel.sourceText) &&
                    compatibleText(it.credential, rel.targetText)
            }
            if (match >= 0) {
                parsersByIndex.getOrPut(match) { mutableSetOf("fast") } += "ner"
                continue
            }
            // A partial NER institution or degree that overlaps a Fast entry
            // is not a new qualification.
            val overlaps = out.any {
                (it.institution.isNotBlank() && compatibleText(it.institution, rel.sourceText)) ||
                    (it.credential.isNotBlank() && compatibleText(it.credential, rel.targetText))
            }
            if (overlaps) continue
            out += EducationEntry(
                institution = rel.sourceText.trim(),
                credential = rel.targetText.trim(),
            )
            parsersByIndex[out.lastIndex] = mutableSetOf("ner")
        }

        // A supported degree with no institution relation is kept, but it is
        // intentionally incomplete and marked for review.
        for (degree in usableNer.filter { it.label.equals("DEGREE", true) }) {
            val known = degreeRelations.any { compatibleText(it.targetText, degree.text) }
            val exists = out.any { compatibleText(it.credential, degree.text) }
            if (!known && !exists) {
                out += EducationEntry(credential = degree.text.trim())
                parsersByIndex[out.lastIndex] = mutableSetOf("ner")
            }
        }

        val nowYear = Year.now().value
        out.forEachIndexed { index, edu ->
            val parsers = parsersByIndex[index].orEmpty().ifEmpty { setOf("fast") }.toList()
            val dateProblem = dateIssue(edu.startYm, edu.endYm, nowYear)
            if (dateProblem != null && (edu.startYm.isNotBlank() || edu.endYm.isNotBlank())) {
                val rawRange = listOf(edu.startYm, edu.endYm).filter { it.isNotBlank() }.joinToString(" - ")
                evidence += FieldProvenance(
                    field = "education[$index].dates",
                    page = findEvidence(edu.institution.ifBlank { edu.credential }, lines, sourceText)?.page,
                    pass = parsers.joinToString("+"),
                    origin = FieldOrigin.EXPLICIT,
                    value = rawRange,
                    confidence = 0.35f,
                    validationStatus = FieldValidationStatus.NEEDS_REVIEW,
                    parsers = parsers,
                    evidence = findEvidence(rawRange, lines, sourceText)?.excerpt.orEmpty(),
                    issue = dateProblem,
                )
                conflicts += ReconciliationConflict(
                    field = "education[$index].dates",
                    values = listOf(rawRange),
                    resolved = false,
                    resolution = "$dateProblem The dates were cleared from the canonical entry.",
                )
            }
            val preferred = when {
                dateProblem != null -> FieldValidationStatus.NEEDS_REVIEW
                parsers.contains("ner") && !parsers.contains("fast") -> FieldValidationStatus.HIGH_CONFIDENCE
                else -> null
            }
            recordValue(
                evidence, "education[$index].institution", edu.institution, lines, sourceText, parsers,
                preferredStatus = if (edu.institution.isBlank()) FieldValidationStatus.NEEDS_REVIEW else preferred,
                issue = if (edu.institution.isBlank()) "Institution was not found for this qualification." else "",
            )
            recordValue(
                evidence, "education[$index].credential", edu.credential, lines, sourceText, parsers,
                preferredStatus = if (edu.credential.isBlank()) FieldValidationStatus.NEEDS_REVIEW else preferred,
                issue = if (edu.credential.isBlank()) "Qualification was not found for this institution." else "",
            )
            val safeRange = if (dateProblem == null) edu.dateRange else ""
            recordValue(
                evidence, "education[$index].dates", safeRange, lines, sourceText, parsers,
                preferredStatus = if (dateProblem != null) FieldValidationStatus.NEEDS_REVIEW else null,
                issue = dateProblem.orEmpty(),
            )
        }

        val deduped = linkedMapOf<String, EducationEntry>()
        for (entry in out) {
            val key = normalizeValue("${entry.institution}|${entry.credential}")
            val existing = deduped[key]
            if (existing == null) {
                deduped[key] = entry
            } else {
                val existingDates = "${existing.startYm}|${existing.endYm}".trim('|')
                val newDates = "${entry.startYm}|${entry.endYm}".trim('|')
                if (existingDates.isNotBlank() && newDates.isNotBlank() &&
                    normalizeValue(existingDates) != normalizeValue(newDates)
                ) {
                    conflicts += ReconciliationConflict(
                        field = "education[$key].dates",
                        values = listOf(existingDates, newDates),
                        resolved = false,
                        resolution = "Kept the first date range. Both values need review.",
                    )
                }
                deduped[key] = existing.copy(
                    startYm = existing.startYm.ifBlank { entry.startYm },
                    endYm = existing.endYm.ifBlank { entry.endYm },
                )
            }
        }
        return deduped.values.mapIndexed { index, edu ->
            val problem = dateIssue(edu.startYm, edu.endYm, nowYear)
            if (problem == null) edu else edu.copy(startYm = "", endYm = "")
        }
    }

    private data class SkillLists(
        val all: List<String>,
        val verified: List<String>,
        val inferred: List<String>,
        val uncertain: List<String>,
    )

    private fun reconcileSkills(
        fastProfile: StructuredCvProfile,
        usableNer: List<NerEntity>,
        lines: List<StyledLine>,
        sourceText: String,
        evidence: MutableList<FieldProvenance>,
    ): SkillLists {
        val allOut = mutableListOf<String>()
        val verifiedOut = mutableListOf<String>()
        val inferredOut = mutableListOf<String>()
        val uncertainOut = mutableListOf<String>()
        val fastSkills = fastProfile.skills
        data class Acc(
            val canonical: String,
            val parsers: MutableSet<String>,
            val nerConfidence: Float?,
            var source: SourceEvidence?,
            var raw: String,
        )
        val acc = linkedMapOf<String, Acc>()
        val nerSkills = usableNer.filter { it.label.equals("SKILL", true) }
        val blockedLanguages = usableNer.filter { it.label.equals("LANGUAGE", true) }
            .map { normalizeValue(it.text) }.toSet()
        val blockedEducation = buildList {
            usableNer
                .filter { it.label.equals("DEGREE", true) || it.label.equals("FIELD", true) || it.label.equals("INSTITUTION", true) }
                .mapTo(this) { normalizeValue(it.text) }
            fastProfile.education.forEach { entry ->
                if (entry.institution.isNotBlank()) add(normalizeValue(entry.institution))
                if (entry.credential.isNotBlank()) add(normalizeValue(entry.credential))
            }
        }.filter { it.isNotBlank() }

        for (raw in fastSkills) {
            val canonical = CvSkillTaxonomy.normalize(raw)
            if (canonical.isBlank()) continue
            val key = canonical.lowercase(Locale.ROOT)
            val source = findSkillEvidence(raw, canonical, lines, sourceText)
            val existing = acc[key]
            if (existing == null) {
                acc[key] = Acc(canonical, mutableSetOf("fast"), null, source, raw)
            } else {
                existing.parsers += "fast"
                if (existing.source == null) existing.source = source
            }
        }
        for (entity in nerSkills) {
            val raw = entity.text.trim()
            if (raw.length < 2 || entity.confidence < 0.60f) continue
            val words = raw.split(Regex("""\s+""")).filter { it.isNotBlank() }
            val exactTerm = CvSkillTaxonomy.find(raw)
            val concepts = CvSkillTaxonomy.conceptsIn(raw)
            val canonical = when {
                exactTerm != null -> exactTerm.canonical
                concepts.size == 1 && words.size <= concepts.first().canonical.split(Regex("""\s+""")).size + 2 ->
                    concepts.first().canonical
                else -> raw
            }
            val keyNorm = normalizeValue(canonical)
            val rawNorm = normalizeValue(raw)
            // A language or a degree name is not a skill, even when the NER
            // label says SKILL. Single unknown words are also rejected.
            if (keyNorm in blockedLanguages || rawNorm in blockedLanguages) continue
            if (blockedEducation.any { it.contains(keyNorm) || it.contains(rawNorm) }) continue
            if (exactTerm == null && concepts.isEmpty()) {
                if (words.size < 2 || entity.confidence < 0.75f) continue
            }
            val source = findSkillEvidence(raw, canonical, lines, sourceText) ?: continue
            val key = canonical.lowercase(Locale.ROOT)
            val existing = acc[key]
            if (existing == null) {
                acc[key] = Acc(canonical, mutableSetOf("ner"), entity.confidence, source, raw)
            } else {
                existing.parsers += "ner"
                if (existing.source == null) existing.source = source
            }
        }

        acc.values.forEachIndexed { index, item ->
            val parsers = item.parsers.toList()
            val supported = item.source != null
            val status = when {
                !supported && "fast" in item.parsers -> FieldValidationStatus.NEEDS_REVIEW
                "fast" in item.parsers -> FieldValidationStatus.VERIFIED
                supported -> FieldValidationStatus.HIGH_CONFIDENCE
                else -> FieldValidationStatus.NEEDS_REVIEW
            }
            val confidence = when {
                !supported && "ner" in item.parsers -> 0.3f
                !supported -> 0.45f
                "fast" in parsers && "ner" in parsers -> 0.95f
                "fast" in parsers -> 0.9f
                else -> 0.6f + 0.3f * (item.nerConfidence ?: 0.6f)
            }
            evidence += FieldProvenance(
                field = "skills[$index]",
                page = item.source?.page,
                section = "skills",
                pass = parsers.joinToString("+"),
                origin = if (supported) FieldOrigin.EXPLICIT else FieldOrigin.INFERRED,
                value = item.canonical,
                confidence = confidence,
                validationStatus = status,
                parsers = parsers,
                reconciliationStatus = when {
                    "fast" in parsers && "ner" in parsers -> ReconciliationStatus.AGREED
                    "fast" in parsers -> ReconciliationStatus.FAST_ONLY
                    "ner" in parsers -> ReconciliationStatus.NER_ONLY
                    else -> ReconciliationStatus.INSUFFICIENT_EVIDENCE
                },
                evidence = item.source?.excerpt.orEmpty().ifBlank { item.raw },
                issue = when {
                    !supported && "ner" in parsers -> "No source evidence was found; not added to the profile."
                    !supported -> "No matching source line was found."
                    else -> ""
                },
            )
            // NER-only skills without source evidence are not accepted.
            if (supported || "fast" in parsers) {
                allOut += item.canonical
                when {
                    "fast" in parsers -> verifiedOut += item.canonical
                    supported -> inferredOut += item.canonical
                    else -> uncertainOut += item.canonical
                }
                if (!supported) uncertainOut += item.canonical
            }
        }
        return SkillLists(
            all = allOut.distinctBy { it.lowercase(Locale.ROOT) },
            verified = verifiedOut.distinctBy { it.lowercase(Locale.ROOT) },
            inferred = inferredOut.distinctBy { it.lowercase(Locale.ROOT) },
            uncertain = uncertainOut.distinctBy { it.lowercase(Locale.ROOT) },
        )
    }

    private fun reconcileSimpleList(
        field: String,
        fastValues: List<String>,
        nerValues: List<Pair<String, Float>>,
        lines: List<StyledLine>,
        sourceText: String,
        evidence: MutableList<FieldProvenance>,
    ): List<String> {
        val merged = linkedMapOf<String, Pair<String, Pair<MutableSet<String>, SourceEvidence?>>>()
        fun add(raw: String, parser: String) {
            val value = raw.trim().replace(Regex("""\s+"""), " ")
            if (value.length < 2) return
            val key = value.lowercase(Locale.ROOT)
            val source = findEvidence(value, lines, sourceText)
            if (parser == "ner" && source == null) return
            val existing = merged[key]
            if (existing == null) {
                merged[key] = value to (mutableSetOf(parser) to source)
            } else {
                existing.second.first += parser
                if (existing.second.second == null) {
                    merged[key] = existing.first to (existing.second.first to source)
                }
            }
        }
        fastValues.forEach { add(it, "fast") }
        nerValues.forEach { add(it.first, "ner") }

        val out = mutableListOf<String>()
        merged.values.forEachIndexed { index, (value, details) ->
            val parsers = details.first.toList()
            val source = details.second
            evidence += FieldProvenance(
                field = "$field[$index]",
                page = source?.page,
                section = field,
                pass = parsers.joinToString("+"),
                origin = if (source != null) FieldOrigin.EXPLICIT else FieldOrigin.INFERRED,
                value = value,
                confidence = if (source != null) 0.9f else 0.45f,
                validationStatus = if (source != null) FieldValidationStatus.VERIFIED else FieldValidationStatus.NEEDS_REVIEW,
                parsers = parsers,
                evidence = source?.excerpt.orEmpty(),
                issue = if (source == null) "No matching source line was found." else "",
            )
            out += value
        }
        return out
    }

    private fun fastOnlyList(
        field: String,
        values: List<String>,
        lines: List<StyledLine>,
        sourceText: String,
        evidence: MutableList<FieldProvenance>,
    ): List<String> {
        val out = values.map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase(Locale.ROOT) }
        out.forEachIndexed { index, value ->
            recordValue(evidence, "$field[$index]", value, lines, sourceText, listOf("fast"))
        }
        return out
    }

    private fun recordValue(
        evidence: MutableList<FieldProvenance>,
        field: String,
        value: String,
        lines: List<StyledLine>,
        sourceText: String,
        parsers: List<String>,
        preferredStatus: FieldValidationStatus? = null,
        issue: String = "",
    ) {
        val tidy = value.trim()
        val source = if (tidy.isNotBlank()) findEvidence(tidy, lines, sourceText) else null
        val status = when {
            tidy.isBlank() -> FieldValidationStatus.NOT_FOUND
            preferredStatus != null -> preferredStatus
            source == null -> FieldValidationStatus.NEEDS_REVIEW
            "ner" in parsers && "fast" !in parsers -> FieldValidationStatus.HIGH_CONFIDENCE
            else -> FieldValidationStatus.VERIFIED
        }
        val confidence = when (status) {
            FieldValidationStatus.VERIFIED -> 0.9f
            FieldValidationStatus.HIGH_CONFIDENCE -> 0.8f
            FieldValidationStatus.NEEDS_REVIEW -> 0.45f
            FieldValidationStatus.CONFLICT -> 0.5f
            FieldValidationStatus.NOT_FOUND -> 0f
        }
        evidence += FieldProvenance(
            field = field,
            page = source?.page,
            section = "",
            pass = parsers.joinToString("+"),
            origin = if (source != null) FieldOrigin.EXPLICIT else FieldOrigin.INFERRED,
            value = tidy,
            confidence = confidence,
            validationStatus = status,
            parsers = parsers,
            reconciliationStatus = when {
                tidy.isBlank() -> ReconciliationStatus.INSUFFICIENT_EVIDENCE
                parsers.size > 1 && source != null -> ReconciliationStatus.AGREED
                parsers == listOf("fast") -> ReconciliationStatus.FAST_ONLY
                parsers == listOf("ner") -> ReconciliationStatus.NER_ONLY
                source == null -> ReconciliationStatus.INSUFFICIENT_EVIDENCE
                else -> ReconciliationStatus.EVIDENCE_RESOLVED
            },
            evidence = source?.excerpt.orEmpty(),
            issue = issue.ifBlank {
                when {
                    tidy.isBlank() -> "Not found in the CV."
                    source == null -> "No matching source line was found."
                    else -> ""
                }
            },
        )
    }

    private fun findSkillEvidence(
        raw: String,
        canonical: String,
        lines: List<StyledLine>,
        sourceText: String,
    ): SourceEvidence? {
        val term = CvSkillTaxonomy.find(raw) ?: CvSkillTaxonomy.find(canonical)
        val candidates = buildList {
            add(raw)
            add(canonical)
            if (term != null) {
                add(term.canonical)
                addAll(term.aliases)
            }
        }.filter { it.isNotBlank() }.distinctBy { it.lowercase(Locale.ROOT) }
        for (candidate in candidates) {
            findEvidence(candidate, lines, sourceText)?.let { return it }
        }
        return null
    }

    internal fun findEvidence(
        value: String,
        lines: List<StyledLine>,
        fullText: String = lines.joinToString("\n") { it.text },
    ): SourceEvidence? {
        val needle = normalizeForMatch(value)
        if (needle.isEmpty()) return null
        for (line in lines) {
            if (containsNeedle(normalizeForMatch(line.text), needle)) {
                return SourceEvidence(line.text.trim().take(180), line.page)
            }
        }
        if (containsNeedle(normalizeForMatch(fullText), needle)) {
            val anchor = normalizeForMatch(value.trim().split(Regex("""\s+""")).take(4).joinToString(" "))
            val anchorLine = lines.firstOrNull { containsNeedle(normalizeForMatch(it.text), anchor) }
            return SourceEvidence(value.trim().replace(Regex("""\s+"""), " ").take(180), anchorLine?.page)
        }
        return null
    }

    private fun containsNeedle(haystack: String, needle: String): Boolean {
        if (needle.isEmpty()) return false
        if (needle.length <= 3 && needle.all { it.isLetterOrDigit() }) {
            return Regex("""(?<![a-z0-9])${Regex.escape(needle)}(?![a-z0-9])""").containsMatchIn(haystack)
        }
        return haystack.contains(needle)
    }

    private fun normalizeValue(value: String): String =
        value.trim().lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")

    /** Equal strings, or one whole name is a shortened form of the other. */
    private fun compatibleText(a: String, b: String): Boolean {
        val x = normalizeValue(a)
        val y = normalizeValue(b)
        if (x.isBlank() || y.isBlank()) return false
        if (x == y) return true
        if (minOf(x.length, y.length) < 3) return false
        return x.contains(y) || y.contains(x)
    }

    private fun normalizeForMatch(value: String): String =
        value.lowercase(Locale.ROOT)
            .replace(Regex("""[^a-z0-9+#]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    internal fun dateIssue(start: String, end: String, nowYear: Int = Year.now().value): String? {
        val s = start.trim()
        val e = end.trim()
        if (s.isBlank() && e.isBlank()) return null
        val sy = yearOf(s)
        val ey = yearOf(e)
        val openEnded = e.lowercase(Locale.ROOT) in setOf(
            "present", "current", "now", "ongoing", "heute", "actualidad", "actuel", "maintenant",
        )
        if (s.isNotBlank() && (sy == null || sy !in 1950..(nowYear + 1))) {
            return "Start date is not a valid year."
        }
        if (e.isNotBlank() && !openEnded && (ey == null || ey !in 1950..(nowYear + 1))) {
            return "End date is not a valid year."
        }
        if (sy != null && ey != null && !openEnded && ey < sy) {
            return "Start date is after the end date."
        }
        return null
    }

    private fun yearOf(value: String): Int? =
        Regex("""\b(19|20)\d{2}\b""").find(value)?.value?.toIntOrNull()
}
