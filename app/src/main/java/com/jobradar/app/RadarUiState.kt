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

enum class Stage { ONBOARDING, RADAR }
enum class ThemeChoice { SYSTEM, SWISS_LIGHT, OLED_DARK }
enum class FeedMode { COMPACT_LIST, FOCUS_DECK }

const val FOLLOW_UP_WINDOW_MS = 4L * 24 * 60 * 60 * 1000
const val NOTIFICATION_FOLLOW_UP_ID = 4103
const val NOTIFICATION_FIRST_MOVER_ID = 4104

/** One Explore page contains this many remote Hugging Face jobs. */
const val EXPLORE_PAGE_SIZE = 20

/** Total pages for an Explore server result count. */
internal fun exploreTotalPages(totalJobsCount: Int): Int =
    maxOf(1, (totalJobsCount.coerceAtLeast(0) + EXPLORE_PAGE_SIZE - 1) / EXPLORE_PAGE_SIZE)

/** Clamp an Explore page request to the known range. */
internal fun clampExplorePage(page: Int, totalJobsCount: Int): Int {
    val maxPage = if (totalJobsCount > 0) exploreTotalPages(totalJobsCount) else Int.MAX_VALUE
    return page.coerceIn(1, maxPage)
}

/**
 * Apply a location change without clearing liveListings: the current jobs stay
 * visible and the loading flags show until the fresh pull lands.
 */
internal fun RadarUiState.withLocationLoading(
    country: String = selectedCountry,
    city: String = selectedCity,
    workModes: Set<String> = workModeFilter,
    countries: List<String> = if (country != selectedCountry) {
        listOfNotNull(country.takeIf { it.isNotBlank() })
    } else {
        selectedCountries
    },
    cities: List<String> = if (city != selectedCity) {
        listOfNotNull(city.takeIf { it.isNotBlank() })
    } else {
        selectedCities
    },
    globalRemote: Boolean = includeGlobalRemote,
    statusMessage: String? = message,
): RadarUiState {
    val allJobs = allJobsMode || jobBrowseMode == JobBrowseMode.ALL_JOBS
    return copy(
        selectedCountry = country,
        selectedCity = city,
        selectedCountries = countries,
        selectedCities = cities,
        includeGlobalRemote = globalRemote,
        workModeFilter = workModes,
        discoveryInFlight = true,
        exploreInFlight = exploreInFlight || allJobs,
        jobOffset = 0,
        hasMoreJobs = false,
        currentPage = 1,
        totalJobsCount = 0,
        message = statusMessage,
    )
}

/** New searches and location changes restart Explore at Page 1. */
internal fun RadarUiState.resetExplorePaging(): RadarUiState =
    copy(currentPage = 1, totalJobsCount = 0, exploreTotal = 0, explorePage = 1, exploreFeed = emptyList(), exploreListings = emptyList())

/**
 * Replace the Explore page without appending rows from earlier pages.
 * Explore never writes liveListings or feed: those belong to Matched.
 */
internal fun RadarUiState.withExplorePageResult(
    page: Int,
    listings: List<Listing>,
    totalCount: Int,
): RadarUiState {
    val pageListings = listings.distinctBy { it.id }.take(EXPLORE_PAGE_SIZE)
    val safePage = page.coerceAtLeast(1)
    val safeTotal = totalCount.coerceAtLeast(0)
    return copy(
        currentPage = safePage,
        totalJobsCount = safeTotal,
        jobOffset = (safePage - 1) * EXPLORE_PAGE_SIZE + pageListings.size,
        hasMoreJobs = safePage < exploreTotalPages(safeTotal),
        exploreListings = pageListings,
        exploreTotal = safeTotal,
        explorePage = safePage,
    )
}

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
internal fun String.asStage(): ApplicationStage? =
    ApplicationStage.entries.firstOrNull { it.name == this }

data class DismissUndo(val jobId: String, val reason: String)

/** Compact CV audit summary shown on the onboarding review screen. */
data class CvFeedback(val score: Int, val improvements: List<String>)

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
    val workMode: String = "All",
    val selectedCountries: List<String> = emptyList(),
    val selectedCities: List<String> = emptyList(),
    val includeGlobalRemote: Boolean = false,
    val employmentTypes: Set<String> = setOf("Full-Time"),
    val salaryFloor: String = "",
    val exclusions: String = "",
    val cvText: String = "",
    /** none | pasted | uploaded | backend | manual */
    val importSource: String = "none",
    val uploadedFileName: String = "",
    /** File being read right now, shown while the on-device parse runs. */
    val selectedFileName: String? = null,
    val isParsing: Boolean = false,
    /** idle | parsing | done | error */
    val parseStatus: String = "idle",
    val parseStageLabel: String = "",
    val parseProgress: Float? = null,
    val parseError: String = "",
    /** Verbatim stage/status reported by the import service, never simulated. */
    val backendStatus: String = "",
    val backendStage: String = "",
    val diagnostics: List<String> = emptyList(),
    /** Per-field parse evidence shown in Quick Review; lost on restart is fine. */
    val provenance: List<FieldProvenance> = emptyList(),
    val verifiedSkills: List<String> = emptyList(),
    val inferredSkills: List<String> = emptyList(),
    val uncertainSkills: List<String> = emptyList(),
    val careerDomain: String = "",
    val fieldEvidence: List<FieldProvenance> = emptyList(),
    val parserVersion: String = "",
    val nerModelVersion: String = "",
    val reconciliationVersion: String = "",
    val ocrQuality: Float? = null,
    val degradedStages: List<String> = emptyList(),
    /** Pages whose text came from OCR, and how many lines are low confidence. */
    val ocrPages: List<Int> = emptyList(),
    val ocrLowConfidenceLines: Int = 0,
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
internal object OnboardingStore {

    private const val KEY = "onboarding_draft"

    /** Legacy parser choices were never required after the unified pipeline. */
    private val LEGACY_MODE_KEYS = listOf(
        "cv_parse_mode", "parse_mode", "cv_mode", "parsing_mode", "cv_parse_mode_v2",
    )

    fun migrateLegacy(preferences: SharedPreferences) {
        val editor = preferences.edit()
        LEGACY_MODE_KEYS.forEach { editor.remove(it) }
        editor.apply()
    }

    fun save(preferences: SharedPreferences, draft: OnboardingDraft) {
        val json = buildJsonObject {
            put("step", draft.step)
            put("fullName", draft.fullName)
            put("email", draft.email)
            put("targetTitles", draft.targetTitles)
            put("seniority", draft.seniority)
            put("location", draft.location)
            put("workMode", draft.workMode)
            put("selectedCountries", JsonArray(draft.selectedCountries.map { JsonPrimitive(it) }))
            put("selectedCities", JsonArray(draft.selectedCities.map { JsonPrimitive(it) }))
            put("includeGlobalRemote", draft.includeGlobalRemote)
            put("employmentTypes", JsonArray(draft.employmentTypes.map { JsonPrimitive(it) }))
            put("salaryFloor", draft.salaryFloor)
            put("exclusions", draft.exclusions)
            put("cvText", draft.cvText)
            put("importSource", draft.importSource)
            put("uploadedFileName", draft.uploadedFileName)
            put("selectedFileName", draft.selectedFileName)
            put("isParsing", draft.isParsing)
            put("parseStatus", draft.parseStatus)
            put("parseStageLabel", draft.parseStageLabel)
            put("parseError", draft.parseError)
            put("backendStatus", draft.backendStatus)
            put("backendStage", draft.backendStage)
            put("diagnostics", JsonArray(draft.diagnostics.map { JsonPrimitive(it) }))
            put("provenance", FieldProvenanceCodec.encode(draft.provenance))
            put("verifiedSkills", JsonArray(draft.verifiedSkills.map { JsonPrimitive(it) }))
            put("inferredSkills", JsonArray(draft.inferredSkills.map { JsonPrimitive(it) }))
            put("uncertainSkills", JsonArray(draft.uncertainSkills.map { JsonPrimitive(it) }))
            put("careerDomain", draft.careerDomain)
            put("fieldEvidence", FieldProvenanceCodec.encode(draft.fieldEvidence))
            put("parserVersion", draft.parserVersion)
            put("nerModelVersion", draft.nerModelVersion)
            put("reconciliationVersion", draft.reconciliationVersion)
            draft.ocrQuality?.let { put("ocrQuality", it.toDouble()) }
            put("degradedStages", JsonArray(draft.degradedStages.map { JsonPrimitive(it) }))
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
            workMode = obj.string("workMode").orEmpty().ifBlank { "All" },
            selectedCountries = obj.strings("selectedCountries"),
            selectedCities = obj.strings("selectedCities"),
            includeGlobalRemote = obj.bool("includeGlobalRemote"),
            employmentTypes = obj.strings("employmentTypes").toSet().ifEmpty { setOf("Full-Time") },
            salaryFloor = obj.string("salaryFloor").orEmpty(),
            exclusions = obj.string("exclusions").orEmpty(),
            cvText = obj.string("cvText").orEmpty(),
            importSource = obj.string("importSource").orEmpty().ifBlank { "none" },
            uploadedFileName = obj.string("uploadedFileName").orEmpty(),
            selectedFileName = obj.string("selectedFileName"),
            isParsing = obj.bool("isParsing"),
            parseStatus = obj.string("parseStatus").orEmpty().ifBlank { "idle" },
            parseStageLabel = obj.string("parseStageLabel").orEmpty(),
            parseError = obj.string("parseError").orEmpty(),
            backendStatus = obj.string("backendStatus").orEmpty(),
            backendStage = obj.string("backendStage").orEmpty(),
            diagnostics = obj.strings("diagnostics"),
            provenance = FieldProvenanceCodec.decode(Json.parseToJsonElement(obj.string("provenance") ?: "[]")),
            verifiedSkills = obj.strings("verifiedSkills"),
            inferredSkills = obj.strings("inferredSkills"),
            uncertainSkills = obj.strings("uncertainSkills"),
            careerDomain = obj.string("careerDomain").orEmpty(),
            fieldEvidence = FieldProvenanceCodec.decode(Json.parseToJsonElement(obj.string("fieldEvidence") ?: "[]")),
            parserVersion = obj.string("parserVersion").orEmpty(),
            nerModelVersion = obj.string("nerModelVersion").orEmpty(),
            reconciliationVersion = obj.string("reconciliationVersion").orEmpty(),
            ocrQuality = obj["ocrQuality"]?.jsonPrimitive?.content?.toDoubleOrNull()?.toFloat(),
            degradedStages = obj.strings("degradedStages"),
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
    val theme: ThemeChoice = ThemeChoice.SYSTEM,
    val fontScale: Float = 1f,
    /** IANA zone id used for Quiet Hours and War Room follow-up scheduling. */
    val timezone: String = TimeZone.getDefault().id,
    val liveListings: List<Listing> = emptyList(),
    val jobOffset: Int = 0,
    val hasMoreJobs: Boolean = false,
    /** Current 1-based Explore page and the real server total for it. */
    val currentPage: Int = 1,
    val totalJobsCount: Int = 0,
    /** Isolated Explore state (does not share liveListings/feed with Matched). */
    val exploreListings: List<Listing> = emptyList(),
    val exploreFeed: List<RankedListing> = emptyList(),
    val exploreTotal: Int = 0,
    val explorePage: Int = 1,
    val exploreInFlight: Boolean = false,
    val exploreError: String? = null,
    /** Optional single work-mode filter sent to the Explore /filter endpoint. */
    val exploreWorkMode: String? = null,
    val jobBrowseMode: JobBrowseMode = JobBrowseMode.FOR_YOU,
    val allJobsMode: Boolean = false,
    val discoveryInFlight: Boolean = false,
    val onboarding: OnboardingDraft = OnboardingDraft(),
    val personas: List<Persona> = DemoData.personas,
    val activePersonaId: String = DemoData.personas.firstOrNull()?.id ?: "",
    val profile: Profile? = null,
    val audit: CvAuditResult? = null,
    val review: ReviewDraft = ReviewDraft(),
    val feed: List<RankedListing> = emptyList(),
    val search: String = "",
    /** Location filter chosen from the local country/city lists. */
    val selectedCountry: String = "",
    val selectedCity: String = "",
    /** Canonical location selection (single source of truth). */
    val selectedCountries: List<String> = emptyList(),
    val selectedCities: List<String> = emptyList(),
    val includeGlobalRemote: Boolean = false,
    val closingSoonOnly: Boolean = false,
    /** Active work-mode chips: `remote`, `hybrid`, `onsite`. Empty means any. */
    val workModeFilter: Set<String> = emptySet(),
    /** Active employment-type chips (display labels). Empty means any. */
    val employmentTypeFilter: Set<String> = emptySet(),
    /** Active remote-scope chips (enum names). Empty means any. */
    val remoteScopeFilter: Set<String> = emptySet(),
    /** Active seniority chips (display labels). Empty means any. */
    val seniorityFilter: Set<String> = emptySet(),
    /** Keep only jobs posted within this many days; 0 means any age. */
    val postedWithinDays: Int = 0,
    /** Minimum match percent (0-90) applied to the ranked feed. */
    val minMatchPercent: Int = 0,
    /** Country list, plus the city list derived from the loaded shard. */
    val geoCountries: List<com.jobradar.app.data.GeoCountry> = emptyList(),
    val geoCities: List<com.jobradar.app.data.GeoCity> = emptyList(),
    val geoLoading: Boolean = false,
    /** When the shard behind the current feed was last confirmed fresh. */
    val feedFetchedAt: Long = 0L,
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
    /** Pipeline entry whose Prep Sheet the Action Hub must open (follow-up deep link). */
    val actionPrepEntryId: String? = null,
    /** Action Hub tables, loaded from the encrypted Room database. */
    val pipelineEntries: List<PipelineEntryEntity> = emptyList(),
    val prepChecklist: List<PipelineChecklistEntity> = emptyList(),
    val clientLeads: List<ClientLeadEntity> = emptyList(),
    val resumeDrafts: List<ResumeDraftEntity> = emptyList(),
    /** ATS Check tab: "" = no target, "listing" = feed job, "pasted" = raw JD. */
    val atsTargetKind: String = "",
    val atsTargetListingId: String? = null,
    val atsTargetLabel: String = "",
    val atsJdText: String = "",
    val atsBaselineText: String = "",
    val atsResumeText: String = "",
    val atsAppliedFixIds: Set<String> = emptySet(),
    val atsRecheck: AtsRecheckState? = null,
    /** One-step undo for the last ATS audit fix. */
    val atsUndoResumeText: String? = null,
    val atsUndoAppliedFixIds: Set<String>? = null,
    val atsLastAppliedFix: AtsAuditItem? = null,
    val showSettings: Boolean = false,
    val showProfileEditor: Boolean = false,
    val reportingJobId: String? = null,
    val pendingDismissId: String? = null,
    val undoDismiss: DismissUndo? = null,
    val pendingOutbox: Int = 0,
    val syncState: SyncState = SyncState.IDLE,
    val syncStatus: SyncState = SyncState.IDLE,
    val outboxSyncState: SyncState = SyncState.IDLE,
    val plausibleOptIn: Boolean = true,
    val strictEligibility: Boolean = false,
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
    val lastExportedPdfPath: String? = null,
    val previewPdfPath: String? = null,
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
    /** Option 2 startup gate: service, filters and first listings. */
    val startup: StartupGateState = StartupGateState(isBootstrapping = true),
) {
    val activePersona: Persona
        get() = personas.firstOrNull { it.id == activePersonaId }
            ?: personas.firstOrNull()
            ?: Persona(
                id = "p-default",
                name = "Default",
                targetTitles = emptyList(),
                seniority = "",
                location = "",
                workMode = "Remote",
                employmentTypes = setOf("Full-Time"),
                salaryFloor = null,
                demandSkills = emptyList(),
            )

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

