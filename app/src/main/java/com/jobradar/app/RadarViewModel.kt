package com.jobradar.app

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jobradar.app.data.DemoData
import com.jobradar.app.data.FeedFilter
import com.jobradar.app.data.Listing
import com.jobradar.app.data.OutboxRepository
import com.jobradar.app.data.OutboxTypes
import com.jobradar.app.data.Persona
import com.jobradar.app.data.Profile
import com.jobradar.app.data.RadarDatabase
import com.jobradar.app.data.RadarRanker
import com.jobradar.app.data.RankedListing
import com.jobradar.app.data.UrlCheck
import com.jobradar.core.audit.AtsSignals
import com.jobradar.core.audit.CvAuditEngine
import com.jobradar.core.audit.CvAuditResult
import com.jobradar.core.audit.CvSignals
import com.jobradar.core.audit.HygieneSignals
import com.jobradar.core.audit.MarketFitSignals
import com.jobradar.core.audit.analyseBullets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

enum class Stage { ONBOARDING, RADAR }
enum class ThemeChoice { SWISS_LIGHT, OLED_DARK }
enum class FeedMode { COMPACT_LIST, FOCUS_DECK }

data class DismissUndo(val jobId: String, val reason: String)

data class ReviewDraft(
    val bullets: List<String> = emptyList(),
    val contactEmail: String = "",
    val languages: String = "English",
    val needsSponsorship: Boolean = false,
    val holdsLicense: Boolean = false,
    val holdsClearance: Boolean = false,
    val scannedPdf: Boolean = false,
    val scrambledColumns: Boolean = false,
    val nonStandardHeaders: Int = 0,
    val missingContact: Boolean = false,
    val inconsistentDates: Int = 0,
    val brokenLinks: Int = 0,
    val duplicates: Int = 0,
    val spellingErrors: Int = 0,
)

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
    val quietHours: Boolean = true,
    val emailIntelOff: Boolean = true,
)

data class RadarUiState(
    val stage: Stage = Stage.ONBOARDING,
    val theme: ThemeChoice = ThemeChoice.SWISS_LIGHT,
    val fontScale: Float = 1f,
    val onboarding: OnboardingDraft = OnboardingDraft(),
    val personas: List<Persona> = DemoData.personas,
    val activePersonaId: String = DemoData.personas.first().id,
    val profile: Profile? = null,
    val audit: CvAuditResult? = null,
    val feed: List<RankedListing> = emptyList(),
    val search: String = "",
    val filter: FeedFilter = FeedFilter.ALL,
    val mode: FeedMode = FeedMode.COMPACT_LIST,
    val focusIndex: Int = 0,
    val saved: Set<String> = emptySet(),
    val dismissed: Map<String, String> = emptyMap(),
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
) {
    val activePersona: Persona
        get() = personas.firstOrNull { it.id == activePersonaId } ?: personas.first()

    fun ranked(jobId: String): RankedListing? = feed.firstOrNull { it.listing.id == jobId }
}

class RadarViewModel(application: Application) : AndroidViewModel(application) {

    private val preferences = application.getSharedPreferences("radar", Context.MODE_PRIVATE)
    private val outbox = OutboxRepository(RadarDatabase.build(application).outboxDao())

    var state by mutableStateOf(
        RadarUiState(
            theme = if (preferences.getBoolean("oled", false)) ThemeChoice.OLED_DARK
            else ThemeChoice.SWISS_LIGHT,
            fontScale = preferences.getFloat("font_scale", 1f),
        ),
    )
        private set

    init {
        viewModelScope.launch {
            val feedback = outbox.loadFeedback()
            val pending = outbox.pendingCount()
            update {
                it.copy(
                    saved = feedback.saved,
                    dismissed = feedback.dismissed,
                    pendingOutbox = pending,
                )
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

    /** Spec 1.1 step 7: creates the immutable Master Profile version. */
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
        update {
            it.copy(
                profile = profile,
                audit = audit,
                personas = listOf(persona) + it.personas,
                activePersonaId = persona.id,
                onboarding = draft.copy(step = 6),
            )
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
        val listings = DemoData.listings.filter { it.id !in active }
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

    private fun recompute() = update { refreshFeed(it) }

    fun selectPersona(id: String) = update {
        refreshFeed(it.copy(activePersonaId = id))
    }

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

    fun openJob(id: String) = update { it.copy(openJobId = id, urlCheck = null) }

    fun closeJob() = update { it.copy(openJobId = null, urlCheck = null, applyInFlight = false) }

    fun toggleSave(id: String) {
        val saved = id in state.saved
        update { it.copy(saved = if (saved) it.saved - id else it.saved + id) }
        viewModelScope.launch {
            outbox.append(if (saved) OutboxTypes.UNSAVE else OutboxTypes.SAVE, id)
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
        update { it.copy(reportingJobId = null, message = "Reported · $reason") }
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
        }
    }

    private suspend fun revalidate(url: String): UrlCheck = withContext(Dispatchers.IO) {
        val parsed = runCatching { URL(url) }.getOrNull()
            ?: return@withContext UrlCheck(false, "Malformed URL")
        if (parsed.protocol != "https") {
            return@withContext UrlCheck(false, "Only https links are allowed")
        }
        runCatching {
            val connection = parsed.openConnection() as HttpURLConnection
            connection.requestMethod = "HEAD"
            connection.connectTimeout = 6000
            connection.readTimeout = 6000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "JobRadar/0.1 link-check")
            val code = connection.responseCode
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            val ok = code in 200..399
            UrlCheck(ok, buildString {
                append("HTTP ").append(code)
                if (!location.isNullOrBlank()) append(" → ").append(location)
            })
        }.getOrElse { error ->
            UrlCheck(false, error.message ?: "Network error")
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
        val payload = buildJsonObject {
            put("exported_at", System.currentTimeMillis().toString())
            put("demo_fixtures", true)
            put("theme", current.theme.name)
            put("pending_outbox_events", current.pendingOutbox)
            current.profile?.let { profile ->
                put("master_profile", buildJsonObject {
                    put("name", profile.fullName)
                    put("email", profile.contactEmail)
                    put("persona", profile.persona.name)
                    put("target_titles", JsonArray(profile.persona.targetTitles.map { JsonPrimitive(it) }))
                    put("skills", JsonArray(profile.skills.map { JsonPrimitive(it) }))
                    put("bullets", JsonArray(profile.bullets.map { JsonPrimitive(it) }))
                    put("languages", JsonArray(profile.languages.map { JsonPrimitive(it) }))
                })
            }
            current.audit?.let { audit ->
                put("audit", buildJsonObject {
                    put("total", audit.displayedTotal)
                    put("band", audit.band.label)
                    put("pillars", buildJsonArray {
                        audit.pillars.forEach { pillar ->
                            add(buildJsonObject {
                                put("pillar", pillar.pillar.title)
                                put("score", pillar.rounded)
                                put("max", pillar.max)
                            })
                        }
                    })
                })
            }
        }
        val file = File(getApplication<Application>().filesDir, "radar-export.json")
        file.writeText(payload.toString())
        update { it.copy(message = "Exported to ${file.absolutePath}") }
    }

    fun deleteEverything() {
        viewModelScope.launch {
            outbox.clear()
            preferences.edit().clear().apply()
            update {
                RadarUiState(
                    stage = Stage.ONBOARDING,
                    theme = it.theme,
                    fontScale = it.fontScale,
                    message = "All local data deleted",
                )
            }
        }
    }

    fun demoListings(): List<Listing> = DemoData.listings
}
