package com.jobradar.app

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jobradar.app.data.ApplicationEntity
import com.jobradar.app.data.ApplicationEventEntity
import com.jobradar.app.data.ApplySnapshotEntity
import com.jobradar.app.data.CvDraftEntity
import com.jobradar.app.data.CvDraftInfo
import com.jobradar.app.data.CvImportClient
import com.jobradar.app.data.DbKeyStore
import com.jobradar.app.data.CvImportResult
import com.jobradar.app.data.ContactVerification
import com.jobradar.app.data.CvTextParser
import com.jobradar.app.data.DemoData
import com.jobradar.app.data.AuthClient
import com.jobradar.app.data.EducationEntry
import com.jobradar.app.data.ExperienceEntry
import com.jobradar.app.data.ExportSummary
import com.jobradar.app.data.FeedFilter
import com.jobradar.app.data.FixCardState
import com.jobradar.app.data.GoogleSignIn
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
import com.jobradar.app.data.OutboxRepository
import com.jobradar.app.data.OutboxTypes
import com.jobradar.app.data.OutreachDraftEntity
import com.jobradar.app.data.PdfExport
import com.jobradar.app.data.Persona
import com.jobradar.app.data.Profile
import com.jobradar.app.data.ProfileStore
import com.jobradar.app.data.RadarDatabase
import com.jobradar.app.data.RadarRanker
import com.jobradar.app.data.RadarTab
import com.jobradar.app.data.RemoteOutcome
import com.jobradar.app.data.RemoteRadarClient
import com.jobradar.app.data.RankedListing
import com.jobradar.app.data.RestoredState
import com.jobradar.app.data.ReviewCodec
import com.jobradar.app.data.ReviewDecision
import com.jobradar.app.data.ReviewDraft
import com.jobradar.app.data.StructuredCvProfile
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
import com.jobradar.core.factdiff.FactDiffGuard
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

enum class Stage { ONBOARDING, RADAR }
enum class ThemeChoice { SYSTEM, SWISS_LIGHT, OLED_DARK }
enum class FeedMode { COMPACT_LIST, FOCUS_DECK }

const val FOLLOW_UP_WINDOW_MS = 4L * 24 * 60 * 60 * 1000
const val NOTIFICATION_FOLLOW_UP_ID = 4103
const val NOTIFICATION_FIRST_MOVER_ID = 4104

/**
 * Pure alert gate shared by the First-Mover notification path. Quiet hours are
 * 22:00..07:00 and only apply when the user enabled them.
 */
fun shouldFireFirstMoverAlert(
    matchScore: Double,
    threshold: Float,
    quietHoursEnabled: Boolean,
    hourOfDay: Int,
    notificationsEnabled: Boolean,
): Boolean {
    if (!notificationsEnabled) return false
    if (matchScore < threshold) return false
    if (quietHoursEnabled && (hourOfDay >= 22 || hourOfDay < 7)) return false
    return true
}

/** Due 4-day nudges only apply to APPLIED applications (v2.4 17-state lifecycle). */
fun dueFollowUps(applications: List<ApplicationEntity>, nowMs: Long): List<ApplicationEntity> =
    applications
        .filter { application ->
            val stage = application.stage.asStage()
            stage == ApplicationStage.APPLIED &&
                application.nextFollowUpAt != null &&
                application.nextFollowUpAt <= nowMs
        }
        .sortedBy { it.nextFollowUpAt }

/** Persisted stages are names; unknown values simply have no transitions. */
private fun String.asStage(): ApplicationStage? =
    ApplicationStage.entries.firstOrNull { it.name == this }

data class DismissUndo(val jobId: String, val reason: String)

/**
 * Nine-step onboarding draft (0..8). There are no pre-filled identities, roles,
 * cities or sample CV text: every value is either inferred from what the user
 * supplied or typed by the user. The sample is loaded only on an explicit tap.
 */
data class OnboardingDraft(
    val step: Int = 0,
    val fullName: String = "",
    val email: String = "",
    val password: String = "",
    val targetTitles: String = "",
    val seniority: String = "",
    val location: String = "",
    val workMode: String = "Remote",
    val employmentTypes: Set<String> = setOf("Full-Time"),
    val salaryFloor: String = "",
    val exclusions: String = "",
    val cvText: String = "",
    /** none | pasted | uploaded | backend | manual */
    val importSource: String = "none",
    val uploadedFileName: String = "",
    /** idle | parsing | done | error */
    val parseStatus: String = "idle",
    val parseStageLabel: String = "",
    val parseError: String = "",
    /** Verbatim stage/status reported by the import service, never simulated. */
    val backendStatus: String = "",
    val backendStage: String = "",
    val diagnostics: List<String> = emptyList(),
    val currency: String = "USD",
    val currencyAssumed: Boolean = true,
    val review: ReviewDraft = ReviewDraft(),
    val notifications: Boolean = false,
    val firstMoverThreshold: Float = 0.85f,
    val quietHours: Boolean = true,
    val emailIntelOff: Boolean = true,
)

/**
 * Draft answers survive process death. The account password never does, and
 * the persisted JSON is only read back through the same defensive defaults
 * used by the in-memory draft.
 */
private object OnboardingStore {

    private const val KEY = "onboarding_draft"

    fun save(preferences: SharedPreferences, draft: OnboardingDraft) {
        val json = buildJsonObject {
            put("step", draft.step)
            put("fullName", draft.fullName)
            put("email", draft.email)
            put("targetTitles", draft.targetTitles)
            put("seniority", draft.seniority)
            put("location", draft.location)
            put("workMode", draft.workMode)
            put("employmentTypes", JsonArray(draft.employmentTypes.map { JsonPrimitive(it) }))
            put("salaryFloor", draft.salaryFloor)
            put("exclusions", draft.exclusions)
            put("cvText", draft.cvText)
            put("importSource", draft.importSource)
            put("uploadedFileName", draft.uploadedFileName)
            put("parseStatus", draft.parseStatus)
            put("parseStageLabel", draft.parseStageLabel)
            put("parseError", draft.parseError)
            put("backendStatus", draft.backendStatus)
            put("backendStage", draft.backendStage)
            put("diagnostics", JsonArray(draft.diagnostics.map { JsonPrimitive(it) }))
            put("currency", draft.currency)
            put("currencyAssumed", draft.currencyAssumed)
            put("review", ReviewCodec.encode(draft.review))
            put("notifications", draft.notifications)
            put("firstMoverThreshold", draft.firstMoverThreshold.toDouble())
            put("quietHours", draft.quietHours)
            put("emailIntelOff", draft.emailIntelOff)
        }.toString()
        preferences.edit().putString(KEY, json).apply()
    }

    fun load(preferences: SharedPreferences): OnboardingDraft? = runCatching {
        val raw = preferences.getString(KEY, null) ?: return@runCatching null
        val obj = Json.parseToJsonElement(raw).jsonObject
        OnboardingDraft(
            step = obj.int("step").coerceIn(0, 10),
            fullName = obj.string("fullName").orEmpty(),
            email = obj.string("email").orEmpty(),
            targetTitles = obj.string("targetTitles").orEmpty(),
            seniority = obj.string("seniority").orEmpty(),
            location = obj.string("location").orEmpty(),
            workMode = obj.string("workMode").orEmpty().ifBlank { "Remote" },
            employmentTypes = obj.strings("employmentTypes").toSet().ifEmpty { setOf("Full-Time") },
            salaryFloor = obj.string("salaryFloor").orEmpty(),
            exclusions = obj.string("exclusions").orEmpty(),
            cvText = obj.string("cvText").orEmpty(),
            importSource = obj.string("importSource").orEmpty().ifBlank { "none" },
            uploadedFileName = obj.string("uploadedFileName").orEmpty(),
            parseStatus = obj.string("parseStatus").orEmpty().ifBlank { "idle" },
            parseStageLabel = obj.string("parseStageLabel").orEmpty(),
            parseError = obj.string("parseError").orEmpty(),
            backendStatus = obj.string("backendStatus").orEmpty(),
            backendStage = obj.string("backendStage").orEmpty(),
            diagnostics = obj.strings("diagnostics"),
            currency = obj.string("currency").orEmpty().ifBlank { "USD" },
            currencyAssumed = obj.bool("currencyAssumed"),
            review = obj.string("review")?.let { ReviewCodec.decode(it) } ?: ReviewDraft(),
            notifications = obj.bool("notifications"),
            firstMoverThreshold = obj.string("firstMoverThreshold")?.toFloatOrNull() ?: 0.85f,
            quietHours = obj.bool("quietHours"),
            emailIntelOff = obj.bool("emailIntelOff"),
        )
    }.getOrNull()

    fun clear(preferences: SharedPreferences) = preferences.edit().remove(KEY).apply()

    private fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.strings(key: String): List<String> =
        (this[key] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()

    private fun JsonObject.bool(key: String): Boolean =
        this[key]?.jsonPrimitive?.content?.equals("true", ignoreCase = true) ?: false

    private fun JsonObject.int(key: String): Int =
        this[key]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
}

data class RadarUiState(
    val stage: Stage = Stage.ONBOARDING,
    val tab: RadarTab = RadarTab.RADAR,
    val theme: ThemeChoice = ThemeChoice.SWISS_LIGHT,
    val fontScale: Float = 1f,
    val apiBaseUrl: String = CvImportClient.DEFAULT_BASE_URL,
    val apiAuthToken: String = "",
    /** IANA zone id used for Quiet Hours and War Room follow-up scheduling. */
    val timezone: String = TimeZone.getDefault().id,
    val liveListings: List<Listing> = emptyList(),
    val discoveryInFlight: Boolean = false,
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
    /** Set when the current Job Deep Dive was opened by a notification/deep link. */
    val deepLinkJobId: String? = null,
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
    // Phase 3: War Room pipeline, outreach, interview prep and offers.
    val applications: List<ApplicationEntity> = emptyList(),
    val applySnapshots: List<ApplySnapshotEntity> = emptyList(),
    val applicationEvents: Map<String, List<ApplicationEventEntity>> = emptyMap(),
    val outreachDrafts: Map<String, List<OutreachDraftEntity>> = emptyMap(),
    val interviewNotes: Map<String, List<InterviewNoteEntity>> = emptyMap(),
    val offers: Map<String, List<OfferEntity>> = emptyMap(),
    val dueFollowUps: List<ApplicationEntity> = emptyList(),
    val selectedAppId: String? = null,
    val warRoomDetailTab: WarRoomDetailTab = WarRoomDetailTab.STAGE,
    // Phase 4: Inside Track contacts, opt-in inbox signals and filters.
    val contactsByApp: Map<String, List<HiringContactEntity>> = emptyMap(),
    val signalsByApp: Map<String, List<InboxSignalEntity>> = emptyMap(),
    val emailIntelEnabled: Boolean = false,
    val contactRoleFilter: String = "All",
) {
    val activePersona: Persona
        get() = personas.firstOrNull { it.id == activePersonaId } ?: personas.first()

    fun ranked(jobId: String): RankedListing? = feed.firstOrNull { it.listing.id == jobId }

    fun application(applicationId: String): ApplicationEntity? =
        applications.firstOrNull { it.applicationId == applicationId }

    fun applicationForJob(jobId: String): ApplicationEntity? =
        applications.firstOrNull { it.jobId == jobId }

    fun snapshot(snapshotId: String?): ApplySnapshotEntity? =
        snapshotId?.let { id -> applySnapshots.firstOrNull { it.snapshotId == id } }

    val activeApplicationCount: Int
        get() = applications.count { it.stage.asStage()?.isActive == true }

    val currentScore: Int?
        get() = audit?.displayedTotal

    val scoreDelta: Int?
        get() = if (audit != null && baselineScore != null) audit.displayedTotal - baselineScore else null
}

/**
 * Synthesizes the parent back stack for a notification/deep-link entry:
 * Radar root -> Job Deep Dive. Closing the job therefore returns to the feed.
 */
fun RadarUiState.deepLinkTo(jobId: String): RadarUiState = copy(
    stage = Stage.RADAR,
    tab = RadarTab.RADAR,
    openJobId = jobId,
    deepLinkJobId = jobId,
    urlCheck = null,
    sniper = null,
)

class RadarViewModel(application: Application) : AndroidViewModel(application) {

    private val preferences = application.getSharedPreferences("radar", Context.MODE_PRIVATE)

    // Built on Dispatchers.IO in init so SQLCipher's legacy plaintext export can
    // never block the first frame. The accessors stay non-null for every consumer
    // once init has completed.
    private var outboxRef: OutboxRepository? = null
    private var storeRef: ProfileStore? = null
    private var databaseRef: RadarDatabase? = null
    private val outbox: OutboxRepository
        get() = checkNotNull(outboxRef) { "Database is not ready yet" }
    private val store: ProfileStore
        get() = checkNotNull(storeRef) { "Database is not ready yet" }

    /** The tailored materials frozen at apply time, kept so "Save draft" can persist them. */
    private var pendingApplyDraft: CvDraftEntity? = null
    private val postedFirstMover = mutableSetOf<String>()

    private val savedOnboarding = OnboardingStore.load(preferences)
    private val notificationOptIn = preferences.getBoolean("notifications", false)

    var state by mutableStateOf(
        RadarUiState(
            theme = if (preferences.getBoolean("oled", false)) ThemeChoice.OLED_DARK
            else ThemeChoice.SWISS_LIGHT,
            fontScale = preferences.getFloat("font_scale", 1f),
            apiBaseUrl = CvImportClient.baseUrl(preferences),
            apiAuthToken = CvImportClient.authToken(preferences),
            timezone = preferences.getString("timezone", null)?.takeIf { it.isNotBlank() }
                ?: TimeZone.getDefault().id,
            emailIntelEnabled = preferences.getBoolean("email_intel", false),
            onboarding = (savedOnboarding ?: OnboardingDraft()).copy(
                notifications = notificationOptIn,
            ),
        ),
    )
        private set

    init {
        viewModelScope.launch {
            val database = try {
                withContext(Dispatchers.IO) { RadarDatabase.build(getApplication<Application>()) }
            } catch (e: Throwable) {
                // A missing SQLCipher native library (Robolectric screenshots) or
                // an undecryptable Keystore key must not take the process down;
                // the UI stays on its in-memory state and reports the problem.
                update {
                    it.copy(
                        message = e.message
                            ?: "Local database is unavailable. " +
                            "Export/clear app data or restore key.",
                    )
                }
                return@launch
            }
            databaseRef = database
            outboxRef = OutboxRepository(database.outboxDao())
            storeRef = ProfileStore(database)
            val feedback = outbox.loadFeedback()
            // Queued events survive a cold start and are replayed by WorkManager
            // against the backend; they are never marked synced locally.
            scheduleOutboxSync()
            val pending = outbox.pendingCount()
            val restored = withContext(Dispatchers.IO) { store.restore() }
            val draftRows = withContext(Dispatchers.IO) { store.allDrafts() }
            val exportRows = withContext(Dispatchers.IO) { store.exports() }
            val applicationRows = withContext(Dispatchers.IO) { store.allApplications() }
            val snapshotRows = withContext(Dispatchers.IO) { store.snapshots() }
            val eventRows = withContext(Dispatchers.IO) {
                applicationRows.associate { it.applicationId to store.applicationEvents(it.applicationId) }
            }
            val outreachRows = withContext(Dispatchers.IO) {
                applicationRows.associate { it.applicationId to store.outreachDrafts(it.applicationId) }
            }
            val interviewRows = withContext(Dispatchers.IO) {
                applicationRows.associate { it.applicationId to store.interviewNotes(it.applicationId) }
            }
            val offerRows = withContext(Dispatchers.IO) {
                applicationRows.associate { it.applicationId to store.offers(it.applicationId) }
            }
            val contactRows = withContext(Dispatchers.IO) {
                applicationRows.associate { it.applicationId to store.hiringContacts(it.applicationId) }
            }
            val signalRows = withContext(Dispatchers.IO) {
                applicationRows.associate { it.applicationId to store.inboxSignals(it.applicationId) }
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
                    applySnapshots = snapshotRows,
                    applicationEvents = eventRows,
                    outreachDrafts = outreachRows,
                    interviewNotes = interviewRows,
                    offers = offerRows,
                    contactsByApp = contactRows,
                    signalsByApp = signalRows,
                    dueFollowUps = dueFollowUps(applicationRows, System.currentTimeMillis()),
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
            if (restored != null) refreshLiveFeed()
        }
    }

    fun update(transform: (RadarUiState) -> RadarUiState) {
        val before = state
        val next = transform(before)
        state = next
        // Draft answers survive process death; the account password never does.
        if (next.stage == Stage.ONBOARDING && next.onboarding !== before.onboarding) {
            OnboardingStore.save(preferences, next.onboarding)
        }
    }

    fun consumeMessage() = update { it.copy(message = null) }

    fun clearUndo() = update { it.copy(undoDismiss = null) }

    // ---------------------------------------------------------------- onboarding

    fun updateOnboarding(transform: (OnboardingDraft) -> OnboardingDraft) =
        update { it.copy(onboarding = transform(it.onboarding)) }

    fun updateReview(transform: (ReviewDraft) -> ReviewDraft) = updateOnboarding {
        it.copy(review = transform(it.review))
    }

    /** Persist the notification opt-in so the runtime grant and later alerts agree. */
    fun setNotifications(enabled: Boolean) {
        preferences.edit().putBoolean("notifications", enabled).apply()
        updateOnboarding { it.copy(notifications = enabled) }
    }

    fun goToStep(step: Int) = updateOnboarding { it.copy(step = step.coerceIn(0, 10)) }

    fun backStep() {
        if (state.onboarding.parseStatus == "parsing") return
        updateOnboarding { it.copy(step = (it.step - 1).coerceAtLeast(0)) }
    }

    fun cancelParse() = updateOnboarding {
        it.copy(
            step = 3,
            parseStatus = "idle",
            parseStageLabel = "",
            parseError = "",
            backendStatus = "",
            backendStage = "",
        )
    }

    /** Sample text appears only after the user taps "Load sample". */
    fun loadSample() {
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

    fun buildManually() = updateOnboarding {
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

    fun canContinue(): Boolean {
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

    fun next() {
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
     * Local, deterministic pasted-text parsing. There are no fake progress
     * timers: the result is applied in one step and the stage label says which
     * parser produced it. Layout-aware PDF/DOCX parsing belongs to the backend.
     */
    fun startParse() {
        val text = state.onboarding.cvText
        if (text.isBlank()) {
            update { it.copy(message = "Paste CV text first, or build the profile manually.") }
            return
        }
        applyParsed(
            cv = CvTextParser.parse(text),
            source = "pasted",
            status = "done",
            stage = "Local section parser · deterministic",
        )
    }

    /** Uploads the real file bytes and shows only the stage/status the client reports. */
    fun importCvFile(bytes: ByteArray, fileName: String, mimeType: String) {
        if (state.onboarding.parseStatus == "parsing") return
        updateOnboarding {
            it.copy(
                step = 3,
                importSource = "uploaded",
                uploadedFileName = fileName,
                parseStatus = "parsing",
                parseStageLabel = "Uploading to the configured import service",
                parseError = "",
                backendStatus = "",
                backendStage = "",
                diagnostics = emptyList(),
            )
        }
        viewModelScope.launch {
            val allowHttp = CvImportClient.isDebuggable(getApplication())
            when (val result = CvImportClient.import(preferences, fileName, bytes, mimeType, allowHttp)) {
                is CvImportResult.Success -> applyParsed(
                    cv = result.cv,
                    source = "uploaded",
                    status = "done",
                    stage = "Backend import",
                    backendStatus = result.status,
                    backendStage = result.stage,
                    diagnostics = result.diagnostics,
                    fileName = fileName,
                )
                is CvImportResult.Failure -> updateOnboarding {
                    it.copy(
                        step = 3,
                        parseStatus = "error",
                        parseStageLabel = "Import unavailable",
                        parseError = result.error,
                        backendStatus = "failed",
                        diagnostics = listOf(result.error),
                    )
                }
            }
        }
    }

    private fun applyParsed(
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
        draft.copy(
            step = 3,
            fullName = draft.fullName.ifBlank { cv.fullName },
            importSource = source,
            uploadedFileName = fileName ?: draft.uploadedFileName,
            parseStatus = status,
            parseStageLabel = stage,
            parseError = "",
            backendStatus = backendStatus,
            backendStage = backendStage,
            diagnostics = diagnostics,
            review = review.copy(
                fullName = review.fullName.ifBlank { cv.fullName },
                contactEmail = review.contactEmail.ifBlank { cv.contactEmail.ifBlank { draft.email } },
                phone = review.phone.ifBlank { cv.phone },
                location = review.location.ifBlank { cv.location },
                linkedinUrl = review.linkedinUrl.ifBlank { cv.linkedinUrl },
                summary = review.summary.ifBlank { cv.summary },
                skills = review.skills.ifBlank { cv.skills.joinToString(", ") },
                bullets = cv.bullets,
                experiences = cv.experiences,
                education = cv.education,
                certifications = cv.certifications.joinToString(", "),
                projects = cv.projects.joinToString(", "),
            ),
        )
    }

    /** Infer a persona from confirmed experience; never overwrite a user edit. */
    fun suggestPersona() {
        val draft = state.onboarding
        val review = draft.review
        val titles = review.experiences.map { it.title.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(3)
            .ifEmpty { draft.targetTitles.split(",").map { it.trim() }.filter { it.isNotBlank() } }
        val location = review.location.ifBlank { draft.location }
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

    private fun inferSeniority(titles: List<String>): String {
        val joined = titles.joinToString(" ").lowercase()
        return when {
            "principal" in joined || "staff" in joined -> "Staff"
            "lead" in joined || "head of" in joined -> "Lead"
            "senior" in joined -> "Senior"
            "junior" in joined || "intern" in joined -> "Junior"
            else -> "Mid"
        }
    }

    private fun personaFromDraft(draft: OnboardingDraft): Persona {
        val titles = draft.targetTitles.split(",").map { it.trim() }.filter { it.isNotBlank() }
        val confirmedSkills = (draft.review.skills + "," + draft.review.extraSkills)
            .split(",").map { it.trim().lowercase() }.filter { it.isNotBlank() }
        val demand = (confirmedSkills + DemoData.personas.first().demandSkills).distinct().take(25)
        return DemoData.personas.first().copy(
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
        )
    }

    private fun derivedSkills(review: ReviewDraft, persona: Persona): List<String> {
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
    private fun demandSkills(persona: Persona): List<String> {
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

    private fun experienceIntervals(experiences: List<ExperienceEntry>) =
        experiences.mapNotNull { entry ->
            if (entry.startYm.isBlank()) return@mapNotNull null
            ExperienceMath.parseInterval(entry.startYm, entry.endYm.ifBlank { null })
        }

    /**
     * Recency uses the end date of the most recent structured role that mentions
     * the skill. A skill with no dated evidence gets `null`, which the audit
     * counts as zero coverage instead of pretending it was used this month.
     */
    private fun skillRecency(review: ReviewDraft, skills: List<String>): Map<String, Int?> {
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

    private fun monthsSince(ym: String, now: YearMonth): Int? {
        val index = ExperienceMath.parseYm(ym) ?: return null
        return ((now.year - index.year) * 12 + (now.monthValue - index.month)).coerceAtLeast(0)
    }

    private fun buildAudit(review: ReviewDraft, persona: Persona): CvAuditResult {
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

    private fun queueInputs(profile: Profile, review: ReviewDraft) = FixQueueInputs(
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

    private fun buildProfile(draft: OnboardingDraft, persona: Persona): Profile {
        val review = draft.review
        return Profile(
            fullName = review.fullName.ifBlank { draft.fullName }.ifBlank { "Your name" },
            contactEmail = review.contactEmail.ifBlank { draft.email },
            bullets = review.bullets.filter { it.isNotBlank() },
            persona = persona,
            skills = derivedSkills(review, persona),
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
    fun prepareProfile() {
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
    fun confirmProfile() {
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
        // Cold-start recovery: try cached/live discovery; never depend on DemoData.
        refreshLiveFeed()
        update {
            val next = it.copy(stage = Stage.RADAR, onboarding = it.onboarding.copy(step = 0))
            refreshFeed(next)
        }
        update {
            val msg = if (it.feed.isEmpty()) {
                "Radar ready · no feed yet. Broaden radius/roles or paste a Tier 3 job URL."
            } else "Radar ready"
            it.copy(message = msg)
        }
    }

    // ---------------------------------------------------------------------- feed

    private fun refreshFeed(current: RadarUiState): RadarUiState {
        val profile = current.profile ?: return current
        val active = current.dismissed.keys
        val sourceListings = when {
            current.liveListings.isNotEmpty() -> current.liveListings
            else -> emptyList() // no DemoData dependency for Radar; use cache/paste URL recovery
        }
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

    fun focusNext() = update {
        if (it.feed.isEmpty()) it else it.copy(focusIndex = (it.focusIndex + 1) % it.feed.size)
    }

    fun focusPrevious() = update {
        if (it.feed.isEmpty()) it else it.copy(focusIndex = (it.focusIndex - 1 + it.feed.size) % it.feed.size)
    }

    fun openJob(id: String) = update {
        it.copy(openJobId = id, deepLinkJobId = null, urlCheck = null, sniper = null)
    }

    /** Notification/deep-link entry: synthesizes the parent Radar -> Job stack. */
    fun openDeepLink(id: String) = update { it.deepLinkTo(id) }

    fun closeJob() = update {
        it.copy(openJobId = null, deepLinkJobId = null, urlCheck = null, applyInFlight = false, sniper = null)
    }

    fun toggleSave(id: String) {
        val saved = id in state.saved
        update { it.copy(saved = if (saved) it.saved - id else it.saved + id) }
        viewModelScope.launch {
            outbox.append(if (saved) OutboxTypes.UNSAVE else OutboxTypes.SAVE, id)
            scheduleOutboxSync()
            if (!saved) {
                withContext(Dispatchers.IO) {
                    ensureApplication(
                        jobId = id,
                        initialStage = ApplicationStage.SHORTLISTED,
                        note = "Saved to the War Room pipeline",
                    )
                }
                refreshWarRoom()
            }
            val pending = outbox.pendingCount()
            update { it.copy(pendingOutbox = pending) }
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
            scheduleOutboxSync()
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
            scheduleOutboxSync()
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
            scheduleOutboxSync()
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

    private var applyLaunchAtMs: Long = 0L
    private var applyReadyMarked: Boolean = false

    fun markApplyLaunched(url: String? = null) {
        applyLaunchAtMs = System.currentTimeMillis()
        applyReadyMarked = state.urlCheck?.ok == true
        update { it.copy(awaitingApplyReturn = true, urlCheck = null) }
    }

    /** Record Custom Tab lifecycle/navigation event (launch/pause). */
    fun recordCustomTabEvent(event: String, url: String? = null) {
        if ((event == "launch" || event == "pause") && applyLaunchAtMs == 0L) {
            applyLaunchAtMs = System.currentTimeMillis()
        }
    }

    /** Called when the app resumes after the Custom Tab; ask only if dwell >=20s or Ready to Apply. */
    fun onReturnFromApply() {
        val jobId = state.openJobId ?: return
        if (!state.awaitingApplyReturn) return
        val dwellMs = if (applyLaunchAtMs > 0L) System.currentTimeMillis() - applyLaunchAtMs else 0L
        val shouldPrompt = dwellMs >= 20_000L || applyReadyMarked
        applyLaunchAtMs = 0L
        applyReadyMarked = false
        if (!shouldPrompt) {
            update { it.copy(awaitingApplyReturn = false) }
            return
        }
        update { it.copy(awaitingApplyReturn = false, applyReturnPrompt = jobId) }
        viewModelScope.launch {
            outbox.append(OutboxTypes.APPLICATION_RETURNED, jobId)
            scheduleOutboxSync()
        }
    }

    fun completeApplication(completed: Boolean) {
        val jobId = state.applyReturnPrompt ?: return
        pendingApplyDraft = null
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
            scheduleOutboxSync()
            if (completed) {
                val listing = state.ranked(jobId)?.listing
                withContext(Dispatchers.IO) {
                    val application = ensureApplication(
                        jobId = jobId,
                        initialStage = ApplicationStage.SHORTLISTED,
                        note = "Application completed",
                    )
                    val applied = ensureApplied(
                        application = application,
                        note = "Marked applied after returning from the Custom Tab",
                    )
                    if (applied != null) persistOutreachSequence(applied, listing)
                }
                refreshWarRoom()
                triggerFollowUpNudgeNotification()
            }
            val pending = outbox.pendingCount()
            update { it.copy(pendingOutbox = pending) }
        }
    }

    fun saveDraftForJob(jobId: String) {
        val draft = pendingApplyDraft?.takeIf { it.jobId == jobId }
        if (draft == null) {
            update { it.copy(applyReturnPrompt = null, message = "Nothing to save for this application") }
            return
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.saveDraft(draft) }
            pendingApplyDraft = null
            update {
                it.copy(
                    applyReturnPrompt = null,
                    drafts = it.drafts + (
                        jobId to CvDraftInfo(
                            jobId = draft.jobId,
                            jobTitle = draft.jobTitle,
                            fitAfter = draft.fitAfter,
                            createdAt = draft.createdAt,
                            json = draft.sniperJson,
                        )
                        ),
                    message = "Draft saved · Tap the banner to keep editing",
                )
            }
        }
    }

    fun reportBrokenLink(jobId: String) {
        pendingApplyDraft = null
        update {
            it.copy(
                applyReturnPrompt = null,
                brokenLinks = it.brokenLinks + jobId,
                message = "Broken link reported",
            )
        }
        viewModelScope.launch {
            outbox.append(OutboxTypes.BROKEN_LINK, jobId, "Broken link")
            scheduleOutboxSync()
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
            if (isForbiddenHost(parsed.host)) {
                return@withContext UrlCheck(false, "Link resolves to a private or local address")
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

    /**
     * Spec 0.3 SSRF guard: refuse loopback, link-local, site-local, multicast and
     * IPv6 unique-local destinations before the app makes the request.
     */
    private fun isForbiddenHost(host: String): Boolean {
        if (host.isBlank()) return true
        val addresses = runCatching { java.net.InetAddress.getAllByName(host) }.getOrNull()
            ?: return true
        if (addresses.isEmpty()) return true
        return addresses.any { address ->
            address.isAnyLocalAddress ||
                address.isLoopbackAddress ||
                address.isLinkLocalAddress ||
                address.isSiteLocalAddress ||
                address.isMulticastAddress ||
                (address is java.net.Inet6Address &&
                    (address.address[0].toInt() and 0xfe) == 0xfc)
        }
    }

    // ------------------------------------------------------------------- CV Lab

    fun openTab(tab: RadarTab) {
        update { current ->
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
        if (tab == RadarTab.WAR_ROOM) {
            viewModelScope.launch {
                refreshWarRoom()
                checkFirstMoverAlerts()
                triggerFollowUpNudgeNotification()
            }
        }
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
        if (card.edited != null) {
            factDiffBlock(card.edited, answers = listOfNotNull(issue.bullet, card.answer))
                ?.let { reason ->
                    update {
                        it.copy(
                            message = "Fix blocked · $reason",
                            fixStates = it.fixStates + (issueId to card.copy(questionOpen = true)),
                        )
                    }
                    return
                }
        }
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
        // Live tailoring: the backend ranks verified profile facts against the
        // posting. The local engine above is already on screen, so an offline or
        // unauthenticated call simply keeps that local draft.
        if (current.apiAuthToken.isNotBlank()) {
            viewModelScope.launch {
                val allowHttp = CvImportClient.isDebuggable(getApplication())
                val remote = RemoteRadarClient.tailor(
                    preferences = preferences,
                    jobId = jobId,
                    jobDescription = listing.description,
                    masterFacts = profile.bullets,
                    allowHttp = allowHttp,
                )
                if (remote is RemoteOutcome.Ok) applyRemoteTailor(jobId, remote.value)
            }
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val application = ensureApplication(
                    jobId = jobId,
                    initialStage = ApplicationStage.SHORTLISTED,
                    note = "Opened Sniper review",
                )
                moveApplicationStage(
                    applicationId = application.applicationId,
                    nextStage = ApplicationStage.CV_DRAFT,
                    note = "Sniper CV draft opened",
                )
            }
            refreshWarRoom()
        }
    }

    /**
     * Map the backend's fact ranking onto the existing review model: bullets are
     * ordered by job-description overlap and the unmatched keyword hits become
     * suggested skills. Anything the service could not support becomes a
     * Fact-Diff question instead of output.
     */
    private fun applyRemoteTailor(jobId: String, remote: com.jobradar.app.data.RemoteTailor) {
        if (remote.bulletOrder.isEmpty()) return
        update { current ->
            val active = current.sniper ?: return@update current
            if (active.jobId != jobId) return@update current
            val byIndex = active.bullets.associateBy { it.sourceIndex }
            val ordered = remote.bulletOrder.mapNotNull { byIndex[it] } +
                active.bullets.filter { it.sourceIndex !in remote.bulletOrder }
            val originalOrder = active.bullets.map { it.sourceIndex }.sorted()
            val reorders = remote.bulletOrder.mapIndexedNotNull { position, sourceIndex ->
                val from = originalOrder.indexOf(sourceIndex)
                if (from < 0 || from == position) null else SniperReorderState(
                    sourceIndex = sourceIndex,
                    fromPosition = from,
                    toPosition = position,
                    decision = ReviewDecision.KEEP,
                )
            }
            current.copy(
                sniper = active.copy(
                    bullets = ordered,
                    reorders = reorders,
                    emphasizedSkills = (active.emphasizedSkills + remote.matchedKeywords)
                        .distinct().take(12),
                    questions = (active.questions + remote.questions).distinct(),
                ),
            )
        }
    }

    fun setSniperTab(index: Int) = update {
        val sniper = it.sniper ?: return@update it
        val tabs = SniperTab.entries
        it.copy(sniper = sniper.copy(tab = tabs[index.coerceIn(0, tabs.size - 1)]))
    }

    /**
     * Spec 1.2 Fact-Diff must also run on user-edited text, not only on the
     * generated proposal. Returns a clarification question when the edit adds a
     * claim that the profile, the job's own title/employer, or a Fix answer does
     * not support.
     */
    private fun factDiffBlock(proposal: String, answers: List<String> = emptyList()): String? {
        val current = state
        val profile = current.profile ?: return null
        val listing = current.sniper?.let { sniper -> current.ranked(sniper.jobId)?.listing }
        val result = FactDiffGuard.verify(
            proposal = proposal,
            sourceBullets = profile.bullets,
            answers = answers,
            extraEvidence = listOfNotNull(listing?.title, listing?.employer),
        )
        if (result.supported) return null
        return result.questions.firstOrNull()?.question
            ?: "The edit adds an unsupported ${result.rejected.first().kind.label}."
    }

    /**
     * Live, deterministic Fit Estimate: kept changes nudge it up, reverted or
     * skipped ones nudge it down. It is an estimate, never the employer's score.
     */
    private fun estimateFit(sniper: SniperState): Int {
        val cards = sniper.cards()
        val kept = cards.count { it.decision == ReviewDecision.KEEP } +
            sniper.coverParagraphs.count { it.decision == ReviewDecision.KEEP }
        val dropped = cards.count {
            it.decision == ReviewDecision.REVERTED || it.decision == ReviewDecision.SKIPPED
        } + sniper.coverParagraphs.count {
            it.decision == ReviewDecision.REVERTED || it.decision == ReviewDecision.SKIPPED
        }
        val delta = ((kept - dropped) * 2).coerceIn(-15, 15)
        return (sniper.fitBefore + delta).coerceIn(0, 100)
    }

    private fun mutateSniper(transform: (SniperState) -> SniperState) = update {
        val sniper = it.sniper ?: return@update it
        val next = transform(sniper)
        it.copy(sniper = next.copy(fitAfter = estimateFit(next)))
    }

    private fun SniperState.withCard(cardId: String, decision: ReviewDecision, edited: String?): SniperState {
        if (edited == null && decisionsUnchanged(cardId, decision)) return this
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

    fun editSniperChange(cardId: String, text: String) {
        factDiffBlock(text)?.let { reason ->
            update { it.copy(message = "Edit blocked · $reason") }
            return
        }
        mutateSniper { it.withCard(cardId, ReviewDecision.KEEP, text) }
    }

    fun keepCoverParagraph(index: Int) = mutateCover { paragraphs ->
        paragraphs.map { if (it.index == index) it.copy(decision = ReviewDecision.KEEP) else it }
    }

    fun revertCoverParagraph(index: Int) = mutateCover { paragraphs ->
        paragraphs.map { if (it.index == index) it.copy(decision = ReviewDecision.REVERTED) else it }
    }

    fun editCoverParagraph(index: Int, text: String) {
        factDiffBlock(text)?.let { reason ->
            update { it.copy(message = "Edit blocked · $reason") }
            return
        }
        mutateCover { paragraphs ->
            paragraphs.map {
                if (it.index == index) it.copy(decision = ReviewDecision.KEEP, edited = text) else it
            }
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

    /**
     * Regenerate the exact pending CV + Cover Letter PDFs shown in the PDF tab.
     *
     * The local PdfExport render is written first; when the caller is signed in
     * the server Typst compile replaces it, and any timeout, offline state or
     * unavailable Typst binary leaves the local bytes in place.
     */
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

        if (current.apiAuthToken.isBlank()) return
        val resume = buildResume(profile, sniper)
        val employer = current.ranked(sniper.jobId)?.listing?.employer.orEmpty()
        viewModelScope.launch {
            val allowHttp = CvImportClient.isDebuggable(getApplication())
            val remoteCv = withContext(Dispatchers.IO) {
                RemoteRadarClient.cvPdf(preferences, resume, sniper.templateId, allowHttp)
            }
            if (remoteCv is RemoteOutcome.Ok) {
                val file = withContext(Dispatchers.IO) {
                    writePreviewPdf("pending-cv-${sniper.jobId}-server.pdf", remoteCv.value)
                }
                update { cur ->
                    val active = cur.sniper ?: return@update cur
                    if (active.jobId != sniper.jobId) return@update cur
                    cur.copy(sniper = active.copy(cvPdfPath = file.absolutePath))
                }
            }
            val remoteCover = withContext(Dispatchers.IO) {
                RemoteRadarClient.coverPdf(
                    preferences = preferences,
                    fullName = profile.fullName,
                    company = employer,
                    role = sniper.jobTitle,
                    paragraphs = SniperContent.coverLetter(sniper),
                    allowHttp = allowHttp,
                )
            }
            if (remoteCover is RemoteOutcome.Ok) {
                val file = withContext(Dispatchers.IO) {
                    writePreviewPdf("pending-cover-${sniper.jobId}-server.pdf", remoteCover.value)
                }
                update { cur ->
                    val active = cur.sniper ?: return@update cur
                    if (active.jobId != sniper.jobId) return@update cur
                    cur.copy(sniper = active.copy(coverPdfPath = file.absolutePath))
                }
            }
        }
    }

    private fun writePreviewPdf(name: String, bytes: ByteArray): File {
        val dir = File(getApplication<Application>().filesDir, "preview").apply { mkdirs() }
        return File(dir, name).apply { writeBytes(bytes) }
    }

    /** The server's ResumeDocument contract, built from the reviewed profile. */
    private fun buildResume(profile: Profile, sniper: SniperState): JsonObject = buildJsonObject {
        put("full_name", profile.fullName)
        put("headline", profile.persona.targetTitles.firstOrNull().orEmpty())
        put("location", profile.location)
        put("email", profile.contactEmail)
        put("phone", profile.phone)
        put("summary", SniperContent.summary(sniper))
        val skills = SniperContent.skills(sniper).ifEmpty { profile.skills }
        put("skills", JsonArray(skills.map { JsonPrimitive(it) }))
        val sniperBullets = SniperContent.bullets(sniper)
        put(
            "experience",
            buildJsonArray {
                val experiences = profile.experiences
                if (experiences.isEmpty()) {
                    if (sniperBullets.isNotEmpty()) {
                        add(
                            buildJsonObject {
                                put("title", "Experience")
                                put("company", "")
                                put("period", "")
                                put("bullets", JsonArray(sniperBullets.map { JsonPrimitive(it) }))
                            },
                        )
                    }
                } else {
                    experiences.forEachIndexed { index, entry ->
                        val bullets = entry.bullets.ifEmpty {
                            if (index == 0) sniperBullets else emptyList()
                        }
                        add(
                            buildJsonObject {
                                put("title", entry.title)
                                put("company", entry.employer)
                                put(
                                    "period",
                                    listOf(entry.startYm, entry.endYm.ifBlank { "Present" })
                                        .filter { it.isNotBlank() }
                                        .joinToString(" – "),
                                )
                                put("bullets", JsonArray(bullets.map { JsonPrimitive(it) }))
                            },
                        )
                    }
                }
            },
        )
        put(
            "education",
            buildJsonArray {
                profile.education.forEach { entry ->
                    add(
                        buildJsonObject {
                            put("degree", entry.credential)
                            put("school", entry.institution)
                            put("year", entry.endYm)
                        },
                    )
                }
            },
        )
        put("certifications", JsonArray(profile.certifications.map { JsonPrimitive(it) }))
        put("languages", JsonArray(profile.languages.map { JsonPrimitive(it) }))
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
                it.copy(
                    exports = listOf(record.summary()) + it.exports,
                    message = "CV saved · $location",
                )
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
            pendingApplyDraft = CvDraftEntity(
                jobId = sniper.jobId,
                jobTitle = sniper.jobTitle,
                jobVersion = sniper.jobVersion,
                masterVersionId = sniper.masterVersionId,
                applyUrl = sniper.applyUrl,
                fitBefore = sniper.fitBefore,
                fitAfter = sniper.fitAfter,
                sniperJson = SniperCodec.encodeDraft(sniper),
                createdAt = System.currentTimeMillis(),
            )
            withContext(Dispatchers.IO) {
                store.saveSnapshot(snapshot)
                store.deleteDraft(sniper.jobId)
                val application = ensureApplication(
                    jobId = sniper.jobId,
                    initialStage = ApplicationStage.CV_DRAFT,
                    note = "Approved tailored application",
                )
                ensureReadyToApply(
                    application = application,
                    note = "CV r${sniper.cvRevision} and cover r${sniper.coverRevision} frozen",
                    snapshotId = snapshot.snapshotId,
                )
            }
            refreshWarRoom()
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
    fun saveDraft() {
        val sniper = state.sniper ?: return
        val ranked = state.ranked(sniper.jobId) ?: return
        val master = state.masterVersionId ?: state.currentVersionId ?: "unversioned"
        val entity = com.jobradar.app.data.CvDraftEntity(
            jobId = sniper.jobId,
            jobTitle = ranked.listing.title,
            jobVersion = sniper.jobVersion,
            masterVersionId = master,
            applyUrl = ranked.listing.applyUrl,
            fitBefore = sniper.fitBefore,
            fitAfter = sniper.fitAfter,
            sniperJson = "{}",
            createdAt = System.currentTimeMillis(),
        )
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.saveDraft(entity) }
            update {
                it.copy(
                    drafts = it.drafts + (sniper.jobId to com.jobradar.app.data.CvDraftInfo(sniper.jobId, ranked.listing.title, sniper.fitAfter, entity.createdAt, "{}")),
                    message = "Draft saved · Draft CV & Cover Letter Ready · Tap to Review",
                )
            }
        }
    }

    fun closeSniper() {
        val sniper = state.sniper ?: return
        val touched = sniper.summaryDecision != ReviewDecision.PROPOSED ||
            sniper.skillsDecision != ReviewDecision.PROPOSED ||
            sniper.bullets.any { it.decision != ReviewDecision.PROPOSED || it.edited != null } ||
            sniper.reorders.any { it.decision != ReviewDecision.PROPOSED } ||
            sniper.coverParagraphs.any { it.decision != ReviewDecision.PROPOSED || it.edited != null } ||
            sniper.cvRevision > 1 || sniper.coverRevision > 1
        if (!touched) {
            // Opening the sheet and backing out should not pin an empty draft banner.
            update { it.copy(sniper = null) }
            return
        }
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

    // ------------------------------------------------------------------ war room

    fun openWarRoom() {
        update { it.copy(tab = RadarTab.WAR_ROOM) }
        viewModelScope.launch {
            refreshWarRoom()
            checkFirstMoverAlerts()
            triggerFollowUpNudgeNotification()
        }
    }

    fun selectApplication(applicationId: String, tab: WarRoomDetailTab = WarRoomDetailTab.STAGE) =
        update { it.copy(selectedAppId = applicationId, warRoomDetailTab = tab) }

    fun clearSelectedApplication() =
        update { it.copy(selectedAppId = null, warRoomDetailTab = WarRoomDetailTab.STAGE) }

    fun setWarRoomDetailTab(tab: WarRoomDetailTab) = update { it.copy(warRoomDetailTab = tab) }

    /** Refresh due nudges without touching persisted rows. */
    fun refreshFollowUpNudges() = update {
        it.copy(dueFollowUps = dueFollowUps(it.applications, System.currentTimeMillis()))
    }

    fun transitionApplication(applicationId: String, nextStage: ApplicationStage, note: String?) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                moveApplicationStage(
                    applicationId = applicationId,
                    nextStage = nextStage,
                    note = note?.ifBlank { "Manual stage change" } ?: "Manual stage change",
                )
            }
            refreshWarRoom()
            triggerFollowUpNudgeNotification()
        }
    }

    // -------------------------------------------------------------- inside track

    fun addHiringContact(
        applicationId: String,
        name: String,
        roleTitle: String,
        email: String,
        verification: String,
        catchAllDomain: Boolean,
        sourceNote: String,
    ) {
        if (applicationId.isBlank() || email.isBlank()) {
            update { it.copy(message = "A contact needs an application and an email address") }
            return
        }
        val safeVerification = verification.trim().uppercase()
            .takeIf { it in ContactVerification.ALL } ?: ContactVerification.UNKNOWN
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                store.saveHiringContact(
                    HiringContactEntity(
                        contactId = UUID.randomUUID().toString(),
                        applicationId = applicationId,
                        name = name.trim(),
                        roleTitle = roleTitle.trim(),
                        email = email.trim().lowercase(),
                        verification = safeVerification,
                        catchAllDomain = catchAllDomain,
                        sourceNote = sourceNote.trim(),
                        createdAt = System.currentTimeMillis(),
                    ),
                )
            }
            refreshWarRoom()
        }
    }

    /**
     * Live Inside Track research: the backend classifies the contact and infers
     * a pattern email from the company domain. Nothing is upgraded beyond the
     * verification level the service reports.
     */
    fun revealHiringTeam(
        applicationId: String,
        companyDomain: String,
        contactName: String,
        contactRole: String,
    ) {
        val application = state.application(applicationId) ?: return
        if (state.apiAuthToken.isBlank()) {
            update { it.copy(message = "Sign in to reveal the hiring team.") }
            return
        }
        if (companyDomain.isBlank()) {
            update { it.copy(message = "Enter the company domain, e.g. acme.com") }
            return
        }
        viewModelScope.launch {
            val allowHttp = CvImportClient.isDebuggable(getApplication())
            val result = RemoteRadarClient.research(
                preferences = preferences,
                jobId = application.jobId,
                companyDomain = companyDomain,
                contactName = contactName,
                contactRole = contactRole,
                allowHttp = allowHttp,
            )
            when (result) {
                is RemoteOutcome.Ok -> {
                    val contact = result.value
                    val verification = when (contact.verification.lowercase()) {
                        "public_verified" -> ContactVerification.PUBLIC_VERIFIED
                        "pattern_inferred" -> ContactVerification.PATTERN_INFERRED
                        "smtp_deliverable" -> ContactVerification.SMTP_DELIVERABLE
                        else -> ContactVerification.UNKNOWN
                    }
                    withContext(Dispatchers.IO) {
                        store.saveHiringContact(
                            HiringContactEntity(
                                contactId = contact.contactId.ifBlank { UUID.randomUUID().toString() },
                                applicationId = applicationId,
                                name = contact.name,
                                roleTitle = contact.roleTitle,
                                email = contact.email.lowercase(),
                                verification = verification,
                                catchAllDomain = contact.catchAllDomain,
                                sourceNote = contact.sourceNote,
                                createdAt = System.currentTimeMillis(),
                            ),
                        )
                    }
                    refreshWarRoom()
                    update { it.copy(message = "Inside Track verified ${contact.email}") }
                }
                is RemoteOutcome.Error -> update { it.copy(message = result.message) }
            }
        }
    }

    /** Inbox intelligence is opt-in; the preference and the toggle move together. */
    fun setEmailIntelEnabled(enabled: Boolean) {
        preferences.edit().putBoolean("email_intel", enabled).apply()
        update { it.copy(emailIntelEnabled = enabled) }
    }

    fun setContactRoleFilter(filter: String) = update { it.copy(contactRoleFilter = filter.ifBlank { "All" }) }

    /**
     * Stores an opt-in inbox signal as a suggestion only. It never touches the
     * application's stage; the user confirms the suggested move explicitly.
     */
    fun recordInboxSignal(
        applicationId: String,
        senderDomain: String,
        subjectSummary: String,
        kind: String,
    ) {
        if (!state.emailIntelEnabled || applicationId.isBlank()) return
        val normalizedKind = kind.trim().uppercase().ifBlank { "UNKNOWN" }
        val suggested = suggestedStageForSignal(normalizedKind)
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                store.saveInboxSignal(
                    InboxSignalEntity(
                        signalId = UUID.randomUUID().toString(),
                        applicationId = applicationId,
                        senderDomain = senderDomain.trim().lowercase(),
                        subjectSummary = subjectSummary.trim(),
                        kind = normalizedKind,
                        suggestedStage = suggested.name,
                        status = InboxSignalStatus.PENDING,
                        createdAt = System.currentTimeMillis(),
                    ),
                )
            }
            refreshWarRoom()
        }
    }

    /** The only path from a signal to a stage change, and only on user tap. */
    fun confirmInboxSignalStage(signalId: String) {
        viewModelScope.launch {
            val signal = withContext(Dispatchers.IO) { store.inboxSignalById(signalId) } ?: return@launch
            if (signal.status != InboxSignalStatus.PENDING) return@launch
            val target = ApplicationStage.fromStored(signal.suggestedStage)
            withContext(Dispatchers.IO) {
                store.saveInboxSignal(signal.copy(status = InboxSignalStatus.CONFIRMED))
            }
            refreshWarRoom()
            if (target != null) {
                transitionApplication(
                    applicationId = signal.applicationId,
                    nextStage = target,
                    note = "Confirmed inbox signal: ${signal.subjectSummary}",
                )
            }
        }
    }

    fun dismissInboxSignal(signalId: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val signal = store.inboxSignalById(signalId) ?: return@withContext
                store.saveInboxSignal(signal.copy(status = InboxSignalStatus.DISMISSED))
            }
            refreshWarRoom()
        }
    }

    private fun suggestedStageForSignal(kind: String): ApplicationStage = when (kind) {
        "INTERVIEW", "INTERVIEW_INVITE" -> ApplicationStage.INTERVIEW
        "ASSESSMENT", "TAKE_HOME", "CODING_CHALLENGE" -> ApplicationStage.ASSESSMENT
        "FINAL_INTERVIEW", "ONSITE" -> ApplicationStage.FINAL_INTERVIEW
        "OFFER" -> ApplicationStage.OFFER
        "NEGOTIATION" -> ApplicationStage.NEGOTIATION
        "SCREENING", "RECRUITER_SCREEN" -> ApplicationStage.SCREENING
        "REJECTION", "REJECTED" -> ApplicationStage.REJECTED
        "WITHDRAWAL", "WITHDRAWN" -> ApplicationStage.WITHDRAWN
        "ACKNOWLEDGEMENT", "ACKNOWLEDGED", "APPLICATION_RECEIVED" ->
            ApplicationStage.APPLIED
        else -> ApplicationStage.APPLIED
    }

    fun saveApplicationNotes(applicationId: String, notes: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val current = store.applicationById(applicationId) ?: return@withContext
                store.saveApplication(
                    current.copy(
                        notes = notes,
                        updatedAt = System.currentTimeMillis(),
                        version = current.version + 1,
                    ),
                )
            }
            refreshWarRoom()
        }
    }

    fun updateOutreachDraft(draftId: String, subject: String, body: String, status: String) {
        val safeStatus = status.trim().uppercase()
            .takeIf { it in setOf("DRAFT", "SENT", "SKIPPED") }
            ?: "DRAFT"
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val current = store.outreachDraftById(draftId) ?: return@withContext
                store.saveOutreachDraft(
                    current.copy(
                        subject = subject,
                        body = body,
                        status = safeStatus,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            refreshWarRoom()
        }
    }

    fun generateInterviewPrep(applicationId: String) {
        val application = state.application(applicationId) ?: return
        val profile = state.profile ?: return
        val listing = state.ranked(application.jobId)?.listing
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val target = listing?.let { tailorTarget(it) } ?: TailorTarget(
                    jobTitle = application.jobTitle,
                    employer = application.employer,
                    description = application.notes.orEmpty(),
                    skills = emptyList(),
                    seniority = state.activePersona.seniority,
                    personaTitles = state.activePersona.targetTitles,
                )
                val dossier = InterviewPrepEngine.build(
                    bullets = profile.bullets,
                    skills = profile.skills,
                    target = target,
                )
                val existing = store.interviewNotes(applicationId).firstOrNull()
                store.saveInterviewNote(
                    InterviewNoteEntity(
                        interviewId = existing?.interviewId ?: UUID.randomUUID().toString(),
                        applicationId = applicationId,
                        stageLabel = application.stage,
                        scheduledAt = existing?.scheduledAt,
                        prepJson = formatInterviewPrep(dossier),
                        notes = existing?.notes.orEmpty(),
                        outcome = existing?.outcome.orEmpty(),
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            refreshWarRoom()
        }
    }

    fun saveInterviewNotes(
        applicationId: String,
        stageLabel: String,
        notes: String,
        outcome: String,
    ) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val existing = store.interviewNotes(applicationId).firstOrNull()
                store.saveInterviewNote(
                    InterviewNoteEntity(
                        interviewId = existing?.interviewId ?: UUID.randomUUID().toString(),
                        applicationId = applicationId,
                        stageLabel = stageLabel.ifBlank { existing?.stageLabel.orEmpty() },
                        scheduledAt = existing?.scheduledAt,
                        prepJson = existing?.prepJson.orEmpty(),
                        notes = notes,
                        outcome = outcome,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            refreshWarRoom()
        }
    }

    fun saveOffer(
        applicationId: String,
        baseSalary: Long,
        currency: String,
        bonusOrEquity: String,
        notes: String,
        decision: String,
    ) {
        val safeDecision = decision.trim().uppercase().takeIf {
            it in setOf(
                OfferDecision.PENDING.name,
                OfferDecision.ACCEPTED.name,
                OfferDecision.DECLINED.name,
                OfferDecision.NEGOTIATING.name,
            )
        } ?: OfferDecision.PENDING.name
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val existing = store.offers(applicationId).firstOrNull()
                store.saveOffer(
                    OfferEntity(
                        offerId = existing?.offerId ?: UUID.randomUUID().toString(),
                        applicationId = applicationId,
                        baseSalary = baseSalary,
                        currency = currency.ifBlank { "USD" },
                        bonusOrEquity = bonusOrEquity,
                        notes = notes,
                        decision = safeDecision,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            refreshWarRoom()
        }
    }

    /**
     * Posts at most one First-Mover alert per fresh listing and session. The
     * threshold, quiet hours and notification opt-in are all checked before the
     * channel is touched; a missing permission silently skips posting.
     */
    fun checkFirstMoverAlerts() {
        val enabled = state.onboarding.notifications ||
            preferences.getBoolean("notifications", false)
        if (!enabled) return
        val threshold = state.onboarding.firstMoverThreshold.coerceIn(0.70f, 0.95f)
        val hour = RadarNotifications.hourOfDay(state.timezone)
        val alert = state.feed
            .asSequence()
            .filter { it.listing.postedHoursAgo <= 24.0 && it.score.eligible }
            .filter {
                shouldFireFirstMoverAlert(
                    matchScore = it.score.score,
                    threshold = threshold,
                    quietHoursEnabled = state.onboarding.quietHours,
                    hourOfDay = hour,
                    notificationsEnabled = true,
                )
            }
            .filter { it.listing.id !in postedFirstMover }
            .maxByOrNull { it.score.score }
            ?: return
        val context = getApplication<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        postedFirstMover += alert.listing.id
        RadarNotifications.ensureChannel(context)
        val text = "${alert.percent}% match · ${alert.listing.title} at ${alert.listing.employer}"
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            context,
            NOTIFICATION_FIRST_MOVER_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, RadarNotifications.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("First-Mover match")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        context.getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_FIRST_MOVER_ID, notification)
    }

    fun triggerFollowUpNudgeNotification() {        val enabled = state.onboarding.notifications ||
            preferences.getBoolean("notifications", false)
        if (!enabled || state.dueFollowUps.isEmpty()) return
        // War Room nudges follow the same Quiet Hours window as First-Mover alerts.
        if (RadarNotifications.isQuietHours(state.onboarding.quietHours, state.timezone)) return
        val context = getApplication<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        RadarNotifications.ensureChannel(context)
        val first = state.dueFollowUps.first()
        val count = state.dueFollowUps.size
        val text = if (count == 1) {
            "Follow up on ${first.jobTitle} at ${first.employer}"
        } else {
            "$count applications are due for their 4-day follow-up"
        }
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            context,
            NOTIFICATION_FOLLOW_UP_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, RadarNotifications.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("4-day follow-up due")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        context.getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_FOLLOW_UP_ID, notification)
    }

    private fun followUpFor(stage: ApplicationStage, now: Long): Long? = when (stage) {
        ApplicationStage.APPLIED -> now + FOLLOW_UP_WINDOW_MS
        else -> null
    }

    private suspend fun ensureApplication(
        jobId: String,
        initialStage: ApplicationStage,
        note: String,
    ): ApplicationEntity {
        val existing = store.applicationByJob(jobId)
        if (existing != null) return existing
        val listing = state.ranked(jobId)?.listing
        val now = System.currentTimeMillis()
        val application = ApplicationEntity(
            applicationId = UUID.randomUUID().toString(),
            jobId = jobId,
            jobTitle = listing?.title ?: "Saved role",
            employer = listing?.employer ?: "Unknown employer",
            stage = initialStage.name,
            snapshotId = null,
            applyUrl = listing?.applyUrl,
            notes = "",
            nextFollowUpAt = followUpFor(initialStage, now),
            createdAt = now,
            updatedAt = now,
            version = 1,
        )
        store.saveApplication(application)
        store.addApplicationEvent(
            ApplicationEventEntity(
                eventId = UUID.randomUUID().toString(),
                applicationId = application.applicationId,
                fromStage = null,
                toStage = initialStage.name,
                note = note,
                createdAt = now,
            ),
        )
        outbox.appendOnce(
            eventId = "app-open-${application.applicationId}-${initialStage.name}",
            type = OutboxTypes.APPLICATION_STAGE,
            jobId = jobId,
            reason = note,
        )
        return application
    }

    private suspend fun moveApplicationStage(
        applicationId: String,
        nextStage: ApplicationStage,
        note: String,
        snapshotId: String? = null,
    ): ApplicationEntity? {
        val current = store.applicationById(applicationId) ?: return null
        val currentStage = current.stage.asStage() ?: return null
        val now = System.currentTimeMillis()
        if (nextStage == currentStage) {
            if (snapshotId == null || current.snapshotId == snapshotId) return current
            val linked = current.copy(snapshotId = snapshotId, updatedAt = now)
            store.saveApplication(linked)
            return linked
        }
        if (!WarRoomTransitions.canTransition(currentStage, nextStage)) return null
        val updated = current.copy(
            stage = nextStage.name,
            snapshotId = snapshotId ?: current.snapshotId,
            updatedAt = now,
            version = current.version + 1,
            nextFollowUpAt = followUpFor(nextStage, now),
        )
        store.saveApplication(updated)
        store.addApplicationEvent(
            ApplicationEventEntity(
                eventId = UUID.randomUUID().toString(),
                applicationId = applicationId,
                fromStage = current.stage,
                toStage = nextStage.name,
                note = note,
                createdAt = now,
            ),
        )
        outbox.appendOnce(
            eventId = "app-stage-$applicationId-${nextStage.name}-${updated.version}",
            type = OutboxTypes.APPLICATION_STAGE,
            jobId = updated.jobId,
            reason = note,
        )
        return updated
    }

    /**
     * Walks whatever active stage the application is in through the honest
     * pre-apply pipeline before applying. The user's explicit "Applied" answer is
     * the authority; no employer response is ever inferred.
     */
    private suspend fun ensureApplied(
        application: ApplicationEntity,
        note: String,
    ): ApplicationEntity? {
        val start = application.stage.asStage() ?: return application
        if (start.isTerminal) return application
        if (start.ordinal >= ApplicationStage.APPLIED.ordinal) return application
        var current = application
        listOf(
            ApplicationStage.SHORTLISTED,
            ApplicationStage.CV_DRAFT,
            ApplicationStage.READY_TO_APPLY,
        ).forEach { target ->
            val stage = current.stage.asStage() ?: return@forEach
            if (stage == target) return@forEach
            if (WarRoomTransitions.canTransition(stage, target)) {
                moveApplicationStage(
                    applicationId = current.applicationId,
                    nextStage = target,
                    note = "Pipeline advanced while confirming the application",
                )?.let { moved -> current = moved }
            }
        }
        return moveApplicationStage(
            applicationId = current.applicationId,
            nextStage = ApplicationStage.APPLIED,
            note = note,
        ) ?: store.applicationById(current.applicationId)
    }

    /** Chains Sniper approval through CV_DRAFT to READY_TO_APPLY with its snapshot. */
    private suspend fun ensureReadyToApply(
        application: ApplicationEntity,
        note: String,
        snapshotId: String,
    ): ApplicationEntity? {
        val start = application.stage.asStage() ?: return application
        if (start.isTerminal || start.ordinal > ApplicationStage.READY_TO_APPLY.ordinal) {
            return application
        }
        var current = application
        listOf(
            ApplicationStage.SHORTLISTED,
            ApplicationStage.CV_DRAFT,
        ).forEach { target ->
            val stage = current.stage.asStage() ?: return@forEach
            if (stage == target) return@forEach
            if (WarRoomTransitions.canTransition(stage, target)) {
                moveApplicationStage(
                    applicationId = current.applicationId,
                    nextStage = target,
                    note = "Preparing the tailored application",
                )?.let { moved -> current = moved }
            }
        }
        return moveApplicationStage(
            applicationId = current.applicationId,
            nextStage = ApplicationStage.READY_TO_APPLY,
            note = note,
            snapshotId = snapshotId,
        ) ?: current
    }

    private suspend fun persistOutreachSequence(
        application: ApplicationEntity,
        listing: Listing?,
    ) {
        if (store.outreachDrafts(application.applicationId).isNotEmpty()) return
        val profile = state.profile ?: return
        val target = listing?.let { tailorTarget(it) } ?: TailorTarget(
            jobTitle = application.jobTitle,
            employer = application.employer,
            description = application.notes.orEmpty(),
            skills = emptyList(),
            seniority = state.activePersona.seniority,
            personaTitles = state.activePersona.targetTitles,
        )
        val drafts = OutreachEngine.buildSequence(
            profileName = profile.fullName,
            bullets = profile.bullets,
            skills = profile.skills,
            target = target,
        )
        val now = System.currentTimeMillis()
        val dayOffset = mapOf(
            1 to 0L,
            4 to 4L * 24 * 60 * 60 * 1000,
            9 to 9L * 24 * 60 * 60 * 1000,
        )
        drafts.forEach { draft ->
            store.saveOutreachDraft(
                OutreachDraftEntity(
                    draftId = UUID.randomUUID().toString(),
                    applicationId = application.applicationId,
                    touchDay = draft.touchDay,
                    channel = "email",
                    subject = draft.subject,
                    body = draft.body,
                    status = "draft",
                    scheduledAt = now + (dayOffset[draft.touchDay] ?: 0L),
                    updatedAt = now,
                ),
            )
        }
    }

    private suspend fun refreshWarRoom() {
        val applications = withContext(Dispatchers.IO) { store.allApplications() }
        val snapshots = withContext(Dispatchers.IO) { store.snapshots() }
        val events = withContext(Dispatchers.IO) {
            applications.associate { it.applicationId to store.applicationEvents(it.applicationId) }
        }
        val drafts = withContext(Dispatchers.IO) {
            applications.associate { it.applicationId to store.outreachDrafts(it.applicationId) }
        }
        val notes = withContext(Dispatchers.IO) {
            applications.associate { it.applicationId to store.interviewNotes(it.applicationId) }
        }
        val offers = withContext(Dispatchers.IO) {
            applications.associate { it.applicationId to store.offers(it.applicationId) }
        }
        val contacts = withContext(Dispatchers.IO) {
            applications.associate { it.applicationId to store.hiringContacts(it.applicationId) }
        }
        val signals = withContext(Dispatchers.IO) {
            applications.associate { it.applicationId to store.inboxSignals(it.applicationId) }
        }
        val now = System.currentTimeMillis()
        update { current ->
            current.copy(
                applications = applications,
                applySnapshots = snapshots,
                applicationEvents = events,
                outreachDrafts = drafts,
                interviewNotes = notes,
                offers = offers,
                contactsByApp = contacts,
                signalsByApp = signals,
                dueFollowUps = dueFollowUps(applications, now),
            )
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

    /**
     * IANA timezone for Quiet Hours and follow-up scheduling. It is persisted
     * locally first and mirrored to the backend when the caller is signed in;
     * the local value always wins, so an unsupported server key is harmless.
     */
    fun setTimezone(zoneId: String) {
        val resolved = RadarNotifications.zoneOf(zoneId).id
        if (resolved == state.timezone) return
        preferences.edit().putString("timezone", resolved).apply()
        update { it.copy(timezone = resolved, message = "Quiet hours use $resolved") }
        if (state.apiAuthToken.isBlank()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                RemoteRadarClient.patchPreferences(
                    preferences = preferences,
                    patch = buildJsonObject { put("timezone", resolved) },
                    allowHttp = CvImportClient.isDebuggable(getApplication()),
                )
            }
        }
    }

    /**
     * AndroidX Credential Manager Google Sign-In. The returned Google ID token is
     * exchanged by [AuthClient.google] for the same backend tokens the
     * email/password flow issues.
     */
    fun continueWithGoogle(activity: Activity?) {
        if (activity == null) {
            update { it.copy(message = "Google Sign-In needs a foreground activity.") }
            return
        }
        val clientId = getApplication<Application>()
            .getString(R.string.google_server_client_id).trim()
        if (clientId.isBlank()) {
            update { it.copy(message = "Google Sign-In is not configured for this build.") }
            return
        }
        viewModelScope.launch {
            val idToken = runCatching { GoogleSignIn.idToken(activity, clientId) }.getOrNull()
            if (idToken.isNullOrBlank()) {
                update { it.copy(message = "Google Sign-In was cancelled.") }
                return@launch
            }
            val allowHttp = CvImportClient.isDebuggable(getApplication())
            when (val result = com.jobradar.app.data.AuthClient.google(preferences, idToken, allowHttp)) {
                is com.jobradar.app.data.AuthResult.Success -> {
                    scheduleOutboxSync()
                    update { it.copy(apiAuthToken = result.accessToken, message = "Signed in with Google") }
                    refreshLiveFeed()
                }
                is com.jobradar.app.data.AuthResult.Failure -> update { it.copy(message = result.error) }
            }
        }
    }

    /** Backend base URL for CV import; only http(s) origins are accepted. */
    fun setApiBaseUrl(value: String) {
        val candidate = value.trim().trimEnd('/')
        val allowHttp = CvImportClient.isDebuggable(getApplication())
        val valid = runCatching { java.net.URL(candidate) }.getOrNull()
            ?.let { CvImportClient.isAllowedUrl(it, allowHttp) } == true
        if (!valid) {
            update {
                it.copy(
                    message = if (allowHttp) {
                        "Enter an http(s) API base URL, e.g. ${CvImportClient.DEFAULT_BASE_URL}"
                    } else {
                        "Release builds require an https:// API base URL"
                    },
                )
            }
            return
        }
        preferences.edit().putString(CvImportClient.PREFS_KEY, candidate).apply()
        update { it.copy(apiBaseUrl = candidate, message = "Import service set to $candidate") }
    }

    fun setApiAuthToken(token: String) {
        val clean = token.trim()
        preferences.edit().putString(CvImportClient.TOKEN_PREFS_KEY, clean).apply()
        update {
            it.copy(
                apiAuthToken = clean,
                message = if (clean.isBlank()) "Backend token cleared" else "Backend token saved",
            )
        }
        refreshLiveFeed()
    }

    /** Google Play Billing hook: verifies purchase token with backend endpoint. */
    fun verifyPlayBilling(purchaseToken: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                AuthClient.verifyPlayPurchase(preferences, purchaseToken, CvImportClient.isDebuggable(getApplication()))
            }
            update { it.copy(message = result) }
        }
    }

    /** Cold-start recovery: paste a Tier 3 job URL and add to feed. */
    fun addPastedJobUrl(url: String) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http")) {
            update { it.copy(message = "Paste a valid job URL (https://...)") }
            return
        }
        val listing = com.jobradar.app.data.Listing(
            id = "pasted-${trimmed.hashCode()}",
            title = "Pasted role",
            employer = "Pasted URL",
            location = "Unknown",
            remote = false,
            employmentType = "Full-Time",
            salaryMin = null,
            salaryMax = null,
            description = "User-provided Tier 3 job URL. Open to review and apply.",
            skills = emptyList(),
            postedHoursAgo = 0.0,
            sourceTier = 3,
            sourceLabel = "Pasted URL",
            applyUrl = trimmed,
            trust = com.jobradar.core.trust.TrustDraft(
                employer = com.jobradar.core.trust.EmployerLegitimacy.UNKNOWN,
                listing = com.jobradar.core.trust.ListingAuthenticity.UNVERIFIED,
                activity = com.jobradar.core.trust.RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
                evidence = listOf("User pasted URL (Tier 3)"),
            ),
        )
        update {
            val merged = (listOf(listing) + it.liveListings).distinctBy { l -> l.id }
            refreshFeed(it.copy(liveListings = merged, message = "Added pasted job URL to Radar"))
        }
    }

    private fun scheduleOutboxSync() {
        val constraints = androidx.work.Constraints.Builder()
            .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
            .build()
        val req = androidx.work.OneTimeWorkRequestBuilder<com.jobradar.app.data.OutboxSyncWorker>()
            .setConstraints(constraints)
            // 30s -> 2m -> 10m -> 1h style exponential retry for failed replays.
            .setBackoffCriteria(
                androidx.work.BackoffPolicy.EXPONENTIAL,
                30,
                java.util.concurrent.TimeUnit.SECONDS,
            )
            .build()
        androidx.work.WorkManager.getInstance(getApplication()).enqueueUniqueWork(
            "outbox_sync",
            androidx.work.ExistingWorkPolicy.REPLACE,
            req,
        )
    }

    fun authenticateBackend(register: Boolean, email: String, password: String, fullName: String) {
        viewModelScope.launch {
            val allowHttp = CvImportClient.isDebuggable(getApplication())
            when (val res = com.jobradar.app.data.AuthClient.authenticate(preferences, register, email, password, fullName, allowHttp)) {
                is com.jobradar.app.data.AuthResult.Success -> {
                    scheduleOutboxSync()
                    update { it.copy(apiAuthToken = res.accessToken, message = "Signed in to backend") }
                    refreshLiveFeed()
                }
                is com.jobradar.app.data.AuthResult.Failure -> update { it.copy(message = res.error) }
            }
        }
    }

    fun syncLiveBoard(connector: String, board: String) {
        if (board.isBlank() || state.discoveryInFlight) return
        update { it.copy(discoveryInFlight = true) }
        viewModelScope.launch {
            val allowHttp = CvImportClient.isDebuggable(getApplication())
            when (val res = com.jobradar.app.data.DiscoveryClient.scan(preferences, connector, board, allowHttp)) {
                is com.jobradar.app.data.DiscoveryResult.Success -> {
                    update { cur ->
                        val merged = (res.listings + cur.liveListings).distinctBy { it.id }
                        refreshFeed(
                            cur.copy(
                                liveListings = merged,
                                discoveryInFlight = false,
                                message = "Synced ${res.listings.size} live listing(s) from $connector/$board",
                            ),
                        )
                    }
                    refreshLiveFeed()
                }
                is com.jobradar.app.data.DiscoveryResult.Failure -> update {
                    it.copy(discoveryInFlight = false, message = res.error)
                }
            }
        }
    }

    /**
     * Pull the tenant feed from the backend (and Room cache for cold start) into Radar.
     * No DemoData dependency.
     */
    private fun refreshLiveFeed() {
        if (state.discoveryInFlight) return
        viewModelScope.launch {
            val cached = withContext(Dispatchers.IO) { runCatching { store.cachedListings() }.getOrDefault(emptyList()) }
            if (cached.isNotEmpty()) {
                update { refreshFeed(it.copy(liveListings = cached)) }
            }
            if (state.apiAuthToken.isBlank()) {
                if (cached.isEmpty()) update { it.copy(message = "No feed yet. Broaden radius/adjacent roles or paste a Tier 3 job URL.") }
                return@launch
            }
            update { it.copy(discoveryInFlight = true) }
            val allowHttp = CvImportClient.isDebuggable(getApplication())
            when (val res = com.jobradar.app.data.DiscoveryClient.fetchFeed(preferences, allowHttp)) {
                is com.jobradar.app.data.DiscoveryResult.Success -> {
                    withContext(Dispatchers.IO) { runCatching { store.saveCachedListings(res.listings) } }
                    update {
                        refreshFeed(
                            it.copy(
                                liveListings = if (res.listings.isEmpty()) it.liveListings else res.listings,
                                discoveryInFlight = false,
                                message = when {
                                    res.listings.isNotEmpty() -> "Live feed · ${res.listings.size} listing(s)"
                                    it.liveListings.isEmpty() -> "No feed yet. Broaden radius/adjacent roles or paste a Tier 3 job URL."
                                    else -> it.message
                                },
                            ),
                        )
                    }
                    checkFirstMoverAlerts()
                }
                is com.jobradar.app.data.DiscoveryResult.Failure -> update {
                    it.copy(
                        discoveryInFlight = false,
                        message = if (it.liveListings.isEmpty()) "No feed yet. Broaden radius/adjacent roles or paste a Tier 3 job URL." else res.error,
                    )
                }
            }
        }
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
            put(
                "exported_pdfs",
                kotlinx.serialization.json.buildJsonArray {
                    current.exports.forEach { summary ->
                        add(
                            kotlinx.serialization.json.buildJsonObject {
                                put("kind", summary.kind)
                                put("label", summary.label)
                                put("file", summary.fileName)
                                put("created_at", summary.createdAt)
                            },
                        )
                    }
                },
            )
        }
        val app = getApplication<Application>()
        val dir = File(app.filesDir, "exports").apply { mkdirs() }
        val file = File(dir, "radar-export.json").apply { writeText(payload.toString()) }
        val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.exports", file)
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            app.startActivity(
                android.content.Intent.createChooser(intent, "Export APPLYALLAI data")
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        update { it.copy(message = "Export ready · choose where to save it") }
    }

    fun deleteEverything() {
        pendingApplyDraft = null
        val app = getApplication<Application>()
        val token = CvImportClient.authToken(preferences)
        androidx.work.WorkManager.getInstance(app).cancelUniqueWork("outbox_sync")
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                if (token.isNotBlank()) {
                    runCatching {
                        val base = CvImportClient.baseUrl(preferences)
                        val url = URL("$base/api/v1/privacy/deletion-request")
                        val connection = (url.openConnection() as HttpURLConnection).apply {
                            requestMethod = "POST"
                            connectTimeout = 10_000
                            readTimeout = 20_000
                            setRequestProperty("Authorization", "Bearer $token")
                            setRequestProperty("User-Agent", "APPLYALLAI/0.3 privacy")
                        }
                        connection.responseCode
                        connection.disconnect()
                    }
                }
                // Each store is wiped independently. A database that is locked
                // or unavailable must never leave the auth token, outbox or
                // exported PDFs behind.
                runCatching { storeRef?.clearAll() }
                runCatching { outboxRef?.clear() }
                listOf("exports", "preview").forEach { name ->
                    runCatching { File(app.filesDir, name).deleteRecursively() }
                }
                runCatching { File(app.filesDir, "radar-export.json").delete() }
                runCatching { databaseRef?.close() }
                databaseRef = null
                storeRef = null
                outboxRef = null
                runCatching { DbKeyStore.delete(app) }
                runCatching { app.deleteDatabase("radar.db") }
            }
            androidx.work.WorkManager.getInstance(app).cancelUniqueWork("outbox_sync")
            preferences.edit().clear().apply()
            update {
                RadarUiState(
                    stage = Stage.ONBOARDING,
                    apiAuthToken = "",
                    // Deletion must reset appearance too, otherwise this session
                    // keeps the old theme while the next launch reverts.
                    theme = ThemeChoice.SWISS_LIGHT,
                    fontScale = 1f,
                    timezone = TimeZone.getDefault().id,
                    message = "All local data deleted · profile versions, drafts and exports included",
                )
            }
        }
    }

    fun demoListings(): List<Listing> = DemoData.listings

    val sniperCvFile: File? get() = state.sniper?.cvPdfPath?.let { File(it) }

    /** Renders the dossier for the plain-text War Room prep panel. */
    private fun formatInterviewPrep(dossier: InterviewPrepDossier): String = buildString {
        appendLine("ROLE BRIEF")
        appendLine(dossier.roleBrief)
        if (dossier.gapQuestions.isNotEmpty()) {
            appendLine()
            appendLine("GAP QUESTIONS")
            dossier.gapQuestions.forEach { appendLine("• $it") }
        }
        if (dossier.starCards.isNotEmpty()) {
            appendLine()
            appendLine("STAR CARDS")
            dossier.starCards.forEach { card ->
                appendLine("• ${card.topic}")
                if (card.situation.isNotBlank()) appendLine("  S: ${card.situation}")
                if (card.action.isNotBlank()) appendLine("  A: ${card.action}")
                if (card.result.isNotBlank()) appendLine("  R: ${card.result}")
            }
        }
        if (dossier.interviewerQuestions.isNotEmpty()) {
            appendLine()
            appendLine("QUESTIONS TO ASK")
            dossier.interviewerQuestions.forEach { appendLine("• $it") }
        }
    }.trim()
}
