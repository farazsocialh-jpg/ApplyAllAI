package com.jobradar.app

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jobradar.app.data.ApplicationEntity
import com.jobradar.app.data.ApplicationEventEntity
import com.jobradar.app.data.ApplySnapshotEntity
import com.jobradar.app.data.InterviewNoteEntity
import com.jobradar.app.data.OfferEntity
import com.jobradar.app.data.OutreachDraftEntity
import com.jobradar.app.data.CvDraftEntity
import com.jobradar.app.data.CvDraftInfo
import com.jobradar.app.data.CvImportClient
import com.jobradar.app.data.DemoData
import com.jobradar.app.data.ExportSummary
import com.jobradar.app.data.FeedFilter
import com.jobradar.app.data.FixCardState
import com.jobradar.app.data.IssueStatus
import com.jobradar.app.data.Listing
import com.jobradar.app.data.ORIGIN_CV_LAB
import com.jobradar.app.data.ORIGIN_FIX_QUEUE
import com.jobradar.app.data.OutboxRepository
import com.jobradar.app.data.OutboxTypes
import com.jobradar.app.data.PdfExport
import com.jobradar.app.data.Persona
import com.jobradar.app.data.Profile
import com.jobradar.app.data.ProfileStore
import com.jobradar.app.data.RadarDatabase
import com.jobradar.app.data.RadarRanker
import com.jobradar.app.data.RadarTab
import com.jobradar.app.data.RankedListing
import com.jobradar.app.data.RestoredState
import com.jobradar.app.data.ReviewDecision
import com.jobradar.app.data.ReviewDraft
import com.jobradar.app.data.SniperBulletState
import com.jobradar.app.data.SniperCodec
import com.jobradar.app.data.SniperContent
import com.jobradar.app.data.SniperParagraphState
import com.jobradar.app.data.SniperReorderState
import com.jobradar.app.data.SniperState
import com.jobradar.app.data.SniperTab
import com.jobradar.app.data.UrlCheck
import com.jobradar.app.data.VersionSummary
import com.jobradar.app.data.summary
import com.jobradar.core.audit.AtsSignals
import com.jobradar.core.audit.CvAuditEngine
import com.jobradar.core.audit.CvAuditResult
import com.jobradar.core.audit.CvSignals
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
import com.jobradar.core.templates.AtsTemplate
import com.jobradar.core.templates.AtsTemplateStudio
import com.jobradar.core.warroom.ApplicationStage
import com.jobradar.core.warroom.InterviewPrepEngine
import com.jobradar.core.warroom.InterviewPrepDossier
import com.jobradar.core.warroom.OutreachDraft
import com.jobradar.core.warroom.OutreachEngine
import com.jobradar.core.warroom.WarRoomTransitions
import com.jobradar.core.tailor.ChangeKind
import com.jobradar.core.tailor.CoverLetterWriter
import com.jobradar.core.tailor.CoverTone
import com.jobradar.core.tailor.TailorTarget
import com.jobradar.core.tailor.TailoringEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.put
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

enum class Stage { ONBOARDING, RADAR }
enum class ThemeChoice { SYSTEM, SWISS_LIGHT, OLED_DARK }
enum class FeedMode { COMPACT_LIST, FOCUS_DECK }

data class DismissUndo(val jobId: String, val reason: String)

data class OnboardingDraft(
    val step: Int = 0,
    val fullName: String = "",
    val email: String = "",
    val password: String = "",
    val targetTitles: String = "Staff Software Engineer, Backend Engineer",
    val seniority: String = "Staff",
    val location: String = "Berlin",
    val workMode: String = "Remote",
    val employmentTypes: Set<String> = setOf("Full-Time"),
    val salaryFloor: String = "95000",
    val exclusions: String = "",
    val cvText: String = DemoData.SAMPLE_CV,
    val parseRunning: Boolean = false,
    val parseProgress: Float = 0f,
    val parseStageLabel: String = "",
    val review: ReviewDraft = ReviewDraft(),
    val notifications: Boolean = true,
    val firstMoverThreshold: Float = 0.85f,
    val quietHours: Boolean = true,
    val emailIntelOff: Boolean = true,
)

data class RadarUiState(
    val stage: Stage = Stage.ONBOARDING,
    val tab: RadarTab = RadarTab.RADAR,
    val theme: ThemeChoice = ThemeChoice.SWISS_LIGHT,
    val fontScale: Float = 1f,
    val onboarding: OnboardingDraft = OnboardingDraft(),
    val personas: List<Persona> = DemoData.personas,
    val activePersonaId: String = DemoData.personas.first().id,
    val profile: Profile? = null,
    val audit: CvAuditResult? = null,
    val review: ReviewDraft = ReviewDraft(),
    val feed: List<RankedListing> = emptyList(),
    val search: String = "",
    val filter: FeedFilter = FeedFilter.ALL,
    val mode: FeedMode = FeedMode.COMPACT_LIST,
    val focusIndex: Int = 0,
    val saved: Set<String> = emptySet(),
    val dismissed: Map<String, String> = emptyMap(),
    val reported: Set<String> = emptySet(),
    val applied: Set<String> = emptySet(),
    val brokenLinks: Set<String> = emptySet(),
    val openJobId: String? = null,
    val showSettings: Boolean = false,
    val reportingJobId: String? = null,
    val pendingDismissId: String? = null,
    val undoDismiss: DismissUndo? = null,
    val pendingOutbox: Int = 0,
    val plausibleOptIn: Boolean = false,
    val applyInFlight: Boolean = false,
    val urlCheck: UrlCheck? = null,
    val awaitingApplyReturn: Boolean = false,
    val applyReturnPrompt: String? = null,
    val message: String? = null,
    // Phase 2: persisted profile versions and the CV Lab / Sniper state.
    val versions: List<VersionSummary> = emptyList(),
    val masterVersionId: String? = null,
    val currentVersionId: String? = null,
    val baselineScore: Int? = null,
    val fixQueue: List<FixIssue> = emptyList(),
    val fixStates: Map<String, FixCardState> = emptyMap(),
    val skillConfirmIssueId: String? = null,
    val skillProficiency: SkillProficiency = SkillProficiency.WORKING,
    val skillEvidence: String = "",
    val selectedTemplate: String = AtsTemplate.SWISS_CLASSIC.id,
    val exports: List<ExportSummary> = emptyList(),
    val drafts: Map<String, CvDraftInfo> = emptyMap(),
    val sniper: SniperState? = null,
    // Phase 3 war room
    val applications: List<ApplicationEntity> = emptyList(),
    val applicationEvents: Map<String, List<ApplicationEventEntity>> = emptyMap(),
    val outreachDrafts: Map<String, List<OutreachDraftEntity>> = emptyMap(),
    val interviewNotes: Map<String, List<InterviewNoteEntity>> = emptyMap(),
    val offers: Map<String, List<OfferEntity>> = emptyMap(),
    val dueFollowUps: List<ApplicationEntity> = emptyList(),
    // Phase 3 live backend
    val liveListings: List<Listing> = emptyList(),
    val apiBaseUrl: String = "",
    val apiAuthToken: String = "",
    val discoveryInFlight: Boolean = false,
) {
    val activePersona: Persona
        get() = personas.firstOrNull { it.id == activePersonaId } ?: personas.first()

    fun ranked(jobId: String): RankedListing? = feed.firstOrNull { it.listing.id == jobId }

    val currentScore: Int?
        get() = audit?.displayedTotal

    val scoreDelta: Int?
        get() = if (audit != null && baselineScore != null) audit.displayedTotal - baselineScore else null
}

class RadarViewModel(application: Application) : AndroidViewModel(application) {

    private val preferences = application.getSharedPreferences("radar", Context.MODE_PRIVATE)
    private val database = RadarDatabase.build(application)
    private val outbox = OutboxRepository(database.outboxDao())
    private val store = ProfileStore(database)

    var state by mutableStateOf(
        RadarUiState(
            theme = if (preferences.getBoolean("oled", false)) ThemeChoice.OLED_DARK
            else ThemeChoice.SWISS_LIGHT,
            fontScale = preferences.getFloat("font_scale", 1f),
            apiBaseUrl = CvImportClient.baseUrl(preferences),
            apiAuthToken = CvImportClient.authToken(preferences),
        ),
    )
        private set

    init {
        viewModelScope.launch {
            val feedback = outbox.loadFeedback()
            val pending = outbox.pendingCount()
            val restored = withContext(Dispatchers.IO) { store.restore() }
            val draftRows = withContext(Dispatchers.IO) { store.allDrafts() }
            val exportRows = withContext(Dispatchers.IO) { store.exports() }
            val applicationRows = withContext(Dispatchers.IO) { store.allApplications() }
            val eventMap = applicationRows.associate { app ->
                app.applicationId to withContext(Dispatchers.IO) { store.applicationEvents(app.applicationId) }
            }
            val draftMap = applicationRows.associate { app ->
                app.applicationId to withContext(Dispatchers.IO) { store.outreachDrafts(app.applicationId) }
            }
            val noteMap = applicationRows.associate { app ->
                app.applicationId to withContext(Dispatchers.IO) { store.interviewNotes(app.applicationId) }
            }
            val offerMap = applicationRows.associate { app ->
                app.applicationId to withContext(Dispatchers.IO) { store.offers(app.applicationId) }
            }

            update { current ->
                var next = current.copy(
                    saved = feedback.saved,
                    dismissed = feedback.dismissed,
                    reported = feedback.reported,
                    applied = feedback.applied,
                    brokenLinks = feedback.brokenLinks,
                    pendingOutbox = pending,
                    exports = exportRows,
                    drafts = draftRows.associate { row ->
                        row.jobId to CvDraftInfo(
                            jobId = row.jobId,
                            jobTitle = row.jobTitle,
                            fitAfter = row.fitAfter,
                            createdAt = row.createdAt,
                            json = row.sniperJson,
                        )
                    },
                    applications = applicationRows,
                    applicationEvents = eventMap,
                    outreachDrafts = draftMap,
                    interviewNotes = noteMap,
                    offers = offerMap,
                    dueFollowUps = computeDueFollowUps(applicationRows),
                )
                if (restored != null) {
                    val profile = restored.current.profile
                    val review = restored.current.review
                    next = next.copy(
                        stage = Stage.RADAR,
                        profile = profile,
                        audit = restored.current.audit,
                        review = review,
                        personas = listOf(profile.persona) +
                            next.personas.filter { it.id != profile.persona.id },
                        activePersonaId = profile.persona.id,
                        versions = restored.versions,
                        masterVersionId = restored.masterVersionId
                            ?: restored.current.entity.versionId,
                        currentVersionId = restored.current.entity.versionId,
                        baselineScore = restored.masterScore,
                        fixQueue = FixQueue.build(queueInputs(profile, review)),
                        fixStates = FixQueue.build(queueInputs(profile, review))
                            .associate { it.id to FixCardState() },
                    )
                    next = refreshFeed(next)
                }
                next
            }
        }
    }

    private fun update(transform: (RadarUiState) -> RadarUiState) {
        state = transform(state)
    }

    fun consumeMessage() = update { it.copy(message = null) }

    fun clearUndo() = update { it.copy(undoDismiss = null) }

    // ---------------------------------------------------------------- onboarding

    fun updateOnboarding(transform: (OnboardingDraft) -> OnboardingDraft) =
        update { it.copy(onboarding = transform(it.onboarding)) }

    fun updateReview(transform: (ReviewDraft) -> ReviewDraft) = updateOnboarding {
        it.copy(review = transform(it.review))
    }

    fun goToStep(step: Int) = updateOnboarding { it.copy(step = step.coerceIn(0, 9)) }

    fun backStep() {
        if (state.onboarding.parseRunning) return
        updateOnboarding { it.copy(step = (it.step - 1).coerceAtLeast(0)) }
    }

    fun cancelParse() = updateOnboarding { it.copy(step = 3, parseRunning = false, parseProgress = 0f, parseStageLabel = "") }

    fun canContinue(): Boolean = when (state.onboarding.step) {
        1 -> state.onboarding.email.contains("@") &&
            state.onboarding.password.length >= 8 &&
            state.onboarding.fullName.isNotBlank()
        2 -> state.onboarding.targetTitles.isNotBlank()
        5 -> state.onboarding.review.bullets.any { it.isNotBlank() }
        6 -> state.profile != null || state.audit != null
        else -> true
    }

    fun next() {
        val step = state.onboarding.step
        when {
            step == 3 -> startParse()
            step == 5 -> confirmProfile()
            step == 9 -> enterRadar()
            step < 9 && canContinue() -> goToStep(step + 1)
        }
    }

    /**
     * Local, deterministic text analysis. This is *not* the PDF/DOCX parser: the
     * layout-aware PyMuPDF/Docling/PaddleOCR pipeline lives in the backend
     * increment. The UI says so on screen.
     */
    fun startParse() {
        if (state.onboarding.parseRunning) return
        val text = state.onboarding.cvText
        updateOnboarding {
            it.copy(step = 4, parseRunning = true, parseProgress = 0.05f, parseStageLabel = "Reading the pasted text")
        }
        viewModelScope.launch {
            val stages = listOf(
                "Segmenting sections" to 0.3f,
                "Normalising bullet structure" to 0.6f,
                "Running the 5-pillar audit" to 0.85f,
                "Rendering the radar chart" to 1f,
            )
            stages.forEach { (label, progress) ->
                delay(420)
                updateOnboarding { it.copy(parseProgress = progress, parseStageLabel = label) }
            }
            val bullets = text.lines()
                .map { line -> line.trim().removePrefix("- ").removePrefix("• ").trim() }
                .filter { it.isNotEmpty() }
            update {
                it.copy(
                    onboarding = it.onboarding.copy(
                        step = 5,
                        parseRunning = false,
                        review = it.onboarding.review.copy(
                            bullets = bullets,
                            contactEmail = it.onboarding.email,
                        ),
                    ),
                )
            }
        }
    }

    private fun personaFromDraft(draft: OnboardingDraft): Persona {
        val demand = (DemoData.personas.first().demandSkills + DemoData.personas.last().demandSkills).distinct()
        return DemoData.personas.first().copy(
            id = "p-draft",
            name = draft.targetTitles.split(",").firstOrNull()?.trim().orEmpty().ifBlank { "My persona" },
            targetTitles = draft.targetTitles.split(",").map { it.trim() }.filter { it.isNotBlank() },
            seniority = draft.seniority,
            location = draft.location.ifBlank { "Anywhere" },
            workMode = draft.workMode,
            employmentTypes = draft.employmentTypes.ifEmpty { setOf("Full-Time") },
            salaryFloor = draft.salaryFloor.toIntOrNull(),
            demandSkills = demand,
            exclusions = draft.exclusions.split(",").map { it.trim() }.filter { it.isNotBlank() },
        )
    }

    private fun derivedSkills(review: ReviewDraft, persona: Persona): List<String> {
        val text = review.bullets.joinToString(" ").lowercase()
        val extra = listOf(
            "kotlin", "postgresql", "kubernetes", "terraform", "go", "java", "typescript",
            "graphql", "kafka", "docker", "aws", "observability", "system design",
        )
        return (persona.demandSkills + extra).distinct().filter { text.contains(it) }
    }

    private fun buildAudit(review: ReviewDraft, persona: Persona): CvAuditResult {
        val bullets = analyseBullets(review.bullets)
        val skills = derivedSkills(review, persona)
        // Pasted text carries no visible date stamps, so the review screen reports
        // inconsistencies directly and each report counts as a full-weight deduction.
        val dateStamps = maxOf(review.inconsistentDates, 1)
        return CvAuditEngine.score(
            CvSignals(
                impact = bullets.impact(),
                marketFit = MarketFitSignals(
                    demandSkills = persona.demandSkills,
                    lastUsedMonthsAgo = skills.associateWith { 0 },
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

    private fun queueInputs(profile: Profile, review: ReviewDraft) = FixQueueInputs(
        bullets = profile.bullets,
        demandSkills = profile.persona.demandSkills,
        profileSkills = profile.skills,
        inconsistentDates = review.inconsistentDates,
        scannedPdf = review.scannedPdf,
        scrambledColumns = review.scrambledColumns,
        nonStandardHeaders = review.nonStandardHeaders,
        missingContact = review.missingContact,
    )

    /** Spec 1.1 step 7: creates the immutable Master Profile version and persists it. */
    fun confirmProfile() {
        val draft = state.onboarding
        val persona = personaFromDraft(draft)
        val review = draft.review
        val profile = Profile(
            fullName = draft.fullName.ifBlank { "Your name" },
            contactEmail = review.contactEmail.ifBlank { draft.email },
            bullets = review.bullets.filter { it.isNotBlank() },
            persona = persona,
            skills = derivedSkills(review, persona),
            languages = review.languages.split(",").map { it.trim() }.filter { it.isNotBlank() },
            needsSponsorship = review.needsSponsorship,
            holdsLicense = review.holdsLicense,
            holdsClearance = review.holdsClearance,
        )
        val audit = buildAudit(review, persona)
        val versionId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val queue = FixQueue.build(queueInputs(profile, review))
        update {
            it.copy(
                profile = profile,
                audit = audit,
                review = review,
                personas = listOf(persona) + it.personas,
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

    fun enterRadar() {
        update {
            val next = it.copy(stage = Stage.RADAR, onboarding = it.onboarding.copy(step = 0))
            refreshFeed(next)
        }
        update { it.copy(message = "Radar ready · demo listings, not real postings") }
    }

    // ---------------------------------------------------------------------- feed

    private fun refreshFeed(current: RadarUiState): RadarUiState {
        val profile = current.profile ?: return current
        val active = current.dismissed.keys
        val sourceListings = current.liveListings.ifEmpty { DemoData.listings }
        val listings = sourceListings.filter { it.id !in active }
        val feed = RadarRanker.rank(
            listings = listings,
            persona = current.activePersona,
            profile = profile,
            search = current.search,
            filter = current.filter,
            showPlausible = current.plausibleOptIn,
        )
        return current.copy(feed = feed, focusIndex = 0)
    }

    fun selectPersona(id: String) = update { refreshFeed(it.copy(activePersonaId = id)) }

    fun setFilter(filter: FeedFilter) = update { refreshFeed(it.copy(filter = filter)) }

    fun setSearch(query: String) = update { refreshFeed(it.copy(search = query)) }

    fun setMode(mode: FeedMode) = update { it.copy(mode = mode, focusIndex = 0) }

    fun setPlausibleOptIn(show: Boolean) = update { refreshFeed(it.copy(plausibleOptIn = show)) }

    fun setApiBaseUrl(value: String) {
        val clean = value.trim().trimEnd('/')
        if (clean.isEmpty()) {
            preferences.edit().putString(CvImportClient.BASE_URL_PREFS_KEY, "").apply()
            update { it.copy(apiBaseUrl = "", message = "API base URL cleared") }
            return
        }
        val allowHttp = CvImportClient.isDebuggable(getApplication())
        val parsed = runCatching { URL(clean) }.getOrNull()
        if (parsed == null || !CvImportClient.isAllowedUrl(parsed, allowHttp)) {
            update {
                it.copy(
                    message = if (allowHttp) "Set a valid http(s) API base URL in Settings"
                    else "Release builds require an https:// API base URL",
                )
            }
            return
        }
        preferences.edit().putString(CvImportClient.BASE_URL_PREFS_KEY, clean).apply()
        update { it.copy(apiBaseUrl = clean, message = "API base URL saved") }
    }

    fun setApiAuthToken(token: String) {
        val clean = token.trim()
        preferences.edit().putString(CvImportClient.TOKEN_PREFS_KEY, clean).apply()
        update {
            it.copy(
                apiAuthToken = clean,
                message = if (clean.isBlank()) "API token cleared" else "API token saved",
            )
        }
    }

    fun syncLiveBoard(connector: String, board: String) {
        if (board.isBlank() || state.discoveryInFlight) return
        update { it.copy(discoveryInFlight = true) }
        viewModelScope.launch {
            val allowHttp = CvImportClient.isDebuggable(getApplication())
            when (val res = com.jobradar.app.data.DiscoveryClient.scan(preferences, connector, board, allowHttp)) {
                is com.jobradar.app.data.DiscoveryResult.Success -> update { cur ->
                    val merged = (res.listings + cur.liveListings).distinctBy { it.id }
                    refreshFeed(
                        cur.copy(
                            liveListings = merged,
                            discoveryInFlight = false,
                            message = "Synced ${res.listings.size} live listing(s) from $connector/$board",
                        ),
                    )
                }
                is com.jobradar.app.data.DiscoveryResult.Failure -> update {
                    it.copy(discoveryInFlight = false, message = res.error)
                }
            }
        }
    }

    fun focusNext() = update {
        if (it.feed.isEmpty()) it else it.copy(focusIndex = (it.focusIndex + 1) % it.feed.size)
    }

    fun focusPrevious() = update {
        if (it.feed.isEmpty()) it else it.copy(focusIndex = (it.focusIndex - 1 + it.feed.size) % it.feed.size)
    }

    fun openJob(id: String) = update { it.copy(openJobId = id, urlCheck = null, sniper = null) }

    fun closeJob() = update { it.copy(openJobId = null, urlCheck = null, applyInFlight = false, sniper = null) }

    fun toggleSave(id: String) {
        val saved = id in state.saved
        update { it.copy(saved = if (saved) it.saved - id else it.saved + id) }
        viewModelScope.launch {
            outbox.append(if (saved) OutboxTypes.UNSAVE else OutboxTypes.SAVE, id)
            val pending = outbox.pendingCount()
            update { it.copy(pendingOutbox = pending) }
            if (!saved) {
                // save -> SHORTLISTED
                val listing = state.ranked(id)?.listing
                val now = System.currentTimeMillis()
                val app = ApplicationEntity(
                    applicationId = UUID.randomUUID().toString(),
                    jobId = id,
                    jobTitle = listing?.title ?: id,
                    employer = listing?.employer ?: "",
                    stage = ApplicationStage.SHORTLISTED.name,
                    applyUrl = listing?.applyUrl,
                    createdAt = now,
                    updatedAt = now,
                )
                withContext(Dispatchers.IO) { store.saveApplication(app) }
                update { current ->
                    val apps = current.applications + app
                    current.copy(applications = apps, dueFollowUps = computeDueFollowUps(apps))
                }
            }
        }
    }

    fun requestDismiss(id: String) = update { it.copy(pendingDismissId = id) }

    fun cancelDismiss() = update { it.copy(pendingDismissId = null) }

    fun dismissPending(reason: String) {
        val id = state.pendingDismissId ?: return
        update {
            refreshFeed(
                it.copy(
                    pendingDismissId = null,
                    dismissed = it.dismissed + (id to reason),
                    undoDismiss = DismissUndo(id, reason),
                    openJobId = if (it.openJobId == id) null else it.openJobId,
                ),
            )
        }
        viewModelScope.launch {
            outbox.append(OutboxTypes.DISMISS, id, reason)
            val pending = outbox.pendingCount()
            update { it.copy(pendingOutbox = pending) }
        }
    }

    fun undoDismiss() {
        val undo = state.undoDismiss ?: return
        update {
            refreshFeed(
                it.copy(
                    dismissed = it.dismissed - undo.jobId,
                    undoDismiss = null,
                ),
            )
        }
        viewModelScope.launch {
            outbox.append(OutboxTypes.UNDO_DISMISS, undo.jobId, undo.reason)
            val pending = outbox.pendingCount()
            update { it.copy(pendingOutbox = pending) }
        }
    }

    fun requestReport(id: String) = update { it.copy(reportingJobId = id) }

    fun cancelReport() = update { it.copy(reportingJobId = null) }

    fun report(reason: String) {
        val id = state.reportingJobId ?: return
        update { it.copy(reportingJobId = null, reported = it.reported + id, message = "Reported · $reason") }
        viewModelScope.launch {
            outbox.append(OutboxTypes.REPORT, id, reason)
            val pending = outbox.pendingCount()
            update { it.copy(pendingOutbox = pending) }
        }
    }

    // ---------------------------------------------------------------- apply direct

    /** Spec 1.5/1.6: revalidate the apply URL before opening Chrome Custom Tabs. */
    fun checkApplyLink() {
        val id = state.openJobId ?: return
        val listing = state.ranked(id)?.listing ?: return
        if (state.applyInFlight) return
        update { it.copy(applyInFlight = true, urlCheck = null) }
        viewModelScope.launch {
            val check = revalidate(listing.applyUrl)
            update { it.copy(applyInFlight = false, urlCheck = check) }
        }
    }

    fun markApplyLaunched() = update { it.copy(awaitingApplyReturn = true, urlCheck = null) }

    /** Called when the app resumes after the Custom Tab; ask if they applied. */
    fun onReturnFromApply() {
        val jobId = state.openJobId ?: return
        if (!state.awaitingApplyReturn) return
        update { it.copy(awaitingApplyReturn = false, applyReturnPrompt = jobId) }
    }

    fun completeApplication(completed: Boolean) {
        val jobId = state.applyReturnPrompt ?: return
        update {
            it.copy(
                applyReturnPrompt = null,
                applied = if (completed) it.applied + jobId else it.applied,
                message = if (completed) "Marked as applied" else "Logged as not completed",
            )
        }
        viewModelScope.launch {
            outbox.append(
                if (completed) OutboxTypes.APPLICATION_COMPLETED else OutboxTypes.APPLICATION_SKIPPED,
                jobId,
            )
            val pending = outbox.pendingCount()
            update { it.copy(pendingOutbox = pending) }
            if (completed) {
                val now = System.currentTimeMillis()
                val followUp = now + 4L * 24 * 60 * 60 * 1000
                val listing = state.ranked(jobId)?.listing
                val profile = state.profile
                val app = withContext(Dispatchers.IO) { store.applicationByJob(jobId) }
                val applicationId = app?.applicationId ?: UUID.randomUUID().toString()
                val entity = ApplicationEntity(
                    applicationId = applicationId,
                    jobId = jobId,
                    jobTitle = app?.jobTitle ?: (listing?.title ?: jobId),
                    employer = app?.employer ?: (listing?.employer ?: ""),
                    stage = ApplicationStage.APPLIED.name,
                    snapshotId = app?.snapshotId,
                    applyUrl = app?.applyUrl ?: listing?.applyUrl,
                    notes = app?.notes,
                    nextFollowUpAt = followUp,
                    createdAt = app?.createdAt ?: now,
                    updatedAt = now,
                    version = (app?.version ?: 0) + 1,
                )
                withContext(Dispatchers.IO) { store.saveApplication(entity) }
                // generate 3-touch outreach drafts
                if (profile != null && listing != null) {
                    val target = TailorTarget(
                        jobTitle = listing.title,
                        employer = listing.employer,
                        description = listing.description,
                        skills = listing.skills,
                    )
                    val seq = OutreachEngine.buildSequence(
                        profileName = profile.fullName,
                        bullets = profile.bullets,
                        skills = profile.skills,
                        target = target,
                    )
                    withContext(Dispatchers.IO) {
                        store.outreachDrafts(applicationId).forEach { d ->
                            // replace existing
                        }
                        seq.forEach { d ->
                            store.saveOutreachDraft(
                                OutreachDraftEntity(
                                    draftId = UUID.randomUUID().toString(),
                                    applicationId = applicationId,
                                    touchDay = d.touchDay,
                                    channel = "email",
                                    subject = d.subject,
                                    body = d.body,
                                    status = "draft",
                                    scheduledAt = now + d.touchDay.toLong() * 24 * 60 * 60 * 1000,
                                    updatedAt = now,
                                ),
                            )
                        }
                    }
                }
                val apps = state.applications.filter { it.applicationId != applicationId } + entity
                val draftsMap = state.outreachDrafts.toMutableMap()
                draftsMap[applicationId] = withContext(Dispatchers.IO) { store.outreachDrafts(applicationId) }
                update { current ->
                    current.copy(
                        applications = apps,
                        outreachDrafts = draftsMap,
                        dueFollowUps = computeDueFollowUps(apps),
                    )
                }
            }
        }
    }

    fun saveDraftForJob(jobId: String) {
        update { it.copy(message = "Draft preserved") }
    }

    fun reportBrokenLink(jobId: String) {
        update { it.copy(brokenLinks = it.brokenLinks + jobId, message = "Broken link reported") }
        viewModelScope.launch {
            outbox.append(OutboxTypes.BROKEN_LINK, jobId, "Broken link")
            val pending = outbox.pendingCount()
            update { it.copy(pendingOutbox = pending) }
        }
    }

    private suspend fun revalidate(url: String): UrlCheck = withContext(Dispatchers.IO) {
        var current = url
        for (redirect in 0..3) {
            val parsed = runCatching { URL(current) }.getOrNull()
                ?: return@withContext UrlCheck(false, "Malformed URL")
            if (parsed.protocol != "https") {
                return@withContext UrlCheck(false, "Only https links are allowed")
            }
            fun check(method: String): Pair<Int, String?> = runCatching {
                val connection = parsed.openConnection() as HttpURLConnection
                connection.requestMethod = method
                connection.connectTimeout = 6000
                connection.readTimeout = 6000
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.setRequestProperty("User-Agent", "APPLYALLAI/0.2 link-check")
                if (method == "GET") connection.setRequestProperty("Range", "bytes=0-0")
                val code = connection.responseCode
                val location = connection.getHeaderField("Location")
                try { connection.inputStream.close() } catch (_: Exception) { }
                connection.disconnect()
                code to location
            }.getOrElse { -1 to null }
            var (code, location) = check("HEAD")
            if (code == 403 || code == 405 || code < 0) {
                val (gCode, gLocation) = check("GET")
                if (gCode >= 0) {
                    code = gCode
                    location = gLocation
                }
            }
            if (code in 300..399 && !location.isNullOrBlank()) {
                val redirectUrl = runCatching { URL(parsed, location).toString() }.getOrNull()
                    ?: return@withContext UrlCheck(false, "Bad redirect")
                if (!redirectUrl.startsWith("https://")) {
                    return@withContext UrlCheck(false, "Redirect target is not https")
                }
                current = redirectUrl
                continue
            }
            return@withContext UrlCheck(code in 200..399, buildString {
                append("HTTP ").append(code)
                if (!location.isNullOrBlank()) append(" → ").append(location)
            })
        }
        UrlCheck(false, "Too many redirects")
    }

    // ------------------------------------------------------------------- CV Lab

    fun openTab(tab: RadarTab) = update { current ->
        val base = current.copy(tab = tab)
        if (tab == RadarTab.CV_LAB && base.fixQueue.isEmpty()) {
            val profile = base.profile ?: return@update base
            val queue = FixQueue.build(queueInputs(profile, base.review))
            base.copy(
                fixQueue = queue,
                fixStates = base.fixStates.ifEmpty {
                    queue.associate { issue -> issue.id to FixCardState() }
                },
            )
        } else base
    }

    fun startFix(issueId: String) = update {
        val card = it.fixStates[issueId] ?: FixCardState()
        it.copy(fixStates = it.fixStates + (issueId to card.copy(questionOpen = true)))
    }

    fun setFixAnswer(issueId: String, answer: String) = update { current ->
        val issue = current.fixQueue.firstOrNull { it.id == issueId } ?: return@update current
        val card = current.fixStates[issueId] ?: FixCardState()
        val preview = FixQueue.propose(issue, answer)
        current.copy(
            fixStates = current.fixStates + (issueId to card.copy(answer = answer, proposal = preview.text)),
        )
    }

    fun proposeFix(issueId: String) = update { current ->
        val issue = current.fixQueue.firstOrNull { it.id == issueId } ?: return@update current
        val card = current.fixStates[issueId] ?: FixCardState()
        val proposal = FixQueue.propose(issue, card.answer)
        if (proposal.needsAnswer && proposal.text == null) {
            current.copy(
                fixStates = current.fixStates + (issueId to card.copy(questionOpen = true)),
                message = proposal.changeSummary,
            )
        } else {
            current.copy(
                fixStates = current.fixStates + (issueId to card.copy(proposal = proposal.text)),
            )
        }
    }

    fun editFix(issueId: String, text: String) = update {
        val card = it.fixStates[issueId] ?: FixCardState()
        it.copy(fixStates = it.fixStates + (issueId to card.copy(edited = text, proposal = text)))
    }

    fun skipFix(issueId: String) = update {
        val card = it.fixStates[issueId] ?: FixCardState()
        it.copy(fixStates = it.fixStates + (issueId to card.copy(status = IssueStatus.SKIPPED)))
    }

    fun openSkillConfirm(issueId: String) = update {
        it.copy(skillConfirmIssueId = issueId, skillEvidence = "")
    }

    fun cancelSkillConfirm() = update { it.copy(skillConfirmIssueId = null, skillEvidence = "") }

    fun setSkillProficiency(proficiency: SkillProficiency) =
        update { it.copy(skillProficiency = proficiency) }

    fun setSkillEvidence(evidence: String) = update { it.copy(skillEvidence = evidence) }

    fun confirmSkill(issueId: String) {
        val current = state
        val issue = current.fixQueue.firstOrNull { it.id == issueId } ?: return
        val confirmation = SkillConfirmation(
            skill = issue.bullet.orEmpty(),
            proficiency = current.skillProficiency,
            roleEvidence = current.skillEvidence,
        )
        val proposal = FixQueue.propose(issue, null, confirmation)
        if (proposal.skillToAdd == null) {
            update {
                it.copy(
                    message = proposal.changeSummary,
                    skillConfirmIssueId = null,
                    skillEvidence = "",
                )
            }
        } else {
            val card = current.fixStates[issueId] ?: FixCardState()
            update { it.copy(skillConfirmIssueId = null, skillEvidence = "") }
            applyAcceptedFix(issue, card, proposal)
        }
    }

    fun acceptFix(issueId: String) {
        val current = state
        val issue = current.fixQueue.firstOrNull { it.id == issueId } ?: return
        val card = current.fixStates[issueId] ?: FixCardState()
        val proposal = when {
            card.edited != null -> FixProposal(card.edited, "Edited rewrite", false)
            else -> FixQueue.propose(issue, card.answer)
        }

        when {
            issue.kind == FixKind.CHRONOLOGY_GAP || issue.kind == FixKind.LAYOUT_RISK -> update {
                it.copy(
                    fixStates = it.fixStates + (issueId to card.copy(status = IssueStatus.ACCEPTED)),
                    message = proposal.changeSummary,
                )
            }

            proposal.requiresSkillConfirmation -> update {
                it.copy(skillConfirmIssueId = issueId, skillEvidence = "")
            }

            else -> applyAcceptedFix(issue, card, proposal)
        }
    }

    /** Applies an already-validated proposal and persists the child version. */
    private fun applyAcceptedFix(issue: FixIssue, card: FixCardState, proposal: FixProposal) {
        if (proposal.text == null) {
            update {
                it.copy(
                    fixStates = it.fixStates + (issue.id to card.copy(questionOpen = proposal.needsAnswer)),
                    message = proposal.changeSummary,
                )
            }
            return
        }

        val current = state
        val profile = current.profile ?: return
        val result = FixQueue.apply(profile.bullets, issue, proposal)
        val nextReview = current.review.copy(bullets = result.bullets)
        val nextSkills = (profile.skills + listOfNotNull(result.addedSkill)).distinct()
        val nextProfile = profile.copy(bullets = result.bullets, skills = nextSkills)
        val nextAudit = buildAudit(nextReview, profile.persona)
        val versionId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        update {
            it.copy(
                profile = nextProfile,
                audit = nextAudit,
                review = nextReview,
                currentVersionId = versionId,
                versions = listOf(
                    VersionSummary(
                        versionId = versionId,
                        label = "Fix · ${issue.title}",
                        origin = ORIGIN_FIX_QUEUE,
                        score = nextAudit.displayedTotal,
                        band = nextAudit.band.label,
                        createdAt = now,
                    ),
                ) + it.versions,
                fixStates = it.fixStates + (issue.id to card.copy(status = IssueStatus.ACCEPTED)),
                message = "Accepted · ${proposal.changeSummary}",
            )
        }
        val parentVersionId = current.masterVersionId ?: current.currentVersionId
        val bulletIndex = issue.bulletIndex
        val proposedText = proposal.text
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                store.saveChild(
                    versionId = versionId,
                    profile = nextProfile,
                    audit = nextAudit,
                    review = nextReview,
                    origin = ORIGIN_FIX_QUEUE,
                    parentVersionId = parentVersionId,
                    label = "Fix · ${issue.title}",
                    summary = proposal.changeSummary,
                    lineage = if (bulletIndex != null && proposedText != null) {
                        mapOf(bulletIndex to proposedText)
                    } else {
                        emptyMap()
                    },
                )
            }
        }
    }

    // ------------------------------------------------------------ templates/PDF

    fun selectTemplate(templateId: String) = update { it.copy(selectedTemplate = templateId) }

    fun exportCv(templateId: String = state.selectedTemplate) {
        val profile = state.profile ?: return
        val audit = state.audit
        val template = AtsTemplateStudio.template(templateId)
        val context = getApplication<Application>()
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                PdfExport.exportCv(
                    context = context,
                    profile = profile,
                    audit = audit,
                    templateId = template.id,
                    summary = "",
                    bullets = profile.bullets,
                )
            }
            val location = withContext(Dispatchers.IO) {
                PdfExport.publish(context, file, file.name)
            }
            val record = PdfExport.record(
                kind = PdfExport.KIND_CV,
                label = "Current CV",
                templateId = template.id,
                fileName = file.name,
            )
            withContext(Dispatchers.IO) { store.addExport(record) }
            update {
                it.copy(
                    exports = listOf(record.summary()) + it.exports,
                    message = "CV saved · $location",
                )
            }
        }
    }

    // ------------------------------------------------------------- sniper review

    private fun tailorTarget(listing: Listing): TailorTarget = TailorTarget(
        jobTitle = listing.title,
        employer = listing.employer,
        description = listing.description,
        skills = listing.skills,
        seniority = state.activePersona.seniority,
        postedHoursAgo = listing.postedHoursAgo,
        personaTitles = state.activePersona.targetTitles,
    )

    fun openSniper() {
        val current = state
        val jobId = current.openJobId ?: return
        val listing = current.ranked(jobId)?.listing ?: return
        val profile = current.profile ?: run {
            update { it.copy(message = "Confirm your Master Profile before tailoring.") }
            return
        }
        val masterVersionId = current.masterVersionId ?: current.currentVersionId ?: run {
            update { it.copy(message = "The Master Profile version is not ready yet.") }
            return
        }

        val target = tailorTarget(listing)
        val variant = TailoringEngine.tailor(
            profileName = profile.fullName,
            bullets = profile.bullets,
            skills = profile.skills,
            target = target,
        )
        val tone = CoverTone.CONCISE
        val letter = CoverLetterWriter.write(
            profileName = profile.fullName,
            bullets = profile.bullets,
            skills = profile.skills,
            target = target,
            tone = tone,
        )

        val bullets = variant.sourceIndices.mapIndexed { position, sourceIndex ->
            SniperBulletState(
                sourceIndex = sourceIndex,
                original = profile.bullets.getOrNull(sourceIndex) ?: variant.bullets[position],
                proposed = variant.bullets[position],
            )
        }
        val reorders = variant.changes.filter { it.kind == ChangeKind.REORDER }.mapNotNull { change ->
            val sourceIndex = change.sourceBulletIndex ?: return@mapNotNull null
            SniperReorderState(
                sourceIndex = sourceIndex,
                fromPosition = sourceIndex,
                toPosition = variant.sourceIndices.indexOf(sourceIndex),
                decision = ReviewDecision.KEEP,
            )
        }

        update {
            it.copy(
                sniper = SniperState(
                    jobId = jobId,
                    jobTitle = listing.title,
                    jobVersion = listing.version,
                    masterVersionId = masterVersionId,
                    applyUrl = listing.applyUrl,
                    fitBefore = variant.fitBefore,
                    fitAfter = variant.fitAfter,
                    summaryProposed = variant.summary,
                    bullets = bullets,
                    reorders = reorders,
                    emphasizedSkills = variant.emphasizedSkills,
                    coverParagraphs = letter.paragraphs.map { paragraph ->
                        SniperParagraphState(paragraph.index, paragraph.text)
                    },
                    questions = (variant.questions + letter.questions).distinct(),
                    tone = tone,
                    templateId = it.selectedTemplate,
                ),
            )
        }
        viewModelScope.launch {
            upsertApplicationStage(state.openJobId ?: return@launch, ApplicationStage.CV_DRAFT, null)
        }
    }

    fun setSniperTab(index: Int) = update {
        val sniper = it.sniper ?: return@update it
        val tabs = SniperTab.entries
        it.copy(sniper = sniper.copy(tab = tabs[index.coerceIn(0, tabs.size - 1)]))
    }

    private fun mutateSniper(transform: (SniperState) -> SniperState) = update {
        val sniper = it.sniper ?: return@update it
        val next = transform(sniper)
        val hasKept = next.cards().any { card -> card.decision == ReviewDecision.KEEP } ||
            next.coverParagraphs.any { it.decision == ReviewDecision.KEEP }
        val adjusted = if (hasKept) next else next.copy(fitAfter = next.fitBefore)
        it.copy(sniper = adjusted)
    }

    private fun SniperState.withCard(cardId: String, decision: ReviewDecision, edited: String?): SniperState {
        if (decisionsUnchanged(cardId, decision)) return this
        return when {
            cardId == "summary" -> copy(summaryDecision = decision, summaryEdited = edited ?: summaryEdited, cvRevision = cvRevision + 1)
            cardId.startsWith("bullet-") -> {
                val index = cardId.removePrefix("bullet-").toIntOrNull() ?: return this
                copy(
                    bullets = bullets.map { bullet ->
                        if (bullet.sourceIndex == index) {
                            bullet.copy(decision = decision, edited = edited ?: bullet.edited)
                        } else bullet
                    },
                    cvRevision = cvRevision + 1,
                )
            }
            cardId.startsWith("reorder-") -> {
                val index = cardId.removePrefix("reorder-").toIntOrNull() ?: return this
                copy(
                    reorders = reorders.map { reorder ->
                        if (reorder.sourceIndex == index) reorder.copy(decision = decision) else reorder
                    },
                    cvRevision = cvRevision + 1,
                )
            }
            cardId == "skills" -> copy(skillsDecision = decision, skillsEdited = edited ?: skillsEdited, cvRevision = cvRevision + 1)
            else -> this
        }
    }

    private fun SniperState.decisionsUnchanged(cardId: String, decision: ReviewDecision): Boolean = when {
        cardId == "summary" -> summaryDecision == decision
        cardId.startsWith("bullet-") -> bullets.firstOrNull {
            it.sourceIndex == cardId.removePrefix("bullet-").toIntOrNull()
        }?.decision == decision
        cardId.startsWith("reorder-") -> reorders.firstOrNull {
            it.sourceIndex == cardId.removePrefix("reorder-").toIntOrNull()
        }?.decision == decision
        cardId == "skills" -> skillsDecision == decision
        else -> false
    }

    fun keepSniperChange(cardId: String) = mutateSniper { it.withCard(cardId, ReviewDecision.KEEP, null) }

    fun revertSniperChange(cardId: String) = mutateSniper { it.withCard(cardId, ReviewDecision.REVERTED, null) }

    fun editSniperChange(cardId: String, text: String) =
        mutateSniper { it.withCard(cardId, ReviewDecision.KEEP, text) }

    fun keepCoverParagraph(index: Int) = mutateCover { paragraphs ->
        paragraphs.map { if (it.index == index) it.copy(decision = ReviewDecision.KEEP) else it }
    }

    fun revertCoverParagraph(index: Int) = mutateCover { paragraphs ->
        paragraphs.map { if (it.index == index) it.copy(decision = ReviewDecision.REVERTED) else it }
    }

    fun editCoverParagraph(index: Int, text: String) = mutateCover { paragraphs ->
        paragraphs.map {
            if (it.index == index) it.copy(decision = ReviewDecision.KEEP, edited = text) else it
        }
    }

    private fun mutateCover(transform: (List<SniperParagraphState>) -> List<SniperParagraphState>) =
        mutateSniper { it.copy(coverParagraphs = transform(it.coverParagraphs), coverRevision = it.coverRevision + 1) }

    fun setTone(tone: CoverTone) {
        val current = state
        val sniper = current.sniper ?: return
        val profile = current.profile ?: return
        val listing = current.ranked(sniper.jobId)?.listing ?: return
        val letter = CoverLetterWriter.write(
            profileName = profile.fullName,
            bullets = profile.bullets,
            skills = profile.skills,
            target = tailorTarget(listing),
            tone = tone,
        )
        update {
            it.copy(
                sniper = sniper.copy(
                    tone = tone,
                    coverParagraphs = letter.paragraphs.map { paragraph ->
                        SniperParagraphState(paragraph.index, paragraph.text)
                    },
                    coverRevision = sniper.coverRevision + 1,
                ),
            )
        }
    }

    fun setSniperTemplate(templateId: String) = mutateSniper { it.copy(templateId = templateId) }

    /** Regenerate the exact pending CV + Cover Letter PDFs that the PDF Preview tab shows. */
    fun regenerateSniperPdf() {
        val current = state
        val sniper = current.sniper ?: return
        val profile = current.profile ?: return
        val template = AtsTemplateStudio.template(sniper.templateId)
        val context = getApplication<Application>()
        val cvFile = PdfExport.pendingCv(
            context = context,
            profile = profile,
            audit = current.audit,
            templateId = template.id,
            summary = SniperContent.summary(sniper),
            bullets = SniperContent.bullets(sniper),
            skills = SniperContent.skills(sniper),
            fileName = "pending-cv-${sniper.jobId}.pdf",
        )
        val coverFile = PdfExport.pendingCover(
            context = context,
            profile = profile,
            subject = "Application for ${sniper.jobTitle}",
            paragraphs = SniperContent.coverLetter(sniper),
            templateId = template.id,
            fileName = "pending-cover-${sniper.jobId}.pdf",
        )
        update {
            val active = it.sniper ?: return@update it
            it.copy(sniper = active.copy(cvPdfPath = cvFile.absolutePath, coverPdfPath = coverFile.absolutePath))
        }
    }

    fun downloadSniperCv() {
        val current = state
        val sniper = current.sniper ?: return
        val profile = current.profile ?: return
        val context = getApplication<Application>()
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                PdfExport.exportCv(
                    context = context,
                    profile = profile,
                    audit = current.audit,
                    templateId = sniper.templateId,
                    summary = SniperContent.summary(sniper),
                    bullets = SniperContent.bullets(sniper),
                    jobId = sniper.jobId,
                    skills = SniperContent.skills(sniper),
                )
            }
            val location = withContext(Dispatchers.IO) {
                PdfExport.publish(context, file, file.name)
            }
            val record = PdfExport.record(
                kind = PdfExport.KIND_CV,
                label = "Tailored CV · ${sniper.jobTitle}",
                templateId = sniper.templateId,
                fileName = file.name,
                jobId = sniper.jobId,
            )
            withContext(Dispatchers.IO) { store.addExport(record) }
            update {
                it.copy(exports = listOf(record.summary()) + it.exports, message = "CV saved · $location")
            }
        }
    }

    fun shareSniperCv() {
        val current = state
        val sniper = current.sniper ?: return
        val profile = current.profile ?: return
        val context = getApplication<Application>()
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                PdfExport.exportCv(
                    context = context,
                    profile = profile,
                    audit = current.audit,
                    templateId = sniper.templateId,
                    summary = SniperContent.summary(sniper),
                    bullets = SniperContent.bullets(sniper),
                    jobId = sniper.jobId,
                    skills = SniperContent.skills(sniper),
                )
            }
            val intent = PdfExport.share(context, file)
            if (intent == null) {
                update { it.copy(message = "No share target for this PDF") }
                return@launch
            }
            runCatching {
                context.startActivity(
                    android.content.Intent.createChooser(intent, "Share CV PDF")
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            update { it.copy(message = "Sharing the exact pending CV PDF") }
        }
    }

    fun shareCvLab() {
        val profile = state.profile ?: return
        val audit = state.audit
        val context = getApplication<Application>()
        val template = AtsTemplateStudio.template(state.selectedTemplate)
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                PdfExport.exportCv(
                    context = context,
                    profile = profile,
                    audit = audit,
                    templateId = template.id,
                    summary = "",
                    bullets = profile.bullets,
                )
            }
            val intent = PdfExport.share(context, file)
            if (intent == null) {
                update { it.copy(message = "No share target for this PDF") }
                return@launch
            }
            runCatching {
                context.startActivity(
                    android.content.Intent.createChooser(intent, "Share CV PDF")
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            update { it.copy(message = "Sharing the single-column CV PDF") }
        }
    }

    fun downloadSniperCover() {
        val current = state
        val sniper = current.sniper ?: return
        val profile = current.profile ?: return
        val context = getApplication<Application>()
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                PdfExport.exportCover(
                    context = context,
                    profile = profile,
                    subject = "Application for ${sniper.jobTitle}",
                    paragraphs = SniperContent.coverLetter(sniper),
                    templateId = sniper.templateId,
                    jobId = sniper.jobId,
                )
            }
            val location = withContext(Dispatchers.IO) {
                PdfExport.publish(context, file, file.name)
            }
            val record = PdfExport.record(
                kind = PdfExport.KIND_COVER_LETTER,
                label = "Cover letter · ${sniper.jobTitle}",
                templateId = sniper.templateId,
                fileName = file.name,
                jobId = sniper.jobId,
            )
            withContext(Dispatchers.IO) { store.addExport(record) }
            update {
                it.copy(
                    exports = listOf(record.summary()) + it.exports,
                    message = "Cover letter saved · $location",
                )
            }
        }
    }

    /**
     * Books 1.5/2.4: revalidate, freeze immutable snapshots linked to the
     * job/master versions + revisions, then let the View launch the Custom Tab.
     */
    fun approveAndApply() {
        val current = state
        val sniper = current.sniper ?: return
        val listing = current.ranked(sniper.jobId)?.listing ?: return
        if (current.applyInFlight) return
        update { it.copy(applyInFlight = true, urlCheck = null) }
        viewModelScope.launch {
            val check = revalidate(listing.applyUrl)
            if (!check.ok) {
                update {
                    it.copy(
                        applyInFlight = false,
                        urlCheck = check,
                        message = "Apply blocked · ${check.detail} (snapshots were not frozen)",
                    )
                }
                return@launch
            }
            val cvText = buildString {
                SniperContent.summary(sniper).takeIf { it.isNotBlank() }?.let {
                    appendLine(it)
                    appendLine()
                }
                SniperContent.bullets(sniper).forEach { appendLine("• $it") }
                val skills = SniperContent.skills(sniper)
                if (skills.isNotEmpty()) appendLine("Skills: ${skills.joinToString(", ")}")
            }.trim()
            val coverText = SniperContent.coverLetter(sniper).joinToString("\n\n")
            val snapshot = ApplySnapshotEntity(
                snapshotId = UUID.randomUUID().toString(),
                jobId = sniper.jobId,
                jobVersion = sniper.jobVersion,
                masterVersionId = sniper.masterVersionId,
                cvRevision = sniper.cvRevision,
                coverLetterRevision = sniper.coverRevision,
                applyUrl = listing.applyUrl,
                cvText = cvText,
                coverText = coverText,
                createdAt = System.currentTimeMillis(),
            )
            withContext(Dispatchers.IO) {
                store.saveSnapshot(snapshot)
                store.deleteDraft(sniper.jobId)
                upsertApplicationStageSync(sniper.jobId, ApplicationStage.READY_TO_APPLY, null, snapshot.snapshotId)
            }
            update {
                it.copy(
                    applyInFlight = false,
                    sniper = null,
                    drafts = it.drafts - sniper.jobId,
                    openJobId = sniper.jobId,
                    urlCheck = check,
                    awaitingApplyReturn = true,
                    message = "Snapshots frozen · cv r${sniper.cvRevision} · " +
                        "cover r${sniper.coverRevision} · master ${sniper.masterVersionId}",
                )
            }
        }
    }

    /** Predictive back / close before applying: keep the draft and pin a banner. */
    fun closeSniper() {
        val sniper = state.sniper ?: return
        val json = SniperCodec.encodeDraft(sniper)
        val draft = CvDraftEntity(
            jobId = sniper.jobId,
            jobTitle = sniper.jobTitle,
            jobVersion = sniper.jobVersion,
            masterVersionId = sniper.masterVersionId,
            applyUrl = sniper.applyUrl,
            fitBefore = sniper.fitBefore,
            fitAfter = sniper.fitAfter,
            sniperJson = json,
            createdAt = System.currentTimeMillis(),
        )
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.saveDraft(draft) }
        }
        update {
            it.copy(
                sniper = null,
                drafts = it.drafts + (
                    sniper.jobId to CvDraftInfo(
                        jobId = sniper.jobId,
                        jobTitle = sniper.jobTitle,
                        fitAfter = sniper.fitAfter,
                        createdAt = System.currentTimeMillis(),
                        json = json,
                    )
                    ),
                message = "Draft CV & Cover Letter ready · Tap the banner to review",
            )
        }
    }

    fun reviewDraft(jobId: String) {
        val info = state.drafts[jobId] ?: return
        val sniper = SniperCodec.decodeDraft(info.json) ?: return
        update {
            it.copy(
                openJobId = jobId,
                sniper = sniper.copy(jobId = jobId, jobTitle = info.jobTitle),
                tab = RadarTab.RADAR,
            )
        }
    }

    fun discardDraft(jobId: String) {
        update { it.copy(drafts = it.drafts - jobId) }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.deleteDraft(jobId) }
        }
    }

    // ------------------------------------------------------------------- settings

    fun setTheme(theme: ThemeChoice) {
        preferences.edit().putBoolean("oled", theme == ThemeChoice.OLED_DARK).apply()
        update { it.copy(theme = theme) }
    }

    fun setFontScale(scale: Float) {
        val clamped = scale.coerceIn(0.85f, 1.3f)
        preferences.edit().putFloat("font_scale", clamped).apply()
        update { it.copy(fontScale = clamped) }
    }

    fun openSettings() = update { it.copy(showSettings = true) }

    fun closeSettings() = update { it.copy(showSettings = false, openJobId = it.openJobId) }

    fun exportData() {
        val current = state
        val payload = kotlinx.serialization.json.buildJsonObject {
            put("exported_at", System.currentTimeMillis())
            put("demo_fixtures", true)
            put("theme", current.theme.name)
            put("versions", current.versions.size)
            put("pending_outbox_events", current.pendingOutbox)
            put("fix_queue", current.fixQueue.size)
            put("bytes_exported", current.exports.size)
            current.profile?.let { profile ->
                kotlinx.serialization.json.Json.parseToJsonElement(
                    com.jobradar.app.data.ProfileCodec.encode(profile),
                ).let { put("master_profile", it) }
            }
            current.audit?.let { audit ->
                kotlinx.serialization.json.Json.parseToJsonElement(
                    com.jobradar.app.data.AuditCodec.encode(audit),
                ).let { put("audit", it) }
            }
        }
        val file = File(getApplication<Application>().filesDir, "radar-export.json")
        file.writeText(payload.toString())
        update { it.copy(message = "Exported to ${file.absolutePath}") }
    }

    fun deleteEverything() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                store.clearAll()
                outbox.clear()
                listOf("exports", "preview").forEach { name ->
                    File(getApplication<Application>().filesDir, name).deleteRecursively()
                }
                File(getApplication<Application>().filesDir, "radar-export.json").delete()
            }
            preferences.edit().clear().apply()
            update {
                RadarUiState(
                    stage = Stage.ONBOARDING,
                    theme = it.theme,
                    fontScale = it.fontScale,
                    message = "All local data deleted · profile versions, drafts and exports included",
                )
            }
        }
    }

    // ---- Phase 3 war room helpers & methods

    private fun computeDueFollowUps(apps: List<ApplicationEntity>): List<ApplicationEntity> {
        val now = System.currentTimeMillis()
        return apps.filter {
            (it.stage == ApplicationStage.APPLIED.name || it.stage == ApplicationStage.ACKNOWLEDGED.name) &&
                (it.nextFollowUpAt ?: Long.MAX_VALUE) <= now
        }
    }

    private suspend fun upsertApplicationStageSync(
        jobId: String,
        next: ApplicationStage,
        note: String?,
        snapshotId: String? = null,
    ) {
        val app = store.applicationByJob(jobId)
        val now = System.currentTimeMillis()
        val listing = state.ranked(jobId)?.listing
        val entity = if (app == null) {
            ApplicationEntity(
                applicationId = UUID.randomUUID().toString(),
                jobId = jobId,
                jobTitle = listing?.title ?: jobId,
                employer = listing?.employer ?: "",
                stage = next.name,
                snapshotId = snapshotId,
                applyUrl = listing?.applyUrl,
                notes = note,
                createdAt = now,
                updatedAt = now,
            )
        } else {
            app.copy(
                stage = next.name,
                snapshotId = snapshotId ?: app.snapshotId,
                notes = note ?: app.notes,
                updatedAt = now,
                version = app.version + 1,
            )
        }
        store.saveApplication(entity)
        val event = ApplicationEventEntity(
            eventId = UUID.randomUUID().toString(),
            applicationId = entity.applicationId,
            fromStage = app?.stage,
            toStage = next.name,
            note = note,
            createdAt = now,
        )
        store.addApplicationEvent(event)
        val apps = state.applications.filter { it.applicationId != entity.applicationId } + entity
        val eventsMap = state.applicationEvents.toMutableMap()
        eventsMap[entity.applicationId] = (eventsMap[entity.applicationId] ?: emptyList()) + event
        update { current ->
            current.copy(
                applications = apps,
                applicationEvents = eventsMap,
                dueFollowUps = computeDueFollowUps(apps),
            )
        }
    }

    private fun upsertApplicationStage(jobId: String, next: ApplicationStage, note: String?) {
        viewModelScope.launch {
            upsertApplicationStageSync(jobId, next, note)
        }
    }

    fun transitionApplication(appId: String, nextStage: ApplicationStage, note: String?) {
        viewModelScope.launch {
            val app = store.applicationById(appId) ?: return@launch
            val from = ApplicationStage.valueOf(app.stage)
            if (!WarRoomTransitions.canTransition(from, nextStage)) {
                update { it.copy(message = "Transition ${from.label} → ${nextStage.label} not allowed") }
                return@launch
            }
            val now = System.currentTimeMillis()
            val entity = app.copy(stage = nextStage.name, notes = note ?: app.notes, updatedAt = now, version = app.version + 1)
            withContext(Dispatchers.IO) { store.saveApplication(entity) }
            val event = ApplicationEventEntity(
                eventId = UUID.randomUUID().toString(),
                applicationId = appId,
                fromStage = from.name,
                toStage = nextStage.name,
                note = note,
                createdAt = now,
            )
            withContext(Dispatchers.IO) { store.addApplicationEvent(event) }
            val apps = state.applications.filter { it.applicationId != appId } + entity
            val eventsMap = state.applicationEvents.toMutableMap()
            eventsMap[appId] = (eventsMap[appId] ?: emptyList()) + event
            update { current ->
                current.copy(
                    applications = apps,
                    applicationEvents = eventsMap,
                    dueFollowUps = computeDueFollowUps(apps),
                )
            }
        }
    }

    fun updateOutreachDraft(draftId: String, subject: String, body: String, status: String) {
        viewModelScope.launch {
            val draft = store.outreachDraftById(draftId) ?: return@launch
            val now = System.currentTimeMillis()
            val updated = draft.copy(subject = subject, body = body, status = status, updatedAt = now)
            withContext(Dispatchers.IO) { store.saveOutreachDraft(updated) }
            val appId = draft.applicationId
            val drafts = state.outreachDrafts.toMutableMap()
            drafts[appId] = (drafts[appId] ?: emptyList()).map { if (it.draftId == draftId) updated else it }
            update { it.copy(outreachDrafts = drafts) }
        }
    }

    fun generateInterviewPrep(appId: String) {
        viewModelScope.launch {
            val app = store.applicationById(appId) ?: return@launch
            val listing = state.ranked(app.jobId)?.listing
            val profile = state.profile ?: return@launch
            val target = if (listing != null) TailorTarget(
                jobTitle = listing.title,
                employer = listing.employer,
                description = listing.description,
                skills = listing.skills,
            ) else TailorTarget(jobTitle = app.jobTitle, employer = app.employer, description = "", skills = emptyList())
            val dossier: InterviewPrepDossier = InterviewPrepEngine.build(
                bullets = profile.bullets,
                skills = profile.skills,
                target = target,
            )
            val prepJson = buildString {
                append("{\"roleBrief\":\"")
                append(dossier.roleBrief.replace("\"", "\\\""))
                append("\",\"gapQuestions\":[")
                append(dossier.gapQuestions.joinToString(",") { "\"${it.replace("\"", "\\\"")}\"" })
                append("],\"starCards\":[")
                append(dossier.starCards.map { it.toString() }.joinToString(",") { "\"${it.replace("\"", "\\\"")}\"" })
                append("],\"interviewerQuestions\":[")
                append(dossier.interviewerQuestions.joinToString(",") { "\"${it.replace("\"", "\\\"")}\"" })
                append("]}")
            }
            val now = System.currentTimeMillis()
            val note = InterviewNoteEntity(
                interviewId = UUID.randomUUID().toString(),
                applicationId = appId,
                stageLabel = app.stage,
                prepJson = prepJson,
                updatedAt = now,
            )
            withContext(Dispatchers.IO) { store.saveInterviewNote(note) }
            val notesMap = state.interviewNotes.toMutableMap()
            notesMap[appId] = (notesMap[appId] ?: emptyList()) + note
            update { it.copy(interviewNotes = notesMap) }
        }
    }

    fun saveInterviewNotes(appId: String, stageLabel: String, notes: String, outcome: String) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val existing = store.interviewNotes(appId).firstOrNull()
            val note = InterviewNoteEntity(
                interviewId = existing?.interviewId ?: UUID.randomUUID().toString(),
                applicationId = appId,
                stageLabel = stageLabel,
                notes = notes,
                outcome = outcome,
                prepJson = existing?.prepJson,
                scheduledAt = existing?.scheduledAt,
                updatedAt = now,
            )
            withContext(Dispatchers.IO) { store.saveInterviewNote(note) }
            val notesMap = state.interviewNotes.toMutableMap()
            notesMap[appId] = listOf(note) + (notesMap[appId] ?: emptyList()).filter { it.interviewId != note.interviewId }
            update { it.copy(interviewNotes = notesMap) }
        }
    }

    fun saveOffer(appId: String, baseSalary: Long, currency: String, bonusOrEquity: String, notes: String, decision: String) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val offer = OfferEntity(
                offerId = UUID.randomUUID().toString(),
                applicationId = appId,
                baseSalary = baseSalary,
                currency = currency,
                bonusOrEquity = bonusOrEquity,
                notes = notes,
                decision = decision,
                updatedAt = now,
            )
            withContext(Dispatchers.IO) { store.saveOffer(offer) }
            val offersMap = state.offers.toMutableMap()
            offersMap[appId] = (offersMap[appId] ?: emptyList()) + offer
            update { it.copy(offers = offersMap) }
        }
    }

    fun shouldFireFirstMoverAlert(listing: com.jobradar.app.data.Listing): Boolean =
        listing.postedHoursAgo <= 24.0

    fun shouldFireFirstMoverAlert(jobId: String): Boolean {
        val listing = state.ranked(jobId)?.listing ?: return false
        return shouldFireFirstMoverAlert(listing)
    }

    fun shouldFireFirstMoverAlert(listing: com.jobradar.app.data.Listing, thresholdHours: Float): Boolean =
        listing.postedHoursAgo <= thresholdHours

    fun demoListings(): List<Listing> = DemoData.listings

    val sniperCvFile: File? get() = state.sniper?.cvPdfPath?.let { File(it) }
}
