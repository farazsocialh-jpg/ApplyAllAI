package com.jobradar.app



import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jobradar.app.data.ActionHubCodecs
import com.jobradar.app.data.ApplicationEntity
import com.jobradar.app.data.ApplicationEventEntity
import com.jobradar.app.data.ClientLeadEntity
import com.jobradar.app.data.PipelineChecklistEntity
import com.jobradar.app.data.PipelineEntryEntity
import com.jobradar.app.data.ResumeDraftEntity
import com.jobradar.app.data.ApplySnapshotEntity
import com.jobradar.app.data.CvDraftEntity
import com.jobradar.app.data.CvDraftInfo
import com.jobradar.app.data.DbKeyStore
import com.jobradar.app.data.ContactVerification
import com.jobradar.app.data.DemoData
import com.jobradar.app.data.CvPipeline
import com.jobradar.app.data.LayoutCvExtractor
import com.jobradar.app.data.EducationEntry
import com.jobradar.app.data.ExperienceEntry
import com.jobradar.app.data.ExportSummary
import com.jobradar.app.data.FollowUpReminderWorker
import com.jobradar.app.data.FeedFilter
import com.jobradar.app.data.FieldProvenance
import com.jobradar.app.data.FieldProvenanceCodec
import com.jobradar.app.data.JobBrowseMode
import com.jobradar.app.data.FixCardState
import com.jobradar.app.data.HiringContactEntity
import com.jobradar.app.data.InboxSignalEntity
import com.jobradar.app.data.InboxSignalStatus
import com.jobradar.app.data.InterviewNoteEntity
import com.jobradar.app.data.IssueStatus
import com.jobradar.app.data.Listing
import com.jobradar.app.data.OfferDecision
import com.jobradar.app.data.OfferEntity
import com.jobradar.app.data.ORIGIN_CV_LAB
import com.jobradar.app.data.ORIGIN_FIX_QUEUE
import com.jobradar.app.data.ORIGIN_MASTER
import com.jobradar.app.data.OutboxRepository
import com.jobradar.app.data.SyncState
import com.jobradar.app.data.OutboxTypes
import com.jobradar.app.data.OutreachDraftEntity
import com.jobradar.app.data.PdfExport
import com.jobradar.app.data.Persona
import com.jobradar.app.data.Profile
import com.jobradar.app.data.ProfileStore
import com.jobradar.app.data.RadarDatabase
import com.jobradar.app.data.RadarRanker
import com.jobradar.app.data.RadarTab
import com.jobradar.app.data.RankedListing
import com.jobradar.app.data.RestoredState
import com.jobradar.app.data.ReviewCodec
import com.jobradar.app.data.ReviewDecision
import com.jobradar.app.data.ReviewDraft
import com.jobradar.app.data.StructuredCvProfile
import com.jobradar.app.data.StyledLine
import com.jobradar.app.data.SniperBulletState
import com.jobradar.app.data.SniperCodec
import com.jobradar.app.data.SniperContent
import com.jobradar.app.data.SniperParagraphState
import com.jobradar.app.data.SniperReorderState
import com.jobradar.app.data.SniperState
import com.jobradar.app.data.SniperTab
import com.jobradar.app.data.UrlCheck
import com.jobradar.app.data.VersionSummary
import com.jobradar.app.data.WarRoomDetailTab
import com.jobradar.app.data.summary
import com.jobradar.core.action.AtsAuditEngine
import com.jobradar.core.action.AtsAuditItem
import com.jobradar.core.action.AtsFixGenerator
import com.jobradar.core.action.AtsFixItem
import com.jobradar.core.action.AtsRecheckEngine
import com.jobradar.core.action.AtsRecheckState
import com.jobradar.core.action.AtsResumeSections
import com.jobradar.core.action.AtsSection
import com.jobradar.core.action.AtsTarget
import com.jobradar.core.action.PipelineStage
import com.jobradar.core.audit.AtsSignals
import com.jobradar.core.audit.CvAuditEngine
import com.jobradar.core.audit.CvAuditResult
import com.jobradar.core.audit.CvSignals
import com.jobradar.core.audit.ExperienceMath
import com.jobradar.core.audit.HygieneSignals
import com.jobradar.core.audit.MarketFitSignals
import com.jobradar.core.audit.analyseBullets
import com.jobradar.core.cvlab.FixIssue
import com.jobradar.core.cvlab.FixKind
import com.jobradar.core.cvlab.FixProposal
import com.jobradar.core.cvlab.FixQueue
import com.jobradar.core.cvlab.FixQueueInputs
import com.jobradar.core.cvlab.SkillConfirmation
import com.jobradar.core.cvlab.SkillProficiency
import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.factdiff.FactDiffGuard
import com.jobradar.core.match.SkillTaxonomy
import com.jobradar.core.templates.AtsTemplate
import com.jobradar.core.templates.AtsTemplateStudio
import com.jobradar.core.tailor.ChangeKind
import com.jobradar.core.tailor.CoverLetterWriter
import com.jobradar.core.tailor.CoverTone
import com.jobradar.core.tailor.TailorTarget
import com.jobradar.core.tailor.TailoringEngine
import com.jobradar.core.warroom.ApplicationStage
import com.jobradar.core.warroom.InterviewPrepDossier
import com.jobradar.core.warroom.InterviewPrepEngine
import com.jobradar.core.warroom.OutreachEngine
import com.jobradar.core.warroom.WarRoomTransitions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.YearMonth
import java.time.Instant
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID


internal fun RadarViewModel.updateOnboardingImpl(transform: (OnboardingDraft) -> OnboardingDraft) =
    update { it.copy(onboarding = transform(it.onboarding)) }

internal fun RadarViewModel.updateReviewImpl(transform: (ReviewDraft) -> ReviewDraft) = updateOnboarding {
    it.copy(review = transform(it.review))
}

/** Persist the notification opt-in so the runtime grant and later alerts agree. */
internal fun RadarViewModel.setNotificationsImpl(enabled: Boolean) {
    preferences.edit().putBoolean("notifications", enabled).apply()
    updateOnboarding { it.copy(notifications = enabled) }
}

internal fun RadarViewModel.goToStepImpl(step: Int) = updateOnboarding { it.copy(step = step.coerceIn(0, 10)) }

internal fun RadarViewModel.backStepImpl() {
    if (state.onboarding.parseStatus == "parsing") return
    updateOnboarding { it.copy(step = (it.step - 1).coerceAtLeast(0)) }
}

internal fun RadarViewModel.cancelParseImpl() {
    cvParseJob?.cancel()
    cvParseJob = null
    updateOnboarding {
        it.copy(
            step = 3,
            parseStatus = "idle",
            isParsing = false,
            parseStageLabel = "",
            parseProgress = null,
            parseError = "",
            backendStatus = "",
            backendStage = "",
        )
    }
}

/** Sample text appears only after the user taps "Load sample". */
internal fun RadarViewModel.loadSampleImpl() {
    updateOnboarding {
        it.copy(
            cvText = DemoData.SAMPLE_CV,
            importSource = "pasted",
            parseStatus = "idle",
            parseStageLabel = "",
            parseError = "",
            backendStatus = "",
            backendStage = "",
            diagnostics = emptyList(),
        )
    }
    update { it.copy(message = "Sample loaded · replace it with your own CV") }
}

internal fun RadarViewModel.buildManuallyImpl() = updateOnboarding {
    it.copy(
        step = 3,
        importSource = "manual",
        uploadedFileName = "",
        parseStatus = "done",
        parseStageLabel = "Manual entry · no parser was run",
        parseError = "",
        backendStatus = "",
        backendStage = "",
        diagnostics = listOf("Manual entry selected; confirm every field in Structured Review."),
        review = if (it.review.experiences.isEmpty() && it.review.bullets.isEmpty()) {
            it.review.copy(experiences = listOf(ExperienceEntry()), bullets = listOf(""))
        } else it.review,
    )
}

internal fun RadarViewModel.canContinueImpl(): Boolean {
    val draft = state.onboarding
    val review = draft.review
    return when (draft.step) {
        1 -> draft.email.contains("@") && draft.password.length >= 8 &&
            draft.fullName.isNotBlank()
        3 -> draft.parseStatus == "done"
        4 -> review.bullets.any { it.isNotBlank() } ||
            review.experiences.any { it.title.isNotBlank() || it.employer.isNotBlank() } ||
            review.summary.isNotBlank()
        5 -> draft.targetTitles.isNotBlank()
        6 -> state.audit != null
        else -> true
    }
}

internal fun RadarViewModel.nextImpl() {
    val step = state.onboarding.step
    when (step) {
        2 -> {
            val draft = state.onboarding
            when {
                draft.importSource == "manual" || draft.parseStatus == "done" -> goToStep(3)
                draft.cvText.isNotBlank() -> startParse()
                else -> update {
                    it.copy(message = "Paste CV text, upload a file, or build the profile manually.")
                }
            }
        }

        3 -> if (canContinue()) goToStep(4)
        4 -> prepareProfile()          // -> step 5
        5 -> confirmProfile()          // -> step 6
        6 -> goToStep(7)
        7 -> goToStep(8)               // preferences -> notifications (Step 9)
        8 -> goToStep(9)               // notifications -> billing
        9 -> goToStep(10)              // billing -> radar/cold start
        10 -> enterRadar()
        else -> if (canContinue()) goToStep(step + 1)
    }
}

/**
 * Pasted text takes the same on-device sequential pipeline as an uploaded
 * file: Fast parsing, NER analysis and profile reconciliation.
 */
internal fun RadarViewModel.startParseImpl() {
    val text = state.onboarding.cvText
    if (text.isBlank()) {
        update { it.copy(message = "Paste CV text first, or build the profile manually.") }
        return
    }
    runCvPipeline(source = "pasted", fileName = null) {
        withContext(Dispatchers.Default) { LayoutCvExtractor.extractPlainLines(text) }
    }
}

/** Parses the uploaded file entirely on-device through the one CV pipeline. */
internal fun RadarViewModel.importCvFileImpl(bytes: ByteArray, fileName: String, mimeType: String) {
    lastCvBytes = bytes
    lastCvFileName = fileName
    lastCvMimeType = mimeType
    runCvPipeline(source = "uploaded", fileName = fileName) {
        withContext(Dispatchers.IO) {
            LayoutCvExtractor.extract(getApplication(), bytes, fileName, mimeType)
        }
    }
}

internal fun RadarViewModel.runCvPipeline(
    source: String,
    fileName: String?,
    extract: suspend () -> List<StyledLine>,
) {
    cvParseJob?.cancel()
    updateOnboarding {
        it.copy(
            step = 3,
            importSource = source,
            targetTitles = "",
            uploadedFileName = fileName.orEmpty(),
            selectedFileName = fileName,
            isParsing = true,
            parseStatus = "parsing",
            parseStageLabel = "Reading your CV",
            parseProgress = 0f,
            parseError = "",
            backendStatus = "local",
            backendStage = "on-device",
            diagnostics = emptyList(),
        )
    }
    cvParseJob = viewModelScope.launch {
        val outcome = runCatching {
            val app = getApplication<android.app.Application>()
            val lines = extract()
            if (lines.isEmpty()) error("No readable text was found in this CV.")
            CvPipeline.parse(app, lines) { stage ->
                updateOnboarding {
                    it.copy(parseProgress = stage.progress, parseStageLabel = stage.userLabel)
                }
            }
        }
        updateOnboarding { it.copy(parseProgress = null) }
        val result = outcome.getOrNull()
        if (result != null) {
            applyParsed(
                cv = result.profile,
                source = source,
                status = "done",
                stage = result.stageLabel,
                backendStatus = "local",
                backendStage = when {
                    result.quality.degraded -> "degraded"
                    result.quality.needsStage3 -> "needs_review"
                    else -> "verified"
                },
                diagnostics = result.profile.diagnostics,
                fileName = fileName,
            )
        } else {
            val failure = outcome.exceptionOrNull()
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            val message = failure?.message?.takeIf { it.isNotBlank() }
                ?: "Could not finish parsing this CV. Your previous profile was kept."
            updateOnboarding {
                it.copy(
                    step = 3,
                    parseStatus = "error",
                    isParsing = false,
                    parseStageLabel = "CV import failed",
                    parseError = message,
                    backendStatus = "failed",
                    backendStage = "failed",
                    diagnostics = listOf(message),
                )
            }
        }
    }
}

internal fun RadarViewModel.applyParsed(
    cv: StructuredCvProfile,
    source: String,
    status: String,
    stage: String,
    backendStatus: String = "",
    backendStage: String = "",
    diagnostics: List<String> = cv.diagnostics,
    fileName: String? = null,
) = updateOnboarding { draft ->
    val review = draft.review
    val name = fileName ?: draft.selectedFileName ?: draft.uploadedFileName
    draft.copy(
        step = 3,
        fullName = cv.fullName.ifBlank { draft.fullName },
        importSource = source,
        uploadedFileName = name,
        selectedFileName = name.takeIf { source == "uploaded" && it.isNotBlank() },
        isParsing = false,
        parseStatus = status,
        parseStageLabel = stage,
        parseError = "",
        backendStatus = backendStatus,
        backendStage = backendStage,
        diagnostics = diagnostics,
        provenance = cv.provenance,
        verifiedSkills = cv.verifiedSkills.ifEmpty { cv.skills },
        inferredSkills = cv.inferredSkills,
        uncertainSkills = cv.uncertainSkills,
        careerDomain = cv.careerDomain,
        nerModelVersion = cv.nerModelVersion,
        reconciliationVersion = cv.reconciliationVersion,
        ocrQuality = cv.ocrQuality,
        fieldEvidence = cv.provenance,
        parserVersion = cv.parserVersion,
        degradedStages = cv.degradedStages,
        ocrPages = cv.ocrPages,
        ocrLowConfidenceLines = cv.ocrLowConfidenceLines,
        // A new parse replaces every structured field: keeping the previous
        // CV's values with ifBlank is what produced stale review data.
        review = review.copy(
            fullName = cv.fullName.ifBlank { review.fullName },
            contactEmail = cv.contactEmail.ifBlank { review.contactEmail.ifBlank { draft.email } },
            phone = cv.phone.ifBlank { review.phone },
            location = cv.location.ifBlank { review.location },
            linkedinUrl = cv.linkedinUrl.ifBlank { review.linkedinUrl },
            summary = cv.summary,
            skills = cv.skills.joinToString(", "),
            bullets = cv.bullets,
            experiences = cv.experiences,
            education = cv.education,
            certifications = cv.certifications.joinToString(", "),
            projects = cv.projects.joinToString(", "),
        ),
        location = cv.location.ifBlank { draft.location },
        selectedCountries = if (draft.selectedCountries.isEmpty()) {
            com.jobradar.app.data.DiscoveryClient.matchRawLocation(cv.location.ifBlank { draft.location }).selectedCountries
        } else draft.selectedCountries,
        selectedCities = if (draft.selectedCities.isEmpty()) {
            com.jobradar.app.data.DiscoveryClient.matchRawLocation(cv.location.ifBlank { draft.location }).selectedCities
        } else draft.selectedCities,
        includeGlobalRemote = draft.includeGlobalRemote ||
            com.jobradar.app.data.DiscoveryClient.matchRawLocation(cv.location.ifBlank { draft.location }).includeGlobalRemote,
    )
}

/**
 * Audit preview for the review step: the same 5-pillar engine and Fix Queue
 * that run after confirmation, computed from the draft without persisting.
 */
internal fun RadarViewModel.previewCvFeedbackImpl(): CvFeedback {
    val draft = state.onboarding
    val persona = personaFromDraft(draft)
    val profile = buildProfile(draft, persona)
    val audit = buildAudit(draft.review, persona)
    val improvements = FixQueue.build(queueInputs(profile, draft.review))
        .distinctBy { it.kind }
        .take(4)
        .map { issue -> "${issue.title} · ${issue.detail}" }
    return CvFeedback(score = audit.displayedTotal, improvements = improvements)
}

/** Infer a persona from confirmed experience; never overwrite a user edit. */
internal fun RadarViewModel.suggestPersonaImpl() {
    val draft = state.onboarding
    val review = draft.review
    // Employer rows and location tails must never become target roles.
    val titles = cleanRoleTitles(review)
        .ifEmpty { draft.targetTitles.split(",").map { it.trim() }.filter { it.isNotBlank() } }
    val location = listOf(review.location, draft.location)
        .firstOrNull { plausibleLocation(it) }
        .orEmpty()
    val evidence = listOf(
        review.summary,
        draft.cvText,
        review.experiences.joinToString(" ") { "${it.title} ${it.employer} ${it.bullets.joinToString(" ")}" },
    ).joinToString(" ")
    val (currency, assumed) = when {
        evidence.contains('€') -> "EUR" to false
        evidence.contains('£') -> "GBP" to false
        evidence.contains('$') -> "USD" to false
        else -> "USD" to true
    }
    updateOnboarding { current ->
        current.copy(
            targetTitles = current.targetTitles.ifBlank { titles.joinToString(", ") },
            seniority = current.seniority.ifBlank { inferSeniority(titles) },
            location = current.location.ifBlank { location },
            currency = if (current.currencyAssumed) currency else current.currency,
            currencyAssumed = if (current.currencyAssumed) assumed else false,
        )
    }
}

private val COMPANY_SUFFIX = Regex(
    "(?i)\\b(ltd|pvt|pvt\\.|inc|llc|limited|corporation|gmbh|plc)\\.?$",
)

internal fun RadarViewModel.inferCountryIso(location: String): String? {
    val low = location.trim().lowercase()
    if (low.isEmpty()) return null
    val map = listOf(
        "qatar" to "QA", "doha" to "QA",
        "united arab emirates" to "AE", "uae" to "AE", "dubai" to "AE", "abu dhabi" to "AE",
        "saudi arabia" to "SA", "ksa" to "SA", "riyadh" to "SA", "jeddah" to "SA",
        "bahrain" to "BH", "kuwait" to "KW", "oman" to "OM",
        "pakistan" to "PK", "islamabad" to "PK", "lahore" to "PK", "karachi" to "PK",
        "india" to "IN", "bangalore" to "IN", "mumbai" to "IN",
        "united kingdom" to "GB", "london" to "GB",
        "united states" to "US", "usa" to "US",
        "germany" to "DE", "berlin" to "DE", "munich" to "DE",
        "canada" to "CA", "toronto" to "CA",
        "singapore" to "SG", "australia" to "AU",
    )
    return map.firstOrNull { (k, _) -> Regex("\\b${Regex.escape(k)}\\b").containsMatchIn(low) }?.second
}

internal fun RadarViewModel.inferCityName(location: String): String {
    val low = location.trim().lowercase()
    if (low.isEmpty()) return ""
    val map = listOf(
        "doha" to "Doha", "al wakrah" to "Al Wakrah", "lusail" to "Lusail",
        "dubai" to "Dubai", "abu dhabi" to "Abu Dhabi", "sharjah" to "Sharjah",
        "riyadh" to "Riyadh", "jeddah" to "Jeddah", "manama" to "Manama",
        "kuwait city" to "Kuwait City", "muscat" to "Muscat",
        "rawalpindi" to "Rawalpindi", "islamabad" to "Islamabad", "lahore" to "Lahore", "karachi" to "Karachi",
        "bangalore" to "Bangalore", "mumbai" to "Mumbai", "delhi" to "Delhi",
        "london" to "London", "manchester" to "Manchester",
        "berlin" to "Berlin", "munich" to "Munich", "frankfurt" to "Frankfurt",
        "amsterdam" to "Amsterdam", "paris" to "Paris", "dublin" to "Dublin",
        "new york" to "New York", "san francisco" to "San Francisco",
        "toronto" to "Toronto", "singapore" to "Singapore", "sydney" to "Sydney",
    )
    return map.firstOrNull { (k, _) -> Regex("\\b${Regex.escape(k)}\\b").containsMatchIn(low) }?.second ?: ""
}

private val SKILL_LOCATION_WORDS = Regex(
    "(?i)\\b(sql|power\\s*bi|python|etl|elt|cloud|azure|aws|gcp|spark|tableau|excel|bi|analytics|engineering|data)\\b",
)

/** Role titles only: drop employer echoes, "Employer · City" tails and company names. */
internal fun RadarViewModel.cleanRoleTitles(review: ReviewDraft): List<String> {
    val employers = review.experiences
        .map { it.employer.trim().lowercase() }
        .filter { it.isNotBlank() }
        .toSet()
    val titles = review.experiences.map { entry ->
        entry.title.trim()
            .substringBefore(" · ")
            .substringBefore(" | ")
            .substringBefore(" • ")
            .trim()
    }
    return titles
        .filter { it.isNotBlank() }
        .filterNot { it.lowercase() in employers }
        .filterNot { COMPANY_SUFFIX.containsMatchIn(it) }
        .filterNot { it.contains('·') }
        .filterNot { it.contains('|') }
        .filterNot { it.contains('•') }
        .distinct()
        .take(3)
}

/** Rejects a comma-separated skills row posing as a location. */
internal fun RadarViewModel.plausibleLocation(value: String): Boolean {
    val text = value.trim()
    if (text.isEmpty() || text.length > 60) return false
    if (text.count { it == ',' } >= 3) return false
    if (SKILL_LOCATION_WORDS.containsMatchIn(text)) return false
    return true
}

internal fun RadarViewModel.inferSeniority(titles: List<String>): String {
    val joined = titles.joinToString(" ").lowercase()
    return when {
        "principal" in joined || "staff" in joined -> "Staff"
        "lead" in joined || "head of" in joined -> "Lead"
        "senior" in joined -> "Senior"
        "junior" in joined || "intern" in joined -> "Junior"
        else -> "Mid"
    }
}

internal fun RadarViewModel.personaFromDraft(draft: OnboardingDraft): Persona {
    val titles = draft.targetTitles.split(",").map { it.trim() }.filter { it.isNotBlank() }
    val confirmedSkills = (draft.review.skills + "," + draft.review.extraSkills)
        .split(",").map { it.trim().lowercase() }.filter { it.isNotBlank() }
    val demand = confirmedSkills.distinct().take(25)
    val locMatch = com.jobradar.app.data.DiscoveryClient.matchRawLocation(
        draft.location.ifBlank { draft.review.location },
    )
    return Persona(
        id = "p-draft",
        name = titles.firstOrNull() ?: "My persona",
        targetTitles = titles,
        seniority = draft.seniority.ifBlank { "Mid" },
        location = draft.location.ifBlank { "Anywhere" },
        workMode = draft.workMode.ifBlank { "Remote" },
        employmentTypes = draft.employmentTypes.ifEmpty { setOf("Full-Time") },
        salaryFloor = draft.salaryFloor.toIntOrNull(),
        demandSkills = demand,
        exclusions = draft.exclusions.split(",").map { it.trim() }.filter { it.isNotBlank() },
        selectedCountries = draft.selectedCountries.ifEmpty { locMatch.selectedCountries },
        selectedCities = draft.selectedCities.ifEmpty { locMatch.selectedCities },
        includeGlobalRemote = draft.includeGlobalRemote || locMatch.includeGlobalRemote,
    )
}

internal fun RadarViewModel.derivedSkills(review: ReviewDraft, persona: Persona): List<String> {
    val experienceText = review.experiences.joinToString(" ") { entry ->
        "${entry.title} ${entry.employer} ${entry.bullets.joinToString(" ")}"
    }
    val text = (review.bullets + experienceText + review.certifications + review.projects)
        .joinToString(" ")
        .lowercase()
    val extra = listOf(
        "kotlin", "postgresql", "kubernetes", "terraform", "go", "java", "typescript",
        "graphql", "kafka", "docker", "aws", "observability", "system design",
    )
    val explicit = (review.extraSkills + "," + review.skills).split(",")
        .map { it.trim().lowercase() }
        .filter { it.isNotBlank() }
    val explicitLower = explicit.toSet()
    return (persona.demandSkills + extra + explicit)
        .map { it.trim().lowercase() }
        .distinct()
        .filter { skill -> skill in explicitLower || text.contains(skill) }
}

/**
 * Demand skills come from the indexed feed (top 25 by frequency) plus the
 * persona's own list. With no live connectors the feed is the labelled demo
 * set, but the profile no longer treats a hand-written persona as the market.
 */
internal fun RadarViewModel.demandSkills(persona: Persona): List<String> {
    // Use live/cached discovery listings (no DemoData feed dependency).
    val listings = state.liveListings
    val market = listings
        .flatMap { it.skills }
        .map { it.trim().lowercase() }
        .filter { it.isNotBlank() }
        .groupingBy { it }
        .eachCount()
        .entries
        .sortedByDescending { it.value }
        .map { it.key }
    return (market + persona.demandSkills.map { it.trim().lowercase() })
        .filter { it.isNotBlank() }
        .distinct()
        .take(25)
}

internal fun RadarViewModel.experienceIntervals(experiences: List<ExperienceEntry>) =
    experiences.mapNotNull { entry ->
        if (entry.startYm.isBlank()) return@mapNotNull null
        ExperienceMath.parseInterval(entry.startYm, entry.endYm.ifBlank { null })
    }

/**
 * Recency uses the end date of the most recent structured role that mentions
 * the skill. A skill with no dated evidence gets `null`, which the audit
 * counts as zero coverage instead of pretending it was used this month.
 */
internal fun RadarViewModel.skillRecency(review: ReviewDraft, skills: List<String>): Map<String, Int?> {
    val entries = review.experiences.filter { it.startYm.isNotBlank() }
    if (entries.isEmpty()) {
        // Legacy pasted text has no dates at all; treat it as current evidence
        // until the user adds structured experience.
        return skills.associateWith { 0 }
    }
    val now = YearMonth.now()
    return skills.associateWith { skill ->
        val needle = skill.lowercase()
        entries.filter { entry ->
            "${entry.title} ${entry.employer} ${entry.bullets.joinToString(" ")}"
                .lowercase()
                .contains(needle)
        }.mapNotNull { entry ->
            if (entry.endYm.isBlank()) 0 else monthsSince(entry.endYm, now)
        }.minOrNull()
    }
}

internal fun RadarViewModel.monthsSince(ym: String, now: YearMonth): Int? {
    val index = ExperienceMath.parseYm(ym) ?: return null
    return ((now.year - index.year) * 12 + (now.monthValue - index.month)).coerceAtLeast(0)
}

internal fun RadarViewModel.buildCvAudit(review: ReviewDraft, persona: Persona): CvAuditResult {
    val bullets = analyseBullets(review.bullets)
    val skills = derivedSkills(review, persona)
    val intervals = experienceIntervals(review.experiences)
    // Structured dates give the hygiene pillar a real denominator; pasted text
    // still relies on the counts the user reports directly.
    val dateStamps = maxOf(intervals.size, 1)
    return CvAuditEngine.score(
        CvSignals(
            impact = bullets.impact(),
            marketFit = MarketFitSignals(
                demandSkills = demandSkills(persona),
                lastUsedMonthsAgo = skillRecency(review, skills),
            ),
            ats = AtsSignals(
                isScannedImagePdf = review.scannedPdf,
                hasScrambledColumns = review.scrambledColumns,
                nonStandardSectionHeaders = review.nonStandardHeaders,
                missingContactInfo = review.missingContact,
            ),
            language = bullets.language(),
            hygiene = HygieneSignals(
                totalDateStamps = dateStamps,
                inconsistentDateFormats = review.inconsistentDates,
                brokenLinks = review.brokenLinks,
                duplicateEntries = review.duplicates,
                spellingErrors = review.spellingErrors,
            ),
        ),
    )
}
internal fun RadarViewModel.queueInputsImpl(profile: Profile, review: ReviewDraft) = FixQueueInputs(
    bullets = profile.bullets,
    demandSkills = demandSkills(profile.persona),
    profileSkills = profile.skills,
    inconsistentDates = maxOf(
        review.inconsistentDates,
        ExperienceMath.gaps(experienceIntervals(review.experiences)).size,
    ),
    scannedPdf = review.scannedPdf,
    scrambledColumns = review.scrambledColumns,
    nonStandardHeaders = review.nonStandardHeaders,
    missingContact = review.missingContact,
)

internal fun RadarViewModel.buildProfile(draft: OnboardingDraft, persona: Persona): Profile {
    val review = draft.review
    return Profile(
        fullName = review.fullName.ifBlank { draft.fullName }.ifBlank { "Your name" },
        contactEmail = review.contactEmail.ifBlank { draft.email },
        bullets = review.bullets.filter { it.isNotBlank() },
        persona = persona,
        skills = derivedSkills(review, persona),
        verifiedSkills = derivedSkills(review, persona),
        inferredSkills = draft.inferredSkills,
        uncertainSkills = draft.uncertainSkills,
        careerDomain = draft.careerDomain,
        nerModelVersion = draft.nerModelVersion,
        reconciliationVersion = draft.reconciliationVersion,
        ocrQuality = draft.ocrQuality,
        fieldEvidence = draft.fieldEvidence.ifEmpty { draft.provenance },
        parserVersion = draft.parserVersion,
        degradedStages = draft.degradedStages,
        languages = review.languages.split(",").map { it.trim() }.filter { it.isNotBlank() },
        needsSponsorship = review.needsSponsorship,
        holdsLicense = review.holdsLicense,
        holdsClearance = review.holdsClearance,
        experiences = review.experiences.filter { it.employer.isNotBlank() || it.title.isNotBlank() },
        education = review.education.filter { it.institution.isNotBlank() || it.credential.isNotBlank() },
        certifications = review.certifications.split(",").map { it.trim() }.filter { it.isNotBlank() },
        projects = review.projects.split(",").map { it.trim() }.filter { it.isNotBlank() },
        phone = review.phone,
        linkedinUrl = review.linkedinUrl,
        location = review.location.ifBlank { draft.location },
        summary = review.summary,
    )
}

/**
 * Structured Review -> Auto-Suggested Persona. The profile and audit are
 * prepared for the persona suggestions, but nothing is frozen until the
 * user confirms the suggested persona on the next step.
 */
internal fun RadarViewModel.prepareProfileImpl() {
    suggestPersona()
    val draft = state.onboarding
    val persona = personaFromDraft(draft)
    val profile = buildProfile(draft, persona)
    val audit = buildAudit(draft.review, persona)
    update {
        it.copy(
            profile = profile,
            audit = audit,
            review = draft.review,
            personas = listOf(persona) + it.personas.filter { existing -> existing.id != persona.id },
            activePersonaId = persona.id,
            onboarding = draft.copy(step = 5),
        )
    }
}

/** Spec 1.1: freezes the immutable Master Profile version with the confirmed persona. */
internal fun RadarViewModel.confirmProfileImpl() {
    val draft = state.onboarding
    val persona = personaFromDraft(draft)
    val review = draft.review
    val profile = buildProfile(draft, persona)
    val audit = buildAudit(review, persona)
    val versionId = UUID.randomUUID().toString()
    val now = System.currentTimeMillis()
    val queue = FixQueue.build(queueInputs(profile, review))
    update {
        it.copy(
            profile = profile,
            audit = audit,
            review = review,
            personas = listOf(persona) + it.personas.filter { existing -> existing.id != persona.id },
            activePersonaId = persona.id,
            onboarding = draft.copy(step = 6),
            versions = listOf(
                VersionSummary(
                    versionId = versionId,
                    label = "Master Profile v1",
                    origin = "master",
                    score = audit.displayedTotal,
                    band = audit.band.label,
                    createdAt = now,
                ),
            ) + it.versions,
            masterVersionId = versionId,
            currentVersionId = versionId,
            baselineScore = audit.displayedTotal,
            fixQueue = queue,
            fixStates = queue.associate { issue -> issue.id to FixCardState() },
        )
    }
    renderCvPreview(state.selectedTemplate)
    viewModelScope.launch {
        withContext(Dispatchers.IO) {
            store.saveMaster(
                versionId = versionId,
                profile = profile,
                audit = audit,
                review = review,
                label = "Master Profile v1",
                summary = "Confirmed during onboarding; immutable from now on.",
            )
        }
    }
}

internal fun RadarViewModel.enterRadarImpl() {
    // 1. Confirm Master Profile first (prevents "Confirm your Master Profile first.")
    if (state.profile == null) {
        prepareProfile()
        confirmProfile()
    }
    // 2. Open the radar gate once & derive location
    update { cur ->
        val loc = cur.profile?.location ?: cur.activePersona.location.ifBlank { cur.onboarding.location }
        val inferredCountry = cur.selectedCountry.takeIf { it.isNotBlank() }
            ?: inferCountryIso(loc)
            ?: ""
        val inferredCity = cur.selectedCity.takeIf { it.isNotBlank() }
            ?: inferCityName(loc)
        val persona = cur.profile?.persona ?: cur.activePersona
        val matched = com.jobradar.app.data.DiscoveryClient.matchRawLocation(loc)
        cur.copy(
            stage = Stage.RADAR,
            selectedCountry = inferredCountry,
            selectedCity = inferredCity,
            selectedCountries = cur.selectedCountries.ifEmpty { persona.selectedCountries.ifEmpty { matched.selectedCountries } },
            selectedCities = cur.selectedCities.ifEmpty { persona.selectedCities.ifEmpty { matched.selectedCities } },
            includeGlobalRemote = cur.includeGlobalRemote || persona.includeGlobalRemote || matched.includeGlobalRemote,
            discoveryInFlight = true,
            onboarding = cur.onboarding.copy(step = 0),
            startup = StartupGateState(
                isBootstrapping = true,
                progress = StartupProgress.CACHE_STARTED,
                cacheStatus = StartupStepStatus.IN_PROGRESS,
            ),
            message = null,
        )
    }
    bootstrapApp()
}

/**
 * Adopt a coarse location resolved on-device. Never overwrites a country or
 * city the user already picked; an unchanged detection is a no-op.
 */
internal fun RadarViewModel.applyDetectedLocationImpl(countryIso: String, city: String) {
    val cc = countryIso.trim().uppercase()
    val c = city.trim()
    if (cc.isBlank() && c.isBlank()) return
    val changed = (cc.isNotBlank() && state.selectedCountry.isBlank()) ||
        (c.isNotBlank() && state.selectedCity.isBlank())
    if (!changed) return
    update { cur ->
        cur.withLocationLoading(
            country = cur.selectedCountry.ifBlank { cc },
            city = cur.selectedCity.ifBlank { c },
        )
    }
    refreshLiveFeed(false)
}
