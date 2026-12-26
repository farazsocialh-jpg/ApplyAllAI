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

class RadarViewModel(application: Application) : AndroidViewModel(application), com.jobradar.app.viewmodels.RadarHost {

    override val preferences = application.getSharedPreferences("radar", Context.MODE_PRIVATE)

    // Built on Dispatchers.IO in init so SQLCipher's legacy plaintext export can
    // never block the first frame. The accessors stay non-null for every consumer
    // once init has completed.
    internal var outboxRef: OutboxRepository? = null
    internal var storeRef: ProfileStore? = null
    internal var databaseRef: RadarDatabase? = null
    override val outbox: OutboxRepository
        get() = checkNotNull(outboxRef) { "Database is not ready yet" }
    override val store: ProfileStore
        get() = checkNotNull(storeRef) { "Database is not ready yet" }
    val database: RadarDatabase?
        get() = databaseRef

    /** The tailored materials frozen at apply time, kept so "Save draft" can persist them. */
    override var pendingApplyDraft: CvDraftEntity? = null
    internal val postedFirstMover = mutableSetOf<String>()

    internal var lastCvBytes: ByteArray? = null
    internal var lastCvFileName: String = ""
    internal var lastCvMimeType: String = ""
    internal var cvParseJob: kotlinx.coroutines.Job? = null
    internal var atsRecheckJob: Job? = null

    // Long-running feed and startup jobs shared with RadarFeedDiscovery.kt.
    internal var liveFeedJob: kotlinx.coroutines.Job? = null
    internal var rankFeedJob: kotlinx.coroutines.Job? = null
    internal var matchedFetchJob: kotlinx.coroutines.Job? = null
    internal var exploreFetchJob: kotlinx.coroutines.Job? = null
    internal var bootstrapJob: kotlinx.coroutines.Job? = null
    internal var geoCountriesJob: kotlinx.coroutines.Job? = null
    internal var geoCitiesJob: kotlinx.coroutines.Job? = null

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

    fun updateOnboarding(transform: (OnboardingDraft) -> OnboardingDraft) = updateOnboardingImpl(transform)

    fun updateReview(transform: (ReviewDraft) -> ReviewDraft) = updateReviewImpl(transform)

    /** Persist the notification opt-in so the runtime grant and later alerts agree. */
    fun setNotifications(enabled: Boolean) = setNotificationsImpl(enabled)

    fun goToStep(step: Int) = goToStepImpl(step)

    fun backStep() = backStepImpl()

    fun cancelParse() = cancelParseImpl()

    /** Sample text appears only after the user taps "Load sample". */
    fun loadSample() = loadSampleImpl()

    fun buildManually() = buildManuallyImpl()

    fun canContinue(): Boolean = canContinueImpl()

    fun next() = nextImpl()

    /**
     * Pasted text takes the same on-device sequential pipeline as an uploaded
     * file: Fast parsing, NER analysis and profile reconciliation.
     */
    fun startParse() = startParseImpl()

    /** Parses the uploaded file entirely on-device through the one CV pipeline. */
    fun importCvFile(bytes: ByteArray, fileName: String, mimeType: String) = importCvFileImpl(bytes, fileName, mimeType)

    /**
     * Audit preview for the review step: the same 5-pillar engine and Fix Queue
     * that run after confirmation, computed from the draft without persisting.
     */
    fun previewCvFeedback(): CvFeedback = previewCvFeedbackImpl()

    /** Infer a persona from confirmed experience; never overwrite a user edit. */
    fun suggestPersona() = suggestPersonaImpl()

    override fun buildAudit(review: ReviewDraft, persona: Persona): CvAuditResult =
        buildCvAudit(review, persona)

    fun queueInputs(profile: Profile, review: ReviewDraft) = queueInputsImpl(profile, review)

    /**
     * Structured Review -> Auto-Suggested Persona. The profile and audit are
     * prepared for the persona suggestions, but nothing is frozen until the
     * user confirms the suggested persona on the next step.
     */
    fun prepareProfile() = prepareProfileImpl()

    /** Spec 1.1: freezes the immutable Master Profile version with the confirmed persona. */
    fun confirmProfile() = confirmProfileImpl()

    fun enterRadar() = enterRadarImpl()

    /**
     * Adopt a coarse location resolved on-device. Never overwrites a country or
     * city the user already picked; an unchanged detection is a no-op.
     */
    fun applyDetectedLocation(countryIso: String, city: String) = applyDetectedLocationImpl(countryIso, city)

    // ---------------------------------------------------------------------- feed

    override fun refreshFeedPublic(current: RadarUiState): RadarUiState = refreshFeed(current)
    private fun refreshFeed(
        current: RadarUiState,
        onProgress: ((processed: Int, total: Int) -> Unit)? = null,
        onScoringDone: (() -> Unit)? = null,
        onPartial: ((List<RankedListing>) -> Unit)? = null,
    ): RadarUiState = rankMatchedFeed(current, onProgress, onScoringDone, onPartial)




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

    internal fun tailorTarget(listing: Listing): TailorTarget = TailorTarget(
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
    fun checkFirstMoverAlerts() = checkFirstMoverAlertsImpl()

    override fun triggerFollowUpNudgeNotificationPublic() = triggerFollowUpNudgeNotification()
    fun triggerFollowUpNudgeNotification() = triggerFollowUpNudgeNotificationImpl()

    override suspend fun ensureApplicationPublic(
        jobId: String,
        initialStage: ApplicationStage,
        note: String,
    ) = ensureApplication(jobId, initialStage, note)

    override suspend fun moveApplicationStagePublic(
        applicationId: String,
        nextStage: ApplicationStage,
        note: String,
        snapshotId: String?,
    ) = moveApplicationStage(applicationId, nextStage, note, snapshotId)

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

    /** Chains Sniper approval through CV_DRAFT to READY_TO_APPLY with its snapshot. */

    override suspend fun persistOutreachSequencePublic(
        application: ApplicationEntity,
        listing: Listing?,
    ) = persistOutreachSequence(application, listing)

    override fun refreshWarRoomPublic() { viewModelScope.launch { refreshWarRoom() } }
    override suspend fun refreshWarRoomSuspend() = refreshWarRoom()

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
    fun loadPage(page: Int) = loadPageImpl(page)

    fun loadNextPage() = loadNextPageImpl()

    fun loadMore() = loadMoreImpl()

    fun loadMoreJobs() = loadMoreJobsImpl()

    fun fetchForTab(isMatched: Boolean, force: Boolean = false) = fetchForTabImpl(isMatched, force)

    fun refreshLiveFeed(append: Boolean = false) = refreshLiveFeedImpl(append)

    /** One pull of the live feed. The startup gate awaits this directly. */
    internal suspend fun performLiveFeed(append: Boolean = false) = performLiveFeedImpl(append)

    fun bootstrapApp() = bootstrapAppImpl()

    fun retryBootstrap() = retryBootstrapImpl()

    /** Close the gate with whatever the Room cache holds when the service is down. */
    fun continueOfflineFromBootstrap() = continueOfflineFromBootstrapImpl()

    /**
     * One location selection from any hub or sheet control. Updates the
     * canonical fields together so the label, filters and fetch never drift.
     */
    fun setLocationSelection(
        countries: List<String>,
        cities: List<String>,
        includeGlobalRemote: Boolean,
    ) = setLocationSelectionImpl(countries, cities, includeGlobalRemote)

    /** Country/city chosen from the dynamic backend lists; both may be blank. */
    fun setLocationFilter(country: String, city: String) = setLocationFilterImpl(country, city)

    fun clearLocationFilter() = clearLocationFilterImpl()

    fun setRemoteOnly(enabled: Boolean) = setRemoteOnlyImpl(enabled)

    /** Load the dynamic country list (GeoNames + live catalog). */
    fun loadGeoCountries(query: String = "") = loadGeoCountriesImpl(query)

    /** Load cities for one country code from the loaded shard; never hardcoded. */
    fun loadGeoCities(country: String, query: String = "") = loadGeoCitiesImpl(country, query)

    fun setClosingSoon(enabled: Boolean) = setClosingSoonImpl(enabled)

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
    ) = applyFiltersImpl(
        workModes,
        employmentTypes,
        minMatchPercent,
        closingSoon,
        remoteScopes,
        seniorities,
        postedWithinDays,
    )

    /** Clear every chip filter and run a single fresh search. */
    fun resetFilters() = resetFiltersImpl()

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

    fun refreshActionHub() = refreshActionHubImpl()

    fun closeActionPrep() = closeActionPrepImpl()

    fun loadPrepChecklist(entryId: String) = loadPrepChecklistImpl(entryId)

    fun addPipelineEntry(title: String, company: String, sourceUrl: String = "") =
        addPipelineEntryImpl(title, company, sourceUrl)

    fun updatePipelineNotes(id: String, notes: String) = updatePipelineNotesImpl(id, notes)

    fun updatePipelineOutreach(id: String, draft: String) = updatePipelineOutreachImpl(id, draft)

    /** Set or clear the follow-up date for one pipeline entry. */
    fun updatePipelineFollowUp(id: String, nextFollowUpAt: Long?) =
        updatePipelineFollowUpImpl(id, nextFollowUpAt)

    fun movePipelineStage(id: String, target: PipelineStage) = movePipelineStageImpl(id, target)

    fun deletePipelineEntry(id: String) = deletePipelineEntryImpl(id)

    fun addChecklistItem(entryId: String, label: String) = addChecklistItemImpl(entryId, label)

    fun toggleChecklistItem(item: PipelineChecklistEntity) = toggleChecklistItemImpl(item)

    fun deleteChecklistItem(item: PipelineChecklistEntity) = deleteChecklistItemImpl(item)

    fun setClientLeadSaved(id: String, isSaved: Boolean) = setClientLeadSavedImpl(id, isSaved)

    fun dismissClientLead(id: String) = dismissClientLeadImpl(id)

    // ---- ATS Check (fix-and-recheck loop, 100% local)

    fun selectAtsTarget(listingId: String) = selectAtsTargetImpl(listingId)

    fun selectAtsTargetFromText(jdText: String) = selectAtsTargetFromTextImpl(jdText)

    /** Section-aware editor: replace the edited CV section, then re-score locally. */
    fun onAtsResumeSectionEdited(section: AtsSection, body: String) =
        onAtsResumeSectionEditedImpl(section, body)

    /** Inline Quick Edit: debounce 300 ms, then re-score locally. */
    fun onAtsResumeEdited(text: String) = onAtsResumeEditedImpl(text)

    fun toggleAtsFix(fixId: String) = toggleAtsFixImpl(fixId)

    /** Apply one audit fix into the right CV section and re-score immediately. */
    fun applyAtsAuditFix(item: AtsAuditItem) = applyAtsAuditFixImpl(item)

    /** Undo the last audit fix and restore the exact previous resume text. */
    fun undoAtsAuditFix() = undoAtsAuditFixImpl()

    fun applyAtsFix(fix: AtsFixItem) = applyAtsFixImpl(fix)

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
