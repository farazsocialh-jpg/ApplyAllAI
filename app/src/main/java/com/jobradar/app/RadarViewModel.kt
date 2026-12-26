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
private fun String.asStage(): ApplicationStage? =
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
private object OnboardingStore {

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

class RadarViewModel(application: Application) : AndroidViewModel(application), com.jobradar.app.viewmodels.RadarHost {

    override val preferences = application.getSharedPreferences("radar", Context.MODE_PRIVATE)

    // Built on Dispatchers.IO in init so SQLCipher's legacy plaintext export can
    // never block the first frame. The accessors stay non-null for every consumer
    // once init has completed.
    private var outboxRef: OutboxRepository? = null
    private var storeRef: ProfileStore? = null
    private var databaseRef: RadarDatabase? = null
    override val outbox: OutboxRepository
        get() = checkNotNull(outboxRef) { "Database is not ready yet" }
    override val store: ProfileStore
        get() = checkNotNull(storeRef) { "Database is not ready yet" }
    val database: RadarDatabase?
        get() = databaseRef

    /** The tailored materials frozen at apply time, kept so "Save draft" can persist them. */
    override var pendingApplyDraft: CvDraftEntity? = null
    private val postedFirstMover = mutableSetOf<String>()

    private var lastCvBytes: ByteArray? = null
    private var lastCvFileName: String = ""
    private var lastCvMimeType: String = ""
    private var cvParseJob: kotlinx.coroutines.Job? = null
    private var atsRecheckJob: Job? = null

    private val savedOnboarding = run {
        OnboardingStore.migrateLegacy(preferences)
        OnboardingStore.load(preferences)
    }
    private val notificationOptIn = preferences.getBoolean("notifications", false)

    private val shared = RadarSharedState(
        RadarUiState(
            theme = preferences.getString("theme_choice", null)?.let { saved ->
                ThemeChoice.entries.firstOrNull { it.name == saved }
            } ?: if (preferences.getBoolean("oled", false)) ThemeChoice.OLED_DARK else ThemeChoice.SYSTEM,
            fontScale = preferences.getFloat("font_scale", 1f),
            timezone = preferences.getString("timezone", null)?.takeIf { it.isNotBlank() }
                ?: TimeZone.getDefault().id,
            emailIntelEnabled = preferences.getBoolean("email_intel", false),
            strictEligibility = preferences.getBoolean("strict_eligibility", false),
            onboarding = (savedOnboarding ?: OnboardingDraft()).copy(
                notifications = notificationOptIn,
            ),
        ),
    )

    /**
     * One observable snapshot shared by every screen-scoped ViewModel. Screens
     * keep reading `vm.state`; the split VMs mutate this same store, so there is
     * no second copy of UI state.
     */
    val state: RadarUiState get() = shared.state

    private val screens by lazy {
        com.jobradar.app.viewmodels.RadarViewModelGraph(shared, ::refreshFeed, this)
    }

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
                // The gate still closes so onboarding is reachable.
                bootstrapApp()
                return@launch
            }
            databaseRef = database
            outboxRef = OutboxRepository(database.outboxDao())
            storeRef = ProfileStore(database)
            val feedback = outbox.loadFeedback()
            // Queued events survive a cold start and are replayed by WorkManager
            // against the backend; they are never marked synced locally.
            scheduleOutboxSync()
            FollowUpReminderWorker.schedule(getApplication())
            val pending = outbox.pendingCount()
            val syncState = if (preferences.getBoolean("outbox_paused_auth", false)) {
                SyncState.PAUSED_AUTH
            } else if (pending > 0) {
                SyncState.PENDING
            } else {
                SyncState.DONE
            }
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
                    syncState = syncState,
                    syncStatus = syncState,
                    outboxSyncState = syncState,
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
                } else {
                    // New user: open straight on Onboarding; do not block on radar.
                    next = next.copy(
                        startup = next.startup.copy(isBootstrapping = false),
                    )
                    // Warm geoCountries (and cached listings) silently in background.
                    viewModelScope.launch(Dispatchers.IO) {
                        runCatching {
                            val countries = com.jobradar.app.data.DiscoveryClient.fetchCountries(preferences, "", true)
                            update { it.copy(geoCountries = countries, geoLoading = false) }
                        }
                        runCatching { store.cachedListings() }
                    }
                }
                next
            }
            if (restored != null) {
                bootstrapApp()
            }
            refreshActionHub()
        }
    }

    fun update(transform: (RadarUiState) -> RadarUiState) {
        val before = state
        var next = transform(before)
        // Startup toasts stay quiet while the gate is open: the checklist
        // already reports the same steps, so a snackbar would double it.
        if (next.startup.isBootstrapping && isStartupToast(next.message)) {
            next = next.copy(message = null)
        }
        shared.set(next)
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

    fun cancelParse() {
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
     * Pasted text takes the same on-device sequential pipeline as an uploaded
     * file: Fast parsing, NER analysis and profile reconciliation.
     */
    fun startParse() {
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
    fun importCvFile(bytes: ByteArray, fileName: String, mimeType: String) {
        lastCvBytes = bytes
        lastCvFileName = fileName
        lastCvMimeType = mimeType
        runCvPipeline(source = "uploaded", fileName = fileName) {
            withContext(Dispatchers.IO) {
                LayoutCvExtractor.extract(getApplication(), bytes, fileName, mimeType)
            }
        }
    }

    private fun runCvPipeline(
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
    fun previewCvFeedback(): CvFeedback {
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
    fun suggestPersona() {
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

    private fun inferCountryIso(location: String): String? {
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

    private fun inferCityName(location: String): String {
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
    private fun cleanRoleTitles(review: ReviewDraft): List<String> {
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
    private fun plausibleLocation(value: String): Boolean {
        val text = value.trim()
        if (text.isEmpty() || text.length > 60) return false
        if (text.count { it == ',' } >= 3) return false
        if (SKILL_LOCATION_WORDS.containsMatchIn(text)) return false
        return true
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

    override fun buildAudit(review: ReviewDraft, persona: Persona): CvAuditResult {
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

    fun queueInputs(profile: Profile, review: ReviewDraft) = FixQueueInputs(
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

    fun enterRadar() {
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
    fun applyDetectedLocation(countryIso: String, city: String) {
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

    // ---------------------------------------------------------------------- feed

    override fun refreshFeedPublic(current: RadarUiState): RadarUiState = refreshFeed(current)
    private fun refreshFeed(
        current: RadarUiState,
        onProgress: ((processed: Int, total: Int) -> Unit)? = null,
        onScoringDone: (() -> Unit)? = null,
        onPartial: ((List<RankedListing>) -> Unit)? = null,
    ): RadarUiState {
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
            // Matched owns its local query; the Explore server query never ranks it.
            search = "",
            filter = current.filter,
            showPlausible = current.plausibleOptIn,
            strictEligibility = current.strictEligibility,
            preferredCity = current.selectedCity.ifBlank {
                inferCityName(profile.location.ifBlank { current.activePersona.location })
            },
            // Matched always ranks with its own feed rules, even while the
            // Explore tab is open. Explore scores its page in performExplorePage.
            exploreMode = false,
            onProgress = onProgress,
            onScoringDone = onScoringDone,
            onPartial = onPartial,
        )
        return current.copy(feed = feed, focusIndex = 0)
    }

    private fun refreshFeedAsync() {
        rankFeedJob?.cancel()
        val snapshot = state
        rankFeedJob = viewModelScope.launch {
            val ranked = withContext(Dispatchers.Default) {
                refreshFeed(snapshot)
            }
            update { cur ->
                if (cur.filter == snapshot.filter &&
                    cur.allJobsMode == snapshot.allJobsMode &&
                    cur.jobBrowseMode == snapshot.jobBrowseMode
                ) {
                    cur.copy(feed = ranked.feed, focusIndex = 0)
                } else {
                    cur
                }
            }
        }
    }




    // Screen-scoped intents are owned by the split ViewModels; these remain as
    // thin delegates so existing screens keep their stable `vm.*` surface.
    fun selectPersona(id: String) = screens.feed.selectPersona(id)

    fun setFilter(filter: FeedFilter) = screens.feed.setFilter(filter)
    fun setWorkModeFilter(mode: String?) = screens.feed.setWorkModeFilter(mode)
    fun setEmploymentTypeFilter(types: Set<String>?) = screens.feed.setEmploymentTypeFilter(types)
    fun setSalaryCurrency(currency: String) = screens.feed.setSalaryCurrency(currency)
    fun setPreferredCountries(countries: List<String>) =
        screens.feed.setPreferredCountries(countries)

    private fun resetExplorePage() {
        update { it.resetExplorePaging() }
    }

    /** Keep the Explore work-mode filter and the server page in sync. */
    fun setExploreWorkMode(workMode: String?) {
        val mode = workMode?.trim()?.lowercase()?.takeIf { it in setOf("remote", "hybrid", "onsite") }
        update { it.copy(exploreWorkMode = mode).resetExplorePaging() }
        refreshLiveFeed(append = false)
    }

    fun setAllJobsMode(enabled: Boolean) {
        resetExplorePage()
        screens.feed.setAllJobsMode(enabled)
    }
    fun setJobBrowseMode(mode: JobBrowseMode) {
        resetExplorePage()
        screens.feed.setJobBrowseMode(mode)
    }

    private var searchJob: kotlinx.coroutines.Job? = null

    fun setSearch(query: String) {
        screens.feed.setSearch(query)
        resetExplorePage()
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            kotlinx.coroutines.delay(300L)
            refreshLiveFeed(false)
        }
    }

    fun submitSearch() {
        searchJob?.cancel()
        refreshLiveFeed(false)
    }

    fun setMode(mode: FeedMode) = screens.feed.setMode(mode)

    fun setPlausibleOptIn(show: Boolean) = screens.feed.setPlausibleOptIn(show)
    fun setStrictEligibility(strict: Boolean) {
        preferences.edit().putBoolean("strict_eligibility", strict).apply()
        screens.feed.setStrictEligibility(strict)
    }

    fun focusNext() = screens.feed.focusNext()

    fun focusPrevious() = screens.feed.focusPrevious()

    fun openJob(id: String) = screens.feed.openJob(id)

    /** Notification/deep-link entry: synthesizes the parent Radar -> Job stack. */
    fun openDeepLink(id: String) = screens.feed.openDeepLink(id)

    /** Follow-up reminder deep link: open the Prep Sheet for one pipeline entry. */
    fun openActionPrep(entryId: String) {
        update {
            it.copy(
                stage = Stage.RADAR,
                tab = RadarTab.ACTION,
                actionPrepEntryId = entryId,
                openJobId = null,
                deepLinkJobId = null,
                urlCheck = null,
                sniper = null,
            )
        }
        viewModelScope.launch {
            val s = storeRef ?: return@launch
            val entry = withContext(Dispatchers.IO) {
                runCatching { s.pipelineEntryById(entryId) }.getOrNull()
            } ?: return@launch
            update { current ->
                if (current.pipelineEntries.any { it.id == entry.id }) {
                    current
                } else {
                    current.copy(pipelineEntries = listOf(entry) + current.pipelineEntries)
                }
            }
        }
    }

    fun closeJob() = screens.feed.closeJob()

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
            update { it.copy(pendingOutbox = pending, syncState = SyncState.PENDING, syncStatus = SyncState.PENDING, outboxSyncState = SyncState.PENDING) }
        }
    }

    fun requestDismiss(id: String) = screens.feed.requestDismiss(id)

    fun cancelDismiss() = screens.feed.cancelDismiss()

        fun dismissPending(reason: String) = screens.feed.dismissPending(reason)

    fun undoDismiss() = screens.feed.undoDismiss()

    fun requestReport(id: String) = screens.feed.requestReport(id)

    fun cancelReport() = screens.feed.cancelReport()

    fun report(reason: String) = screens.feed.report(reason)

    // ---------------------------------------------------------------- apply direct

    /** Spec 1.5/1.6: revalidate the apply URL before opening Chrome Custom Tabs. */
    fun checkApplyLink() = screens.feed.checkApplyLink()


    fun markApplyLaunched(url: String? = null) = screens.feed.markApplyLaunched(url)

    /** Record Custom Tab lifecycle/navigation event (launch/pause). */
    fun recordCustomTabEvent(event: String, url: String? = null) = screens.feed.recordCustomTabEvent(event, url)

    /** Called when the app resumes after the Custom Tab; ask only if dwell >=20s or Ready to Apply. */
    fun onReturnFromApply() = screens.feed.onReturnFromApply()

    fun completeApplication(completed: Boolean) = screens.feed.completeApplication(completed)

    fun saveDraftForJob(jobId: String) = screens.feed.saveDraftForJob(jobId)

    fun reportBrokenLink(jobId: String) = screens.feed.reportBrokenLink(jobId)

    override suspend fun revalidatePublic(url: String): UrlCheck = revalidate(url)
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
                connection.connectTimeout = 4500
                connection.readTimeout = 4500
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36",
                )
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
            // Only hard-block confirmed dead pages. Anti-bot answers
            // (403/405/429/999) and timeouts must still open in the browser.
            if (code == 404 || code == 410) {
                return@withContext UrlCheck(false, "Listing removed (HTTP $code)")
            }
            return@withContext UrlCheck(
                true,
                if (code in 200..399) "HTTP $code" else "Opening in browser",
            )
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
        if (tab == RadarTab.ACTION) refreshActionHub()
    }

    fun startFix(issueId: String) = screens.cvLab.startFix(issueId)
    fun setFixAnswer(issueId: String, answer: String) = screens.cvLab.setFixAnswer(issueId, answer)
    fun proposeFix(issueId: String) = screens.cvLab.proposeFix(issueId)
    fun editFix(issueId: String, text: String) = screens.cvLab.editFix(issueId, text)
    fun skipFix(issueId: String) = screens.cvLab.skipFix(issueId)
    fun openSkillConfirm(issueId: String) = screens.cvLab.openSkillConfirm(issueId)
    fun cancelSkillConfirm() = screens.cvLab.cancelSkillConfirm()
    fun setSkillProficiency(proficiency: SkillProficiency) = screens.cvLab.setSkillProficiency(proficiency)
    fun setSkillEvidence(evidence: String) = screens.cvLab.setSkillEvidence(evidence)
    fun confirmSkill(issueId: String) = screens.cvLab.confirmSkill(issueId)
    fun acceptFix(issueId: String) = screens.cvLab.acceptFix(issueId)

    // ------------------------------------------------------------ templates/PDF

    fun selectTemplate(templateId: String) {
        screens.cvLab.selectTemplate(templateId)
        renderCvPreview(templateId)
    }

    fun renderCvPreview(templateId: String = state.selectedTemplate) {
        val profile = state.profile ?: return
        val audit = state.audit
        val context = getApplication<Application>()
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                PdfExport.pendingCv(
                    context = context,
                    profile = profile,
                    audit = audit,
                    templateId = templateId,
                    summary = profile.summary,
                    bullets = profile.bullets,
                    skills = profile.skills,
                    fileName = "pending-$templateId.pdf",
                )
            }
            update { it.copy(previewPdfPath = file.absolutePath) }
        }
    }

    override fun renderCvPreviewPublic(templateId: String) = renderCvPreview(templateId)

    fun exportCv(templateId: String = state.selectedTemplate) {
        val profile = state.profile ?: return
        val audit = state.audit
        val template = AtsTemplateStudio.template(templateId)
        val context = getApplication<Application>()
        viewModelScope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    PdfExport.exportCvServerFirst(
                        context = context,
                        preferences = preferences,
                        profile = profile,
                        audit = audit,
                        templateId = template.id,
                        summary = "",
                        bullets = profile.bullets,
                    )
                }
            }
            val result = outcome.getOrElse { error ->
                update { it.copy(message = error.message ?: "Export blocked by preflight") }
                return@launch
            }
            val file = result.file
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
                    lastExportedPdfPath = file.absolutePath,
                    message = "CV saved · $location · ${result.badge}",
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

    override fun tailorTargetPublic(listing: Listing): TailorTarget = tailorTarget(listing)


    fun openSniper() = screens.cvLab.openSniper()
    fun setSniperTab(index: Int) = screens.cvLab.setSniperTab(index)
    fun keepSniperChange(cardId: String) = screens.cvLab.keepSniperChange(cardId)
    fun revertSniperChange(cardId: String) = screens.cvLab.revertSniperChange(cardId)
    fun editSniperChange(cardId: String, text: String) = screens.cvLab.editSniperChange(cardId, text)
    fun keepCoverParagraph(index: Int) = screens.cvLab.keepCoverParagraph(index)
    fun revertCoverParagraph(index: Int) = screens.cvLab.revertCoverParagraph(index)
    fun editCoverParagraph(index: Int, text: String) = screens.cvLab.editCoverParagraph(index, text)
    fun setTone(tone: CoverTone) = screens.cvLab.setTone(tone)
    fun setSniperTemplate(templateId: String) = screens.cvLab.setSniperTemplate(templateId)
    fun regenerateSniperPdf() = screens.cvLab.regenerateSniperPdf()
    fun downloadSniperCv() = screens.cvLab.downloadSniperCv()
    fun shareSniperCv() = screens.cvLab.shareSniperCv()
    fun shareCvLab() = screens.cvLab.shareCvLab()
    fun downloadSniperCover() = screens.cvLab.downloadSniperCover()
    fun approveAndApply() = screens.cvLab.approveAndApply()
    fun saveDraft() = screens.cvLab.saveDraft()
    fun closeSniper() = screens.cvLab.closeSniper()
    fun reviewDraft(jobId: String) = screens.cvLab.reviewDraft(jobId)
    fun discardDraft(jobId: String) = screens.cvLab.discardDraft(jobId)

    // ------------------------------------------------------------------ war room

    fun openWarRoom() = screens.warRoom.openWarRoom()

    fun selectApplication(applicationId: String, tab: WarRoomDetailTab = WarRoomDetailTab.STAGE) =
        screens.warRoom.selectApplication(applicationId, tab)

    fun clearSelectedApplication() = screens.warRoom.clearSelectedApplication()

    fun setWarRoomDetailTab(tab: WarRoomDetailTab) = screens.warRoom.setDetailTab(tab)

    /** Refresh due nudges without touching persisted rows. */
    fun refreshFollowUpNudges() = screens.warRoom.refreshFollowUpNudges()

    override fun transitionApplication(applicationId: String, nextStage: ApplicationStage, note: String?) =
        screens.warRoom.transitionApplication(applicationId, nextStage, note)

    // -------------------------------------------------------------- inside track

    fun addHiringContact(
        applicationId: String,
        name: String,
        roleTitle: String,
        email: String,
        verification: String,
        catchAllDomain: Boolean,
        sourceNote: String,
    ) = screens.warRoom.addHiringContact(applicationId, name, roleTitle, email, verification, catchAllDomain, sourceNote)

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
    ) = screens.warRoom.revealHiringTeam(applicationId, companyDomain, contactName, contactRole)

    /** Inbox intelligence is opt-in; the preference and the toggle move together. */
    fun setEmailIntelEnabled(enabled: Boolean) = screens.warRoom.setEmailIntelEnabled(enabled)

    fun setContactRoleFilter(filter: String) = screens.warRoom.setContactRoleFilter(filter)

    /**
     * Stores an opt-in inbox signal as a suggestion only. It never touches the
     * application's stage; the user confirms the suggested move explicitly.
     */
    fun recordInboxSignal(
        applicationId: String,
        senderDomain: String,
        subjectSummary: String,
        kind: String,
    ) = screens.warRoom.recordInboxSignal(applicationId, senderDomain, subjectSummary, kind)

    /** The only path from a signal to a stage change, and only on user tap. */
    fun confirmInboxSignalStage(signalId: String) = screens.warRoom.confirmInboxSignalStage(signalId)

    fun dismissInboxSignal(signalId: String) = screens.warRoom.dismissInboxSignal(signalId)

    fun saveApplicationNotes(applicationId: String, notes: String) =
        screens.warRoom.saveApplicationNotes(applicationId, notes)

    fun updateOutreachDraft(draftId: String, subject: String, body: String, status: String) =
        screens.warRoom.updateOutreachDraft(draftId, subject, body, status)

    fun generateInterviewPrep(applicationId: String) = screens.warRoom.generateInterviewPrep(applicationId)

    fun saveInterviewNotes(
        applicationId: String,
        stageLabel: String,
        notes: String,
        outcome: String,
    ) = screens.warRoom.saveInterviewNotes(applicationId, stageLabel, notes, outcome)

    fun saveOffer(
        applicationId: String,
        baseSalary: Long,
        currency: String,
        bonusOrEquity: String,
        notes: String,
        decision: String,
    ) = screens.warRoom.saveOffer(applicationId, baseSalary, currency, bonusOrEquity, notes, decision)

    /**
     * Posts at most one First-Mover alert per fresh listing and session. The
     * threshold, quiet hours and notification opt-in are all checked before the
     * channel is touched; a missing permission silently skips posting.
     */
    override fun checkFirstMoverAlertsPublic() = checkFirstMoverAlerts()
    fun checkFirstMoverAlerts() {
        val enabled = state.onboarding.notifications ||
            preferences.getBoolean("notifications", false)
        if (!enabled) return
        val threshold = state.onboarding.firstMoverThreshold.coerceIn(0.70f, 0.95f)
        val hour = RadarNotifications.hourOfDay(state.timezone)
        val alert = state.feed
            .asSequence()
            .filter { it.listing.postedHoursAgo <= 24.0 && it.score.eligible }
            // Never alert on low-fit or unparsed noise.
            .filter {
                !it.matchResult.isUnparsed &&
                    it.matchResult.tier != com.jobradar.core.match.MatchTier.LOW_FIT &&
                    (it.matchResult.overallScore ?: 0) >= 40
            }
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
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("First-Mover match")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        context.getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_FIRST_MOVER_ID, notification)
    }

    override fun triggerFollowUpNudgeNotificationPublic() = triggerFollowUpNudgeNotification()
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
            .setSmallIcon(R.drawable.ic_notification)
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

    override suspend fun ensureApplicationPublic(
        jobId: String,
        initialStage: ApplicationStage,
        note: String,
    ) = ensureApplication(jobId, initialStage, note)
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

    override suspend fun moveApplicationStagePublic(
        applicationId: String,
        nextStage: ApplicationStage,
        note: String,
        snapshotId: String?,
    ) = moveApplicationStage(applicationId, nextStage, note, snapshotId)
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
    override suspend fun ensureAppliedPublic(
        application: ApplicationEntity,
        note: String,
    ) = ensureApplied(application, note)

    override suspend fun ensureReadyToApplyPublic(
        application: ApplicationEntity,
        note: String,
        snapshotId: String,
    ) = ensureReadyToApply(application, note, snapshotId)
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

    override suspend fun persistOutreachSequencePublic(
        application: ApplicationEntity,
        listing: Listing?,
    ) = persistOutreachSequence(application, listing)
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

    override fun refreshWarRoomPublic() { viewModelScope.launch { refreshWarRoom() } }
    override suspend fun refreshWarRoomSuspend() = refreshWarRoom()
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

    fun setTheme(theme: ThemeChoice) = screens.authSettings.setTheme(theme)

    fun setFontScale(scale: Float) = screens.authSettings.setFontScale(scale)

    /** IANA timezone for Quiet Hours and follow-up scheduling (local only). */
    fun setTimezone(zoneId: String) = screens.authSettings.setTimezone(zoneId)

    /** Cold-start recovery: paste a Tier 3 job URL and add to feed. */
    fun addPastedJobUrl(url: String) = screens.feed.addPastedJobUrl(url)

    override fun scheduleOutboxSyncPublic() = scheduleOutboxSync()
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
        preferences.edit().putString("outbox_sync_state", SyncState.PENDING.name).apply()
        update { it.copy(syncState = SyncState.PENDING, syncStatus = SyncState.PENDING, outboxSyncState = SyncState.PENDING) }
    }

    /**
     * Pull the tenant feed from the backend (and Room cache for cold start) into Radar.
     * No DemoData dependency.
     */
    override fun refreshLiveFeedPublic() = refreshLiveFeed()
    /** Fetch one Explore page on demand. Previous pages are never accumulated. */
    fun loadPage(page: Int) {
        val target = clampExplorePage(page, state.totalJobsCount)
        update { current -> current.copy(currentPage = target, hasMoreJobs = false) }
        refreshLiveFeed(append = false)
    }

    fun loadNextPage() {
        val allJobs = state.allJobsMode || state.jobBrowseMode == JobBrowseMode.ALL_JOBS
        if (!allJobs) {
            refreshLiveFeed(append = true)
            return
        }
        val totalPages = maxOf(1, (state.totalJobsCount + EXPLORE_PAGE_SIZE - 1) / EXPLORE_PAGE_SIZE)
        if (!state.exploreInFlight && state.currentPage < totalPages) {
            loadPage(state.currentPage + 1)
        }
    }

    fun loadMore() = loadNextPage()
    fun loadMoreJobs() = loadNextPage()
    private var liveFeedJob: kotlinx.coroutines.Job? = null
    private var rankFeedJob: kotlinx.coroutines.Job? = null
    private var matchedFetchJob: kotlinx.coroutines.Job? = null
    private var exploreFetchJob: kotlinx.coroutines.Job? = null

    fun fetchForTab(isMatched: Boolean, force: Boolean = false) {
        val isLoading = if (isMatched) {
            state.discoveryInFlight && !state.allJobsMode
        } else {
            state.exploreInFlight
        }
        if (!force && isLoading) return

        if (isMatched) matchedFetchJob?.cancel() else exploreFetchJob?.cancel()
        // Cancel any feed pull already running so tab switches do not overlap.
        liveFeedJob?.cancel()

        val job = viewModelScope.launch {
            try {
                val targetAllJobs = !isMatched
                if (state.allJobsMode != targetAllJobs) {
                    // setAllJobsMode already triggers one refresh for this mode change.
                    setAllJobsMode(targetAllJobs)
                } else {
                    performLiveFeed(append = false)
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                update { cur ->
                    cur.copy(
                        discoveryInFlight = false,
                        exploreInFlight = if (isMatched) cur.exploreInFlight else false,
                        message = t.message ?: "Failed to load jobs",
                    )
                }
            }
        }

        if (isMatched) matchedFetchJob = job else exploreFetchJob = job
    }

    fun refreshLiveFeed(append: Boolean = false) {
        if (append && (state.discoveryInFlight || !state.hasMoreJobs)) return
        if (!append) liveFeedJob?.cancel()
        val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { performLiveFeed(append) }
        liveFeedJob = job
        job.start()
    }

    /** One pull of the live feed. The startup gate awaits this directly. */
    internal suspend fun performLiveFeed(append: Boolean = false) {
        val currentJob = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        try {
            // Explore is always on-demand paging from the HF CDN shards.
            if (state.allJobsMode || state.jobBrowseMode == JobBrowseMode.ALL_JOBS) {
                performExplorePage()
                return
            }
            if (append && !state.hasMoreJobs) return
            val remoteOnly = "remote" in state.workModeFilter && state.selectedCountry.isBlank()
            val shardCountry = if (remoteOnly) "GLOBAL_REMOTE" else state.selectedCountry.takeIf { it.isNotBlank() }
            val roleHint = state.activePersona.targetTitles.joinToString(" ")
            val allJobs = state.allJobsMode || state.jobBrowseMode == JobBrowseMode.ALL_JOBS
            update { it.copy(discoveryInFlight = true) }
            when (val shard = com.jobradar.app.data.DiscoveryClient.fetchMergedShard(
                preferences = preferences,
                country = shardCountry,
                roleText = roleHint,
                allJobs = allJobs && roleHint.isBlank(),
                cacheDir = getApplication<Application>().cacheDir,
                includeLinkedInGuest = true,
                includeGccRemote = "remote" in state.workModeFilter || state.includeGlobalRemote,
            )) {
                is com.jobradar.app.data.DiscoveryClient.EdgeShardResult.Updated -> {
                    withContext(Dispatchers.IO) { runCatching { store.saveCachedListings(shard.listings) } }
                    update { cur ->
                        // A fresh pull replaces the old location slice. Only an
                        // append request keeps earlier listings. The Explore
                        // search query never filters this Matched feed.
                        val merged = if (append) {
                            (shard.listings + cur.liveListings).distinctBy { listing -> listing.id }
                        } else {
                            shard.listings
                        }
                        cur.copy(
                            liveListings = merged,
                            feedFetchedAt = shard.fetchedAtMillis,
                            discoveryInFlight = false,
                            jobOffset = merged.size,
                            hasMoreJobs = false,
                            message = if (merged.isNotEmpty()) {
                                null
                            } else {
                                "No feed yet. Broaden radius/adjacent roles or paste a Tier 3 job URL."
                            },
                        )
                    }
                    refreshFeedAsync()
                    if (shard.listings.isNotEmpty()) checkFirstMoverAlerts()
                }
                is com.jobradar.app.data.DiscoveryClient.EdgeShardResult.Failure -> {
                    update { it.copy(discoveryInFlight = false, message = shard.error) }
                }
                else -> update { it.copy(discoveryInFlight = false) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } finally {
            if (liveFeedJob === currentJob) {
                update { cur -> if (cur.discoveryInFlight) cur.copy(discoveryInFlight = false) else cur }
            }
        }
    }

    /**
     * Fetch ONLY the requested Explore page (20 jobs) from Hugging Face.
     * Replace the displayed list with that page and keep the real total count.
     */
    private suspend fun performExplorePage() {
        val snapshot = state
        val page = snapshot.currentPage.coerceAtLeast(1)
        val query = snapshot.search.trim()
        val country = snapshot.selectedCountry.takeIf { it.isNotBlank() }
        val remoteOnly = snapshot.exploreWorkMode == "remote"
        val postedWithinDays = snapshot.postedWithinDays
        val offset = (page - 1) * EXPLORE_PAGE_SIZE
        val shardPage = offset / 400
        val localOffset = offset % 400
        update { it.copy(exploreInFlight = true, message = null, exploreError = null) }
        val result = com.jobradar.app.data.DiscoveryClient.fetchEdgeShard(
            preferences = preferences,
            country = country,
            roleText = "",
            allJobs = true,
            cacheDir = getApplication<Application>().cacheDir,
            page = shardPage,
        )
        when (result) {
            is com.jobradar.app.data.DiscoveryClient.EdgeShardResult.Updated -> {
                val shardListings = result.listings
                val dedupedShard = shardListings.distinctBy { it.id }
                val hasClientFilters = query.isNotBlank() || remoteOnly || postedWithinDays > 0
                val filtered = dedupedShard.filter { listing ->
                    if (query.isNotBlank()) {
                        val q = query.lowercase()
                        val matchesQuery = listing.title.lowercase().contains(q) ||
                            listing.employer.lowercase().contains(q) ||
                            listing.location.lowercase().contains(q) ||
                            listing.skills.any { it.lowercase().contains(q) }
                        if (!matchesQuery) return@filter false
                    }
                    if (remoteOnly && !listing.remote) return@filter false
                    if (postedWithinDays > 0 && listing.postedHoursAgo > postedWithinDays * 24.0) return@filter false
                    true
                }
                val sorted = if (query.isBlank() && !remoteOnly && postedWithinDays <= 0) {
                    filtered
                } else {
                    filtered.sortedBy { it.postedHoursAgo }
                }
                val total = if (hasClientFilters) filtered.size else if (result.listings.size < 400) dedupedShard.size else result.total
                val pageListings = sorted.drop(localOffset).take(EXPLORE_PAGE_SIZE)
                update { current ->
                    // Only Explore fields change here. Matched keeps its own
                    // liveListings, feed, discovery flag and fetched time.
                    val next = current.withExplorePageResult(page, pageListings, total).copy(
                        exploreInFlight = false,
                        exploreError = null,
                    )
                    val profile = next.profile
                    val preferredCity = next.selectedCity.ifBlank {
                        inferCityName(profile?.location?.ifBlank { next.activePersona.location }.orEmpty())
                    }
                    val exploreFeed = if (profile != null) {
                        com.jobradar.app.data.RadarRanker.scoreOnly(
                            listings = pageListings,
                            persona = next.activePersona,
                            profile = profile,
                            preferredCity = preferredCity,
                        )
                    } else {
                        emptyList()
                    }
                    next.copy(exploreFeed = exploreFeed)
                }
                if (pageListings.isNotEmpty()) checkFirstMoverAlerts()
            }
            is com.jobradar.app.data.DiscoveryClient.EdgeShardResult.Failure -> {
                update { it.copy(exploreInFlight = false, exploreError = result.error) }
            }
            else -> {
                update { it.copy(exploreInFlight = false) }
            }
        }
    }

    // ------------------------------------------------------------- startup gate

    private var bootstrapJob: kotlinx.coroutines.Job? = null

    /**
     * Startup gate: four steps tied strictly to real work, with no timers and
     * no backend middleman. Step 1 checks the saved Room cache and saved Master
     * Profile on IO. Step 2 fetches the HF CDN shard on IO. Step 3 scores the
     * listings with RadarRanker / MatchEngine on Default and reports the real
     * processed / total tick. Step 4 sorts and commits the ranked feed once.
     */
    fun bootstrapApp() {
        bootstrapJob?.cancel()
        update { cur ->
            cur.copy(
                discoveryInFlight = true,
                startup = StartupGateState(
                    isBootstrapping = true,
                    progress = StartupProgress.CACHE_STARTED,
                    cacheStatus = StartupStepStatus.IN_PROGRESS,
                ),
            )
        }
        bootstrapJob = viewModelScope.launch {
            try {
                // Step 1 — Checking saved cache (0% → 20%): Room/SQLCipher cached
                // listings and the saved Master Profile on Dispatchers.IO.
                val cached = withContext(Dispatchers.IO) {
                    runCatching { store.cachedListings() }.getOrDefault(emptyList())
                }
                if (state.profile == null) {
                    val savedProfile = withContext(Dispatchers.IO) {
                        runCatching { store.restore()?.current?.profile }.getOrNull()
                    }
                    if (savedProfile != null) {
                        update { cur -> cur.copy(profile = savedProfile) }
                    }
                }
                update { cur ->
                    cur.copy(
                        startup = cur.startup
                            .step(StartupStep.CACHE, StartupStepStatus.DONE, StartupProgress.CACHE_DONE)
                            .copy(savedCount = cached.size)
                            .step(StartupStep.FETCH, StartupStepStatus.IN_PROGRESS, StartupProgress.FETCH_STARTED),
                    )
                }

                // Step 2 — Fetching latest jobs (20% → 60%): fetchEdgeShard
                // downloads and gunzips the HF CDN shard (country or GLOBAL_REMOTE).
                val allJobs = state.allJobsMode || state.jobBrowseMode == JobBrowseMode.ALL_JOBS
                val roleHint = state.activePersona.targetTitles.joinToString(" ")
                val shard = com.jobradar.app.data.DiscoveryClient.fetchMergedShard(
                    preferences = preferences,
                    country = state.selectedCountry.takeIf { it.isNotBlank() },
                    roleText = roleHint,
                    allJobs = allJobs,
                    cacheDir = getApplication<Application>().cacheDir,
                    includeLinkedInGuest = true,
                    includeGccRemote = "remote" in state.workModeFilter || state.includeGlobalRemote,
                )
                val listings: List<Listing>
                val fetchedAt: Long
                val offline: Boolean
                when (shard) {
                    is com.jobradar.app.data.DiscoveryClient.EdgeShardResult.Updated -> {
                        withContext(Dispatchers.IO) { runCatching { store.saveCachedListings(shard.listings) } }
                        listings = shard.listings
                        fetchedAt = shard.fetchedAtMillis
                        offline = false
                    }
                    is com.jobradar.app.data.DiscoveryClient.EdgeShardResult.Failure -> {
                        listings = cached
                        fetchedAt = state.feedFetchedAt
                        offline = true
                    }
                    else -> {
                        listings = if (cached.isNotEmpty()) cached else state.liveListings
                        fetchedAt = state.feedFetchedAt
                        offline = true
                    }
                }
                if (offline && listings.isEmpty()) {
                    val error = (shard as? com.jobradar.app.data.DiscoveryClient.EdgeShardResult.Failure)?.error
                        ?: "Could not fetch jobs. Check your connection and retry."
                    update { cur ->
                        cur.copy(
                            discoveryInFlight = false,
                            startup = cur.startup
                                .step(StartupStep.FETCH, StartupStepStatus.FAILED, StartupProgress.FETCH_DONE)
                                .copy(errorMessage = error, fetchedCount = 0),
                        )
                    }
                    return@launch
                }
                update { cur ->
                    val fetchStep = cur.startup
                        .step(
                            StartupStep.FETCH,
                            if (offline) StartupStepStatus.FAILED else StartupStepStatus.DONE,
                            StartupProgress.FETCH_DONE,
                        )
                        .copy(
                            fetchedCount = listings.size,
                            hasOfflineFallback = offline,
                            errorMessage = if (offline) "Offline — using cache" else cur.startup.errorMessage,
                            matchProcessed = 0,
                            matchTotal = listings.size,
                        )
                        .step(StartupStep.MATCHING, StartupStepStatus.IN_PROGRESS, StartupProgress.MATCHING_STARTED)
                    cur.copy(
                        liveListings = listings,
                        feedFetchedAt = fetchedAt,
                        jobOffset = listings.size,
                        hasMoreJobs = false,
                        startup = fetchStep,
                    )
                }

                // Step 3 — Matching roles & skills (60% → 85%): RadarRanker /
                // MatchEngine score the listings on Dispatchers.Default in batches
                // of 50 and report the real processed / total tick.
                val snapshot = state.copy(liveListings = listings, feedFetchedAt = fetchedAt)
                val onProgress: (Int, Int) -> Unit = { processed, total ->
                    updateFromWorker { cur ->
                        cur.copy(
                            startup = cur.startup.copy(
                                matchProcessed = processed,
                                matchTotal = total,
                                progress = StartupProgress.matching(processed, total),
                            ),
                        )
                    }
                }
                val onScoringDone: () -> Unit = {
                    updateFromWorker { cur ->
                        cur.copy(
                            startup = cur.startup
                                .step(StartupStep.MATCHING, StartupStepStatus.DONE, StartupProgress.MATCHING_DONE)
                                .step(StartupStep.RANKING, StartupStepStatus.IN_PROGRESS, StartupProgress.RANKING_STARTED),
                        )
                    }
                }
                val onPartial: (List<RankedListing>) -> Unit = { partial ->
                    updateFromWorker { cur ->
                        if (cur.startup.isBootstrapping) {
                            cur.copy(
                                feed = partial,
                                discoveryInFlight = true,
                                startup = cur.startup.copy(isBootstrapping = false),
                            )
                        } else {
                            cur.copy(feed = partial)
                        }
                    }
                }
                val ranked = withContext(Dispatchers.Default) {
                    refreshFeed(
                        snapshot,
                        onProgress = onProgress,
                        onScoringDone = onScoringDone,
                        onPartial = onPartial,
                    )
                }

                // Step 4 — Ranking your best fits (85% → 100%): the sort finished
                // inside RadarRanker; commit the ranked feed to RadarUiState once.
                update { cur ->
                    cur.copy(
                        liveListings = listings,
                        feed = ranked.feed,
                        focusIndex = ranked.focusIndex,
                        feedFetchedAt = fetchedAt,
                        discoveryInFlight = false,
                        startup = cur.startup
                            .step(StartupStep.MATCHING, StartupStepStatus.DONE, StartupProgress.MATCHING_DONE)
                            .step(StartupStep.RANKING, StartupStepStatus.DONE, StartupProgress.RANKING_DONE)
                            .copy(
                                isBootstrapping = false,
                                progress = StartupProgress.RANKING_DONE,
                                matchCount = ranked.feed.size,
                                errorMessage = if (offline) "Offline — using cache" else null,
                            ),
                    )
                }

                // Local geo suggestions (never block the gate).
                launch(Dispatchers.IO) {
                    runCatching {
                        com.jobradar.app.data.DiscoveryClient.fetchCountries(preferences, "", true)
                    }.getOrNull()?.let { countries ->
                        updateFromWorker { it.copy(geoCountries = countries, geoLoading = false) }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                val fallbackCached = runCatching {
                    withContext(Dispatchers.IO) { store.cachedListings() }
                }.getOrDefault(emptyList())
                update { cur ->
                    val withCache = if (cur.liveListings.isEmpty() && fallbackCached.isNotEmpty()) {
                        cur.copy(liveListings = fallbackCached)
                    } else cur
                    withCache.copy(
                        discoveryInFlight = false,
                        startup = withCache.startup.copy(
                            isBootstrapping = false,
                            progress = StartupProgress.RANKING_DONE,
                            errorMessage = e.message ?: "Could not fetch jobs. Check your connection and retry.",
                        ),
                    )
                }
                if (fallbackCached.isNotEmpty()) runCatching { refreshFeedAsync() }
            }
        }
    }

    /** Apply a state update from a worker thread on the main thread, in order. */
    private fun updateFromWorker(transform: (RadarUiState) -> RadarUiState) {
        if (Looper.myLooper() == Looper.getMainLooper()) update(transform)
        else viewModelScope.launch(Dispatchers.Main.immediate) { update(transform) }
    }

    fun retryBootstrap() = bootstrapApp()

    /** Close the gate with whatever the Room cache holds when the service is down. */
    fun continueOfflineFromBootstrap() {
        bootstrapJob?.cancel()
        bootstrapJob = viewModelScope.launch {
            val cached = withContext(Dispatchers.IO) {
                runCatching { store.cachedListings() }.getOrDefault(emptyList())
            }
            update { current ->
                val withCache = if (cached.isNotEmpty()) {
                    current.copy(liveListings = cached)
                } else current
                withCache.copy(
                    startup = withCache.startup.copy(
                        isBootstrapping = false,
                        progress = 1f,
                        errorMessage = null,
                    ),
                )
            }
            if (cached.isNotEmpty()) refreshFeedAsync()
        }
    }

    /**
     * One location selection from any hub or sheet control. Updates the
     * canonical fields together so the label, filters and fetch never drift.
     */
    fun setLocationSelection(
        countries: List<String>,
        cities: List<String>,
        includeGlobalRemote: Boolean,
    ) {
        val cleanedCountries = countries.map { it.trim().uppercase() }.filter { it.isNotBlank() }.distinct()
        val cleanedCities = cities.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        update { current ->
            val workModes = if (includeGlobalRemote) {
                current.workModeFilter + "remote"
            } else {
                current.workModeFilter - "remote"
            }
            current.withLocationLoading(
                country = cleanedCountries.firstOrNull().orEmpty(),
                city = cleanedCities.firstOrNull().orEmpty(),
                workModes = workModes,
                countries = cleanedCountries,
                cities = cleanedCities,
                globalRemote = includeGlobalRemote,
                statusMessage = (cleanedCities + cleanedCountries).joinToString(", ")
                    .ifBlank { if (includeGlobalRemote) "Remote" else "Worldwide" },
            )
        }
        refreshLiveFeed(append = false)
    }

    /** Country/city chosen from the dynamic backend lists; both may be blank. */
    fun setLocationFilter(country: String, city: String) {
        update { current ->
            current.withLocationLoading(
                country = country.trim().uppercase(),
                city = city.trim(),
                statusMessage = listOf(city, country).filter { part -> part.isNotBlank() }
                    .joinToString(", ")
                    .ifBlank { "Worldwide" },
            )
        }
        refreshLiveFeed(append = false)
    }

    fun clearLocationFilter() {
        update { current ->
            current.withLocationLoading(
                country = "",
                city = "",
                workModes = current.workModeFilter - "remote",
                countries = emptyList(),
                cities = emptyList(),
                globalRemote = false,
                statusMessage = "Worldwide",
            )
        }
        refreshLiveFeed(append = false)
    }

    fun setRemoteOnly(enabled: Boolean) {
        update { current ->
            val updated = if (enabled) current.workModeFilter + "remote" else current.workModeFilter - "remote"
            current.withLocationLoading(
                workModes = updated,
                globalRemote = enabled,
                statusMessage = if (enabled) "Remote" else "Worldwide",
            )
        }
        refreshLiveFeed(append = false)
    }

    private var geoCountriesJob: kotlinx.coroutines.Job? = null
    private var geoCitiesJob: kotlinx.coroutines.Job? = null

    /** Load the dynamic country list (GeoNames + live catalog). */
    fun loadGeoCountries(query: String = "") {
        geoCountriesJob?.cancel()
        if (state.geoCountries.isEmpty()) {
            update { it.copy(geoLoading = true) }
        }
        geoCountriesJob = viewModelScope.launch {
            val allowHttp = true
            val rows = com.jobradar.app.data.DiscoveryClient.fetchCountries(preferences, query, allowHttp)
            update { current ->
                current.copy(
                    geoCountries = if (rows.isNotEmpty()) rows else current.geoCountries,
                    geoLoading = false,
                )
            }
        }
    }

    /** Load cities for one country code from the loaded shard; never hardcoded. */
    fun loadGeoCities(country: String, query: String = "") {
        geoCitiesJob?.cancel()
        if (country.isBlank()) {
            update { it.copy(geoCities = emptyList(), geoLoading = false) }
            return
        }
        update { it.copy(geoLoading = true) }
        geoCitiesJob = viewModelScope.launch {
            val allowHttp = true
            val rows = com.jobradar.app.data.DiscoveryClient.fetchCities(
                preferences = preferences,
                country = country,
                query = query,
                allowHttp = allowHttp,
                cacheDir = getApplication<Application>().cacheDir,
            )
            update { it.copy(geoCities = rows, geoLoading = false) }
        }
    }

    fun setClosingSoon(enabled: Boolean) {
        update { it.copy(closingSoonOnly = enabled) }
        refreshLiveFeed(append = false)
    }

    /**
     * Apply the chip filters once, on the sheet's Apply tap, and run a single search.
     */
    fun applyFilters(
        workModes: Set<String> = emptySet(),
        employmentTypes: Set<String> = emptySet(),
        minMatchPercent: Int = 0,
        closingSoon: Boolean = false,
        remoteScopes: Set<String> = emptySet(),
        seniorities: Set<String> = emptySet(),
        postedWithinDays: Int = 0,
    ) {
        update {
            it.copy(
                workModeFilter = workModes.map { mode -> mode.trim().lowercase() }.filter { it.isNotEmpty() }.toSet(),
                employmentTypeFilter = employmentTypes,
                remoteScopeFilter = remoteScopes,
                seniorityFilter = seniorities,
                postedWithinDays = postedWithinDays.coerceAtLeast(0),
                minMatchPercent = minMatchPercent.coerceIn(0, 90),
                closingSoonOnly = closingSoon,
                jobOffset = 0,
                hasMoreJobs = false,
            )
        }
        refreshLiveFeed(append = false)
    }

    /** Clear every chip filter and run a single fresh search. */
    fun resetFilters() {
        update {
            it.copy(
                workModeFilter = emptySet(),
                employmentTypeFilter = emptySet(),
                remoteScopeFilter = emptySet(),
                seniorityFilter = emptySet(),
                postedWithinDays = 0,
                minMatchPercent = 0,
                closingSoonOnly = false,
                jobOffset = 0,
                hasMoreJobs = false,
            )
        }
        refreshLiveFeed(append = false)
    }

    fun openSettings() = screens.authSettings.openSettings()

    fun closeSettings() = screens.authSettings.closeSettings()

    fun openProfileEditor() = update { it.copy(showProfileEditor = true) }

    fun closeProfileEditor() = update { it.copy(showProfileEditor = false) }

    fun saveMasterProfile(updatedProfile: Profile, updatedTargetTitles: List<String>) {
        val o = this
        val versionId = java.util.UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val persona = state.activePersona.copy(targetTitles = updatedTargetTitles)
        val personas = state.personas.map { if (it.id == persona.id) persona else it }
        val review = state.review
        val audit = o.buildAudit(review, persona)
        update {
            it.copy(
                profile = updatedProfile,
                audit = audit,
                personas = personas,
                masterVersionId = versionId,
                currentVersionId = versionId,
                baselineScore = audit.displayedTotal,
                versions = listOf(
                    VersionSummary(
                        versionId = versionId,
                        label = "Master Profile · edited",
                        origin = ORIGIN_MASTER,
                        score = audit.displayedTotal,
                        band = audit.band.label,
                        createdAt = now,
                    ),
                ) + it.versions,
                showProfileEditor = false,
                message = "Master profile saved",
            )
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                o.store.saveMaster(
                    versionId = versionId,
                    profile = updatedProfile,
                    audit = audit,
                    review = review,
                    label = "Master Profile · edited",
                    summary = "Edited via profile editor",
                )
            }
            if (updatedTargetTitles != state.activePersona.targetTitles || updatedProfile.skills != (state.profile?.skills ?: emptyList<String>())) {
                refreshLiveFeed(false)
            }
        }
    }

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
        bootstrapJob?.cancel()
        pendingApplyDraft = null
        val app = getApplication<Application>()
        androidx.work.WorkManager.getInstance(app).cancelUniqueWork("outbox_sync")
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                // Each store is wiped independently. A database that is locked
                // or unavailable must never leave the outbox or exports behind.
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
                    // Deletion must reset appearance too, otherwise this session
                    // keeps the old theme while the next launch reverts.
                    theme = ThemeChoice.SYSTEM,
                    fontScale = 1f,
                    timezone = TimeZone.getDefault().id,
                    message = "All local data deleted · profile versions, drafts and exports included",
                )
            }
        }
    }

    // -------------------------------------------------------------- Action Hub

    private val defaultChecklistLabels = listOf(
        "Review the posting",
        "Tailor CV to the role",
        "Send outreach message",
        "Follow up after 5 days",
    )

    /** Reload the three Action Hub tables from the encrypted database. */
    fun refreshActionHub() {
        viewModelScope.launch {
            val s = storeRef ?: return@launch
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    Triple(s.allPipelineEntries(), s.allClientLeads(), s.allResumeDrafts())
                }.getOrNull()
            } ?: return@launch
            update {
                it.copy(
                    pipelineEntries = loaded.first,
                    clientLeads = loaded.second,
                    resumeDrafts = loaded.third,
                )
            }
            state.actionPrepEntryId?.let { loadPrepChecklist(it) }
        }
    }

    fun closeActionPrep() = update {
        it.copy(actionPrepEntryId = null, prepChecklist = emptyList())
    }

    fun loadPrepChecklist(entryId: String) {
        viewModelScope.launch {
            val s = storeRef ?: return@launch
            val items = withContext(Dispatchers.IO) {
                runCatching { s.checklist(entryId) }.getOrDefault(emptyList())
            }
            update { if (it.actionPrepEntryId == entryId) it.copy(prepChecklist = items) else it }
        }
    }

    fun addPipelineEntry(title: String, company: String, sourceUrl: String = "") {
        val cleanTitle = title.trim()
        val cleanCompany = company.trim()
        if (cleanTitle.isBlank() || cleanCompany.isBlank()) {
            update { it.copy(message = "Add a role and a company first.") }
            return
        }
        val now = System.currentTimeMillis()
        val entry = PipelineEntryEntity(
            id = "pe-" + UUID.randomUUID(),
            title = cleanTitle,
            company = cleanCompany,
            sourceUrl = sourceUrl.trim(),
            stage = PipelineStage.SAVED.name,
            updatedAt = now,
        )
        val items = defaultChecklistLabels.mapIndexed { index, label ->
            PipelineChecklistEntity(
                id = "cl-${entry.id}-$index",
                entryId = entry.id,
                label = label,
                sortOrder = index,
            )
        }
        update {
            it.copy(
                pipelineEntries = listOf(entry) + it.pipelineEntries,
                message = "Added to Pipeline",
            )
        }
        viewModelScope.launch {
            val s = storeRef ?: return@launch
            withContext(Dispatchers.IO) {
                runCatching {
                    s.savePipelineEntry(entry)
                    items.forEach { s.saveChecklistItem(it) }
                }
            }
        }
    }

    private fun persistPipelineEntry(entry: PipelineEntryEntity) {
        viewModelScope.launch {
            val s = storeRef ?: return@launch
            withContext(Dispatchers.IO) { runCatching { s.savePipelineEntry(entry) } }
        }
    }

    private fun updateEntry(id: String, transform: (PipelineEntryEntity) -> PipelineEntryEntity) {
        val current = state.pipelineEntries.firstOrNull { it.id == id } ?: return
        val updated = transform(current).copy(updatedAt = System.currentTimeMillis())
        update { it.copy(pipelineEntries = it.pipelineEntries.map { e -> if (e.id == id) updated else e }) }
        persistPipelineEntry(updated)
    }

    fun updatePipelineNotes(id: String, notes: String) = updateEntry(id) { it.copy(notes = notes) }

    fun updatePipelineOutreach(id: String, draft: String) = updateEntry(id) { it.copy(outreachDraft = draft) }

    /** Set or clear the follow-up date for one pipeline entry. */
    fun updatePipelineFollowUp(id: String, nextFollowUpAt: Long?) {
        updateEntry(id) { it.copy(nextFollowUpAt = nextFollowUpAt) }
        update {
            it.copy(message = if (nextFollowUpAt == null) "Follow-up date cleared" else "Follow-up date saved")
        }
    }

    fun movePipelineStage(id: String, target: PipelineStage) {
        val current = state.pipelineEntries.firstOrNull { it.id == id } ?: return
        val from = PipelineStage.fromStorage(current.stage) ?: return
        if (!from.canTransitionTo(target)) {
            update { it.copy(message = "Cannot move from ${from.label} to ${target.label}.") }
            return
        }
        val now = System.currentTimeMillis()
        updateEntry(id) { entry ->
            entry.copy(
                stage = target.name,
                appliedAt = if (target == PipelineStage.APPLIED && entry.appliedAt == null) now else entry.appliedAt,
            )
        }
        update { it.copy(message = "Stage: ${target.label}") }
    }

    fun deletePipelineEntry(id: String) {
        update { current ->
            current.copy(
                pipelineEntries = current.pipelineEntries.filterNot { it.id == id },
                prepChecklist = if (current.actionPrepEntryId == id) emptyList() else current.prepChecklist,
                actionPrepEntryId = if (current.actionPrepEntryId == id) null else current.actionPrepEntryId,
            )
        }
        viewModelScope.launch {
            val s = storeRef ?: return@launch
            withContext(Dispatchers.IO) { runCatching { s.deletePipelineEntry(id) } }
        }
    }

    fun addChecklistItem(entryId: String, label: String) {
        val text = label.trim()
        if (text.isBlank()) return
        val item = PipelineChecklistEntity(
            id = "cl-" + UUID.randomUUID(),
            entryId = entryId,
            label = text,
            sortOrder = (state.prepChecklist.maxOfOrNull { it.sortOrder } ?: -1) + 1,
        )
        update { current ->
            if (current.actionPrepEntryId == entryId) {
                current.copy(prepChecklist = current.prepChecklist + item)
            } else {
                current
            }
        }
        viewModelScope.launch {
            val s = storeRef ?: return@launch
            withContext(Dispatchers.IO) { runCatching { s.saveChecklistItem(item) } }
        }
    }

    fun toggleChecklistItem(item: PipelineChecklistEntity) {
        val next = item.copy(isDone = !item.isDone)
        update { current ->
            current.copy(prepChecklist = current.prepChecklist.map { if (it.id == item.id) next else it })
        }
        viewModelScope.launch {
            val s = storeRef ?: return@launch
            withContext(Dispatchers.IO) { runCatching { s.saveChecklistItem(next) } }
        }
    }

    fun deleteChecklistItem(item: PipelineChecklistEntity) {
        update { current ->
            current.copy(prepChecklist = current.prepChecklist.filterNot { it.id == item.id })
        }
        viewModelScope.launch {
            val s = storeRef ?: return@launch
            withContext(Dispatchers.IO) { runCatching { s.deleteChecklistItem(item.id) } }
        }
    }

    fun setClientLeadSaved(id: String, isSaved: Boolean) {
        update { current ->
            current.copy(
                clientLeads = current.clientLeads.map { lead ->
                    if (lead.id == id) lead.copy(isSaved = isSaved) else lead
                },
            )
        }
        viewModelScope.launch {
            val s = storeRef ?: return@launch
            withContext(Dispatchers.IO) { runCatching { s.setClientLeadSaved(id, isSaved) } }
        }
    }

    fun dismissClientLead(id: String) {
        update { current ->
            current.copy(
                clientLeads = current.clientLeads.map { lead ->
                    if (lead.id == id) lead.copy(isDismissed = true) else lead
                },
            )
        }
        viewModelScope.launch {
            val s = storeRef ?: return@launch
            withContext(Dispatchers.IO) { runCatching { s.setClientLeadDismissed(id, true) } }
        }
    }

    // ---- ATS Check (fix-and-recheck loop, 100% local)

    fun selectAtsTarget(listingId: String) {
        val listing = (state.feed + state.exploreFeed)
            .firstOrNull { it.listing.id == listingId }?.listing ?: return
        viewModelScope.launch {
            val draft = storeRef?.let { s ->
                withContext(Dispatchers.IO) {
                    runCatching { s.latestResumeDraftForListing(listingId) }.getOrNull()
                }
            }
            val baseline = masterResumeText(state.profile)
            val edited = draft?.editedText?.takeIf { it.isNotBlank() } ?: baseline
            val applied = draft?.appliedFixIdsJson?.let { ActionHubCodecs.decodeFixIds(it) } ?: emptySet()
            update {
                it.copy(
                    atsTargetKind = "listing",
                    atsTargetListingId = listingId,
                    atsTargetLabel = "${listing.title} · ${listing.employer}",
                    atsJdText = "",
                    atsBaselineText = baseline,
                    atsResumeText = edited,
                    atsAppliedFixIds = applied,
                    atsRecheck = null,
                    atsUndoResumeText = null,
                    atsUndoAppliedFixIds = null,
                    atsLastAppliedFix = null,
                )
            }
            runAtsRecheck()
            persistAtsDraft()
        }
    }

    fun selectAtsTargetFromText(jdText: String) {
        if (jdText.isBlank()) {
            update { it.copy(message = "Paste a job description first.") }
            return
        }
        val baseline = masterResumeText(state.profile)
        update {
            it.copy(
                atsTargetKind = "pasted",
                atsTargetListingId = null,
                atsTargetLabel = "Pasted job description",
                atsJdText = jdText,
                atsBaselineText = baseline,
                atsResumeText = baseline,
                atsAppliedFixIds = emptySet(),
                atsRecheck = null,
                atsUndoResumeText = null,
                atsUndoAppliedFixIds = null,
                atsLastAppliedFix = null,
            )
        }
        runAtsRecheck()
        persistAtsDraft()
    }

    /** Section-aware editor: replace the edited CV section, then re-score locally. */
    fun onAtsResumeSectionEdited(section: AtsSection, body: String) {
        val updated = AtsResumeSections.replaceBody(state.atsResumeText, section, body)
        onAtsResumeEdited(updated)
    }

    /** Inline Quick Edit: debounce 300 ms, then re-score locally. */
    fun onAtsResumeEdited(text: String) {
        update { it.copy(atsResumeText = text) }
        atsRecheckJob?.cancel()
        atsRecheckJob = viewModelScope.launch {
            delay(300)
            runAtsRecheck()
            persistAtsDraft()
        }
    }

    fun toggleAtsFix(fixId: String) {
        if (state.atsTargetKind.isEmpty()) return
        update { current ->
            val ids = if (fixId in current.atsAppliedFixIds) {
                current.atsAppliedFixIds - fixId
            } else {
                current.atsAppliedFixIds + fixId
            }
            current.copy(atsAppliedFixIds = ids)
        }
        runAtsRecheck()
        persistAtsDraft()
    }

    /** Apply one audit fix into the right CV section and re-score immediately. */
    fun applyAtsAuditFix(item: AtsAuditItem) {
        val current = state
        if (current.atsTargetKind.isEmpty()) return
        val edited = AtsAuditEngine.applyFix(current.atsResumeText, item)
        update {
            it.copy(
                atsUndoResumeText = current.atsResumeText,
                atsUndoAppliedFixIds = current.atsAppliedFixIds,
                atsLastAppliedFix = item,
                atsResumeText = edited,
                atsAppliedFixIds = current.atsAppliedFixIds + item.id,
            )
        }
        runAtsRecheck()
        persistAtsDraft()
    }

    /** Undo the last audit fix and restore the exact previous resume text. */
    fun undoAtsAuditFix() {
        val current = state
        val undoText = current.atsUndoResumeText ?: return
        update {
            it.copy(
                atsResumeText = undoText,
                atsAppliedFixIds = current.atsUndoAppliedFixIds ?: emptySet(),
                atsUndoResumeText = null,
                atsUndoAppliedFixIds = null,
                atsLastAppliedFix = null,
            )
        }
        runAtsRecheck()
        persistAtsDraft()
    }

    fun applyAtsFix(fix: AtsFixItem) {
        val current = state
        if (current.atsTargetKind.isEmpty()) return
        val edited = AtsFixGenerator.applySuggestion(current.atsResumeText, fix)
        update {
            it.copy(
                atsResumeText = edited,
                atsAppliedFixIds = it.atsAppliedFixIds + fix.id,
            )
        }
        runAtsRecheck()
        persistAtsDraft()
    }

    private fun atsTarget(current: RadarUiState): AtsTarget? = when (current.atsTargetKind) {
        "listing" -> {
            val listing = (current.feed + current.exploreFeed)
                .firstOrNull { it.listing.id == current.atsTargetListingId }?.listing
            if (listing == null) {
                null
            } else {
                AtsTarget(
                    requiredSkills = listing.requiredSkills,
                    preferredSkills = listing.preferredSkills,
                    domainTags = listing.domainTags,
                    minYearsExp = listing.minYearsExp,
                    cvDomains = listOfNotNull(current.profile?.careerDomain?.takeIf { it.isNotBlank() }),
                    jobDescription = listing.description,
                    parseStatus = listing.parseStatus,
                    eligibility = listing.eligibility,
                    jobTitle = listing.title,
                )
            }
        }
        "pasted" -> {
            val jd = current.atsJdText
            AtsTarget(
                requiredSkills = SkillTaxonomy.recognised(jd),
                cvDomains = listOfNotNull(current.profile?.careerDomain?.takeIf { it.isNotBlank() }),
                jobDescription = jd,
                parseStatus = if (jd.isBlank()) "unparsed" else "parsed",
                eligibility = EligibilityState.UNCLEAR,
                jobTitle = jd.lines().firstOrNull { it.isNotBlank() }?.trim()?.take(80).orEmpty(),
            )
        }
        else -> null
    }

    private fun runAtsRecheck() {
        val current = state
        val target = atsTarget(current)
        val result = if (target == null) {
            null
        } else {
            AtsRecheckEngine.recheck(
                target = target,
                baselineResumeText = current.atsBaselineText,
                editedResumeText = current.atsResumeText,
                appliedFixIds = current.atsAppliedFixIds,
            )
        }
        update { it.copy(atsRecheck = result) }
    }

    private fun persistAtsDraft() {
        val current = state
        if (current.atsTargetKind.isEmpty()) return
        val listingId = current.atsTargetListingId
        val draft = ResumeDraftEntity(
            id = "draft-" + (listingId ?: "jd-paste"),
            listingId = listingId,
            baseResumeId = "master",
            editedText = current.atsResumeText,
            baselineScore = current.atsRecheck?.baselineAudit?.overallScore
                ?: current.atsRecheck?.baseline?.overallScore,
            currentScore = current.atsRecheck?.currentAudit?.overallScore
                ?: current.atsRecheck?.current?.overallScore,
            appliedFixIdsJson = ActionHubCodecs.encodeFixIds(current.atsAppliedFixIds),
            updatedAt = System.currentTimeMillis(),
        )
        viewModelScope.launch {
            val s = storeRef ?: return@launch
            withContext(Dispatchers.IO) { runCatching { s.saveResumeDraft(draft) } }
            val drafts = withContext(Dispatchers.IO) {
                runCatching { s.allResumeDrafts() }.getOrDefault(emptyList())
            }
            update { it.copy(resumeDrafts = drafts) }
        }
    }

    /** Plain-text version of the master profile for the local ATS re-score loop. */
    private fun masterResumeText(profile: Profile?): String {
        profile ?: return ""
        val lines = mutableListOf<String>()
        val contact = listOf(
            profile.fullName,
            profile.contactEmail,
            profile.phone,
            profile.linkedinUrl,
        ).map { it.trim() }.filter { it.isNotEmpty() }
        if (contact.isNotEmpty()) {
            lines += contact.joinToString(" · ")
            lines += ""
        }
        if (profile.summary.isNotBlank()) {
            lines += "Summary"
            lines += profile.summary.trim()
            lines += ""
        }
        val experienceLines = mutableListOf<String>()
        profile.experiences.forEach { entry ->
            val header = listOf(entry.title, entry.employer)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            if (header.isNotBlank()) experienceLines += header
            if (entry.dateRange.isNotBlank()) experienceLines += entry.dateRange
            entry.bullets.filter { it.isNotBlank() }.forEach { experienceLines += "- ${it.trim()}" }
        }
        profile.bullets.filter { it.isNotBlank() }.forEach { experienceLines += "- ${it.trim()}" }
        if (experienceLines.isNotEmpty()) {
            lines += "Experience"
            lines += experienceLines
            lines += ""
        }
        if (profile.skills.isNotEmpty()) {
            lines += "Skills"
            lines += profile.skills.joinToString(", ")
            lines += ""
        }
        if (profile.education.isNotEmpty()) {
            lines += "Education"
            profile.education.forEach { entry ->
                val header = listOf(entry.credential, entry.institution)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                if (header.isNotBlank()) lines += header
                if (entry.dateRange.isNotBlank()) lines += entry.dateRange
            }
        }
        return lines.joinToString("\n").trim()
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
