package com.jobradar.app.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jobradar.app.FeedMode
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.*
import java.util.*
import java.io.File
import com.jobradar.core.audit.*
import com.jobradar.core.cvlab.*
import com.jobradar.core.tailor.*
import com.jobradar.core.templates.*
import com.jobradar.core.trust.*
import com.jobradar.core.warroom.*
import com.jobradar.core.factdiff.*
import com.jobradar.core.insidetrack.*
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.jobradar.app.*
import com.jobradar.app.data.*
import com.jobradar.app.RadarSharedState
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.RadarTab
import com.jobradar.app.data.WarRoomDetailTab
import com.jobradar.app.deepLinkTo

/**
 * Base for the screen-scoped ViewModels introduced in v2.4.
 *
 * Every screen VM shares one [RadarSharedState] (owned by
 * [com.jobradar.app.RadarViewModel]) and only exposes the intents its screen
 * needs. Data-heavy work (repositories, outbox, scheduling) stays in the
 * app-scoped host; navigation, selection and filter state live here.
 */
/**
 * Host surface the screen-scoped ViewModels depend on instead of the concrete
 * [com.jobradar.app.RadarViewModel]. Implemented by the app-scoped host.
 */
interface RadarHost {
    val preferences: android.content.SharedPreferences
    val store: com.jobradar.app.data.ProfileStore
    val outbox: com.jobradar.app.data.OutboxRepository
    var pendingApplyDraft: com.jobradar.app.data.CvDraftEntity?
    fun <T : android.app.Application> getApplication(): T
    fun buildAudit(review: com.jobradar.app.data.ReviewDraft, persona: com.jobradar.app.data.Persona): com.jobradar.core.audit.CvAuditResult
    fun tailorTargetPublic(listing: com.jobradar.app.data.Listing): com.jobradar.core.tailor.TailorTarget
    suspend fun revalidatePublic(url: String): com.jobradar.app.data.UrlCheck
    suspend fun ensureApplicationPublic(jobId: String, initialStage: com.jobradar.core.warroom.ApplicationStage, note: String): com.jobradar.app.data.ApplicationEntity
    suspend fun moveApplicationStagePublic(applicationId: String, nextStage: com.jobradar.core.warroom.ApplicationStage, note: String, snapshotId: String? = null): com.jobradar.app.data.ApplicationEntity?
    suspend fun ensureAppliedPublic(application: com.jobradar.app.data.ApplicationEntity, note: String): com.jobradar.app.data.ApplicationEntity?
    suspend fun ensureReadyToApplyPublic(application: com.jobradar.app.data.ApplicationEntity, note: String, snapshotId: String): com.jobradar.app.data.ApplicationEntity?
    suspend fun persistOutreachSequencePublic(applied: com.jobradar.app.data.ApplicationEntity, listing: com.jobradar.app.data.Listing?)
    suspend fun refreshWarRoomSuspend()
    fun refreshWarRoomPublic()
    fun triggerFollowUpNudgeNotificationPublic()
    fun scheduleOutboxSyncPublic()
    fun refreshFeedPublic(current: com.jobradar.app.RadarUiState): com.jobradar.app.RadarUiState
    fun refreshLiveFeedPublic()
    fun checkFirstMoverAlertsPublic()
    fun renderCvPreviewPublic(templateId: String)
    fun transitionApplication(applicationId: String, nextStage: com.jobradar.core.warroom.ApplicationStage, note: String?)
}

abstract class RadarScreenViewModel(
    protected val shared: RadarSharedState,
    protected val host: RadarHost? = null,
) : ViewModel() {
    val state: RadarUiState get() = shared.state

    protected fun update(block: (RadarUiState) -> RadarUiState) = shared.update(block)
}

class RadarFeedViewModel(
    shared: RadarSharedState,
    private val refresh: (RadarUiState) -> RadarUiState = { it },
    host: RadarHost? = null,
) : RadarScreenViewModel(shared, host) {

    var applyLaunchAtMs: Long = 0L
    var applyReadyMarked: Boolean = false

    fun selectPersona(id: String) = update { refresh(it.copy(activePersonaId = id)) }
    fun setFilter(filter: com.jobradar.app.data.FeedFilter) =
        update { refresh(it.copy(filter = filter)) }

    fun setAllJobsMode(enabled: Boolean) {
        update { refresh(it.copy(allJobsMode = enabled, jobBrowseMode = if (enabled) com.jobradar.app.data.JobBrowseMode.ALL_JOBS else com.jobradar.app.data.JobBrowseMode.FOR_YOU, jobOffset = 0, hasMoreJobs = false, liveListings = emptyList())) }
        host?.refreshLiveFeedPublic()
    }
    fun setAllJobs(enabled: Boolean) = setAllJobsMode(enabled)
    fun setJobMode(mode: com.jobradar.app.data.JobBrowseMode) = setJobBrowseMode(mode)
    fun setJobsMode(mode: com.jobradar.app.data.JobBrowseMode) = setJobBrowseMode(mode)
    fun setBrowseMode(mode: com.jobradar.app.data.JobBrowseMode) = setJobBrowseMode(mode)
    fun setJobBrowseMode(mode: com.jobradar.app.data.JobBrowseMode) {
        update { refresh(it.copy(jobBrowseMode = mode, allJobsMode = mode == com.jobradar.app.data.JobBrowseMode.ALL_JOBS, jobOffset = 0, hasMoreJobs = false, liveListings = emptyList())) }
        host?.refreshLiveFeedPublic()
    }
    fun toggleAllJobs() = setAllJobsMode(!(state.allJobsMode || state.jobBrowseMode == com.jobradar.app.data.JobBrowseMode.ALL_JOBS))

    fun setWorkModeFilter(mode: String?) = update {
        val updated = it.personas.map { p ->
            if (p.id == it.activePersonaId) p.copy(workMode = mode ?: "Any") else p
        }
        it.copy(personas = updated)
    }

    fun setEmploymentTypeFilter(types: Set<String>?) = update {
        val updated = it.personas.map { p ->
            if (p.id == it.activePersonaId) p.copy(employmentTypes = types ?: setOf("Full-Time", "Fractional", "Contract")) else p
        }
        it.copy(personas = updated)
    }

    fun setSalaryCurrency(currency: String) = update {
        val updated = it.personas.map { p ->
            if (p.id == it.activePersonaId) p.copy(salaryCurrency = currency.trim().ifBlank { null }) else p
        }
        it.copy(personas = updated)
    }

    fun setPreferredCountries(countries: List<String>) = update {
        val cleaned = countries
            .map { it.trim().uppercase() }
            .filter { it.isNotBlank() }
            .distinct()
        val updated = it.personas.map { p ->
            if (p.id == it.activePersonaId) p.copy(preferredCountries = cleaned) else p
        }
        it.copy(personas = updated)
    }

    // The debounced refresh lives in RadarViewModel; keep the reset here.
    fun setSearch(query: String) = update { refresh(it.copy(search = query, jobOffset = 0, hasMoreJobs = false, liveListings = emptyList())) }

    fun setMode(mode: FeedMode) = update { it.copy(mode = mode, focusIndex = 0) }

    fun setPlausibleOptIn(show: Boolean) = update { refresh(it.copy(plausibleOptIn = show)) }
    fun setStrictEligibility(strict: Boolean) = update { refresh(it.copy(strictEligibility = strict)) }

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

    fun requestDismiss(id: String) = update { it.copy(pendingDismissId = id) }

    fun cancelDismiss() = update { it.copy(pendingDismissId = null) }

    fun dismissPending(reason: String) {
        val o = host ?: return
        val id = state.pendingDismissId ?: return
        update {
            refresh(it.copy(
                pendingDismissId = null,
                dismissed = it.dismissed + (id to reason),
                undoDismiss = com.jobradar.app.DismissUndo(id, reason),
                openJobId = if (it.openJobId == id) null else it.openJobId,
            ))
        }
        viewModelScope.launch {
            o.outbox.append(com.jobradar.app.data.OutboxTypes.DISMISS, id, reason)
            o.scheduleOutboxSyncPublic()
            val pending = o.outbox.pendingCount()
            update { it.copy(pendingOutbox = pending, syncState = com.jobradar.app.data.SyncState.PENDING, syncStatus = com.jobradar.app.data.SyncState.PENDING, outboxSyncState = com.jobradar.app.data.SyncState.PENDING) }
        }
    }

    fun undoDismiss() {
        val o = host ?: return
        val undo = state.undoDismiss ?: return
        update {
            refresh(it.copy(
                dismissed = it.dismissed - undo.jobId,
                undoDismiss = null,
            ))
        }
        viewModelScope.launch {
            o.outbox.append(com.jobradar.app.data.OutboxTypes.UNDO_DISMISS, undo.jobId, undo.reason)
            o.scheduleOutboxSyncPublic()
            val pending = o.outbox.pendingCount()
            update { it.copy(pendingOutbox = pending, syncState = com.jobradar.app.data.SyncState.PENDING, syncStatus = com.jobradar.app.data.SyncState.PENDING, outboxSyncState = com.jobradar.app.data.SyncState.PENDING) }
        }
    }

    fun requestReport(id: String) = update { it.copy(reportingJobId = id) }

    fun cancelReport() = update { it.copy(reportingJobId = null) }

    fun report(reason: String) {
        val o = host ?: return
        val id = state.reportingJobId ?: return
        update { it.copy(reportingJobId = null, reported = it.reported + id, message = "Reported · $reason") }
        viewModelScope.launch {
            o.outbox.append(com.jobradar.app.data.OutboxTypes.REPORT, id, reason)
            o.scheduleOutboxSyncPublic()
            val pending = o.outbox.pendingCount()
            update { it.copy(pendingOutbox = pending, syncState = com.jobradar.app.data.SyncState.PENDING, syncStatus = com.jobradar.app.data.SyncState.PENDING, outboxSyncState = com.jobradar.app.data.SyncState.PENDING) }
        }
    }

    fun checkApplyLink() {
        val o = host ?: return
        val id = state.openJobId ?: return
        val listing = state.ranked(id)?.listing ?: return
        if (state.applyInFlight) return
        update { it.copy(applyInFlight = true, urlCheck = null) }
        viewModelScope.launch {
            val check = o.revalidatePublic(listing.applyUrl)
            update { it.copy(applyInFlight = false, urlCheck = check) }
        }
    }

    fun markApplyLaunched(url: String? = null) {
        applyLaunchAtMs = System.currentTimeMillis()
        applyReadyMarked = state.urlCheck?.ok == true
        update { it.copy(awaitingApplyReturn = true, urlCheck = null) }
    }

    fun recordCustomTabEvent(event: String, url: String? = null) {
        if ((event == "launch" || event == "pause") && applyLaunchAtMs == 0L) {
            applyLaunchAtMs = System.currentTimeMillis()
        }
    }

    fun onReturnFromApply() {
        val o = host ?: return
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
            o.outbox.append(com.jobradar.app.data.OutboxTypes.APPLICATION_RETURNED, jobId)
            o.scheduleOutboxSyncPublic()
        }
    }

    fun completeApplication(completed: Boolean) {
        val o = host ?: return
        val jobId = state.applyReturnPrompt ?: return
        o.pendingApplyDraft = null
        update {
            it.copy(
                applyReturnPrompt = null,
                applied = if (completed) it.applied + jobId else it.applied,
                message = if (completed) "Marked as applied" else "Logged as not completed",
            )
        }
        viewModelScope.launch {
            o.outbox.append(
                if (completed) com.jobradar.app.data.OutboxTypes.APPLICATION_COMPLETED else com.jobradar.app.data.OutboxTypes.APPLICATION_SKIPPED,
                jobId,
            )
            o.scheduleOutboxSyncPublic()
            if (completed) {
                val listing = state.ranked(jobId)?.listing
                withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val application = o.ensureApplicationPublic(
                        jobId = jobId,
                        initialStage = com.jobradar.core.warroom.ApplicationStage.SHORTLISTED,
                        note = "Application completed",
                    )
                    val applied = o.ensureAppliedPublic(
                        application = application,
                        note = "Marked applied after returning from the Custom Tab",
                    )
                    if (applied != null) o.persistOutreachSequencePublic(applied, listing)
                }
                o.refreshWarRoomSuspend()
                o.triggerFollowUpNudgeNotificationPublic()
            }
            val pending = o.outbox.pendingCount()
            update { it.copy(pendingOutbox = pending, syncState = com.jobradar.app.data.SyncState.PENDING, syncStatus = com.jobradar.app.data.SyncState.PENDING, outboxSyncState = com.jobradar.app.data.SyncState.PENDING) }
        }
    }

    fun saveDraftForJob(jobId: String) {
        val o = host ?: return
        val draft = o.pendingApplyDraft?.takeIf { it.jobId == jobId }
        if (draft == null) {
            update { it.copy(applyReturnPrompt = null, message = "Nothing to save for this application") }
            return
        }
        viewModelScope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) { o.store.saveDraft(draft) }
            o.pendingApplyDraft = null
            update {
                it.copy(
                    applyReturnPrompt = null,
                    drafts = it.drafts + (
                        jobId to com.jobradar.app.data.CvDraftInfo(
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
        val o = host ?: return
        o.pendingApplyDraft = null
        update {
            it.copy(
                applyReturnPrompt = null,
                brokenLinks = it.brokenLinks + jobId,
                message = "Broken link reported",
            )
        }
        viewModelScope.launch {
            o.outbox.append(com.jobradar.app.data.OutboxTypes.BROKEN_LINK, jobId, "Broken link")
            o.scheduleOutboxSyncPublic()
            val pending = o.outbox.pendingCount()
            update { it.copy(pendingOutbox = pending, syncState = com.jobradar.app.data.SyncState.PENDING, syncStatus = com.jobradar.app.data.SyncState.PENDING, outboxSyncState = com.jobradar.app.data.SyncState.PENDING) }
        }
    }

    fun addPastedJobUrl(url: String) {
        val o = host ?: return
        val trimmed = url.trim()
        if (!trimmed.startsWith("http")) {
            update { it.copy(message = "Paste a valid job URL (https://...)") }
            return
        }
        val listing = com.jobradar.app.data.Listing(
            id = "url-${trimmed.hashCode()}",
            title = "Saved Job Link",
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
        // Keep the link even when the backend is asleep: the stub goes into Room
        // so the pasted URL survives a cold restart and a later scrape.
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { o.store.saveCachedListings(listOf(listing)) } }
        }
        update {
            val merged = (listOf(listing) + it.liveListings).distinctBy { l -> l.id }
            o.refreshFeedPublic(
                it.copy(
                    liveListings = merged,
                    message = "Saved link locally (backend offline for full scrape)",
                ),
            )
        }
    }
}

class CvLabViewModel(shared: RadarSharedState, host: RadarHost? = null) : RadarScreenViewModel(shared, host) {
    fun selectTemplate(templateId: String) {
        update { it.copy(selectedTemplate = templateId) }
        host?.renderCvPreviewPublic(templateId)
    }

    fun startFix(issueId: String) = update {
        val card = it.fixStates[issueId] ?: com.jobradar.app.data.FixCardState()
        it.copy(fixStates = it.fixStates + (issueId to card.copy(questionOpen = true)))
    }

    fun setFixAnswer(issueId: String, answer: String) = update { current ->
        val issue = current.fixQueue.firstOrNull { it.id == issueId } ?: return@update current
        val card = current.fixStates[issueId] ?: com.jobradar.app.data.FixCardState()
        val preview = com.jobradar.core.cvlab.FixQueue.propose(issue, answer)
        current.copy(
            fixStates = current.fixStates + (issueId to card.copy(answer = answer, proposal = preview.text)),
        )
    }

    fun proposeFix(issueId: String) = update { current ->
        val issue = current.fixQueue.firstOrNull { it.id == issueId } ?: return@update current
        val card = current.fixStates[issueId] ?: com.jobradar.app.data.FixCardState()
        val proposal = com.jobradar.core.cvlab.FixQueue.propose(issue, card.answer)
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
        val card = it.fixStates[issueId] ?: com.jobradar.app.data.FixCardState()
        it.copy(fixStates = it.fixStates + (issueId to card.copy(edited = text, proposal = text)))
    }

    fun skipFix(issueId: String) = update {
        val card = it.fixStates[issueId] ?: com.jobradar.app.data.FixCardState()
        it.copy(fixStates = it.fixStates + (issueId to card.copy(status = com.jobradar.app.data.IssueStatus.SKIPPED)))
    }

    fun openSkillConfirm(issueId: String) = update {
        it.copy(skillConfirmIssueId = issueId, skillEvidence = "")
    }

    fun cancelSkillConfirm() = update { it.copy(skillConfirmIssueId = null, skillEvidence = "") }

    fun setSkillProficiency(proficiency: com.jobradar.core.cvlab.SkillProficiency) =
        update { it.copy(skillProficiency = proficiency) }

    fun setSkillEvidence(evidence: String) = update { it.copy(skillEvidence = evidence) }

    fun confirmSkill(issueId: String) {
        val o = host ?: return
        val current = state
        val issue = current.fixQueue.firstOrNull { it.id == issueId } ?: return
        val confirmation = com.jobradar.core.cvlab.SkillConfirmation(
            skill = issue.bullet.orEmpty(),
            proficiency = current.skillProficiency,
            roleEvidence = current.skillEvidence,
        )
        val proposal = com.jobradar.core.cvlab.FixQueue.propose(issue, null, confirmation)
        if (proposal.skillToAdd == null) {
            update {
                it.copy(
                    message = proposal.changeSummary,
                    skillConfirmIssueId = null,
                    skillEvidence = "",
                )
            }
        } else {
            val card = current.fixStates[issueId] ?: com.jobradar.app.data.FixCardState()
            update { it.copy(skillConfirmIssueId = null, skillEvidence = "") }
            applyAcceptedFix(issue, card, proposal)
        }
    }

    fun acceptFix(issueId: String) {
        val o = host ?: return
        val current = state
        val issue = current.fixQueue.firstOrNull { it.id == issueId } ?: return
        val card = current.fixStates[issueId] ?: com.jobradar.app.data.FixCardState()
        if (card.edited != null) {
            factDiffBlockPublic(card.edited, answers = listOfNotNull(issue.bullet, card.answer))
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
            card.edited != null -> com.jobradar.core.cvlab.FixProposal(card.edited, "Edited rewrite", false)
            else -> com.jobradar.core.cvlab.FixQueue.propose(issue, card.answer)
        }

        when {
            issue.kind == com.jobradar.core.cvlab.FixKind.CHRONOLOGY_GAP || issue.kind == com.jobradar.core.cvlab.FixKind.LAYOUT_RISK -> update {
                it.copy(
                    fixStates = it.fixStates + (issueId to card.copy(status = com.jobradar.app.data.IssueStatus.ACCEPTED)),
                    message = proposal.changeSummary,
                )
            }

            proposal.requiresSkillConfirmation -> update {
                it.copy(skillConfirmIssueId = issueId, skillEvidence = "")
            }

            else -> applyAcceptedFix(issue, card, proposal)
        }
    }

    private fun applyAcceptedFix(issue: com.jobradar.core.cvlab.FixIssue, card: com.jobradar.app.data.FixCardState, proposal: com.jobradar.core.cvlab.FixProposal) {
        val o = host ?: return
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
        val result = com.jobradar.core.cvlab.FixQueue.apply(profile.bullets, issue, proposal)
        val nextReview = current.review.copy(bullets = result.bullets)
        val nextSkills = (profile.skills + listOfNotNull(result.addedSkill)).distinct()
        val nextProfile = profile.copy(bullets = result.bullets, skills = nextSkills)
        val nextAudit = o.buildAudit(nextReview, profile.persona)
        val versionId = java.util.UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        update {
            it.copy(
                profile = nextProfile,
                audit = nextAudit,
                review = nextReview,
                currentVersionId = versionId,
                versions = listOf(
                    com.jobradar.app.data.VersionSummary(
                        versionId = versionId,
                        label = "Fix · ${issue.title}",
                        origin = com.jobradar.app.data.ORIGIN_FIX_QUEUE,
                        score = nextAudit.displayedTotal,
                        band = nextAudit.band.label,
                        createdAt = now,
                    ),
                ) + it.versions,
                fixStates = it.fixStates + (issue.id to card.copy(status = com.jobradar.app.data.IssueStatus.ACCEPTED)),
                message = "Accepted · ${proposal.changeSummary}",
            )
        }
        host?.renderCvPreviewPublic(state.selectedTemplate)
        val parentVersionId = current.masterVersionId ?: current.currentVersionId
        val bulletIndex = issue.bulletIndex
        val proposedText = proposal.text
        viewModelScope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                o.store.saveChild(
                    versionId = versionId,
                    profile = nextProfile,
                    audit = nextAudit,
                    review = nextReview,
                    origin = com.jobradar.app.data.ORIGIN_FIX_QUEUE,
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

        val target = host!!.tailorTargetPublic(listing)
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
                val allowHttp = CvImportClient.isDebuggable(host!!.getApplication<android.app.Application>())
                val remote = RemoteRadarClient.tailor(
                    preferences = host!!.preferences,
                    jobId = jobId,
                    jobDescription = listing.description,
                    masterFacts = profile.bullets,
                    allowHttp = allowHttp,
                    consent = ProcessingConsentStore.load(host!!.preferences),
                )
                if (remote is RemoteOutcome.Ok) applyRemoteTailor(jobId, remote.value)
            }
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val application = host!!.ensureApplicationPublic(
                    jobId = jobId,
                    initialStage = ApplicationStage.SHORTLISTED,
                    note = "Opened Sniper review",
                )
                host!!.moveApplicationStagePublic(
                    applicationId = application.applicationId,
                    nextStage = ApplicationStage.CV_DRAFT,
                    note = "Sniper CV draft opened",
                )
            }
            host!!.refreshWarRoomSuspend()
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
    fun factDiffBlockPublic(proposal: String, answers: List<String> = emptyList()): String? = factDiffBlock(proposal, answers)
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
            target = host!!.tailorTargetPublic(listing),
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
        val context = host!!.getApplication<android.app.Application>()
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
            val allowHttp = CvImportClient.isDebuggable(host!!.getApplication<android.app.Application>())
            val remoteCv = withContext(Dispatchers.IO) {
                RemoteRadarClient.cvPdf(
                    preferences = host!!.preferences,
                    resume = resume,
                    templateId = sniper.templateId,
                    allowHttp = allowHttp,
                    consent = ProcessingConsentStore.load(host!!.preferences),
                )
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
                    preferences = host!!.preferences,
                    fullName = profile.fullName,
                    company = employer,
                    role = sniper.jobTitle,
                    paragraphs = SniperContent.coverLetter(sniper),
                    allowHttp = allowHttp,
                    consent = ProcessingConsentStore.load(host!!.preferences),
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
        val dir = File(host!!.getApplication<android.app.Application>().filesDir, "preview").apply { mkdirs() }
        return File(dir, name).apply { writeBytes(bytes) }
    }

    /** The server's ResumeDocument contract, built from the reviewed profile. */
    private fun buildResume(profile: Profile, sniper: SniperState): JsonObject =
        PdfExport.resumeJson(
            profile = profile,
            summary = SniperContent.summary(sniper),
            bullets = SniperContent.bullets(sniper),
            skills = SniperContent.skills(sniper).ifEmpty { profile.skills },
        )

    fun downloadSniperCv() {
        val current = state
        val sniper = current.sniper ?: return
        val profile = current.profile ?: return
        val context = host!!.getApplication<android.app.Application>()
        val listing = current.ranked(sniper.jobId)?.listing
        viewModelScope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    PdfExport.exportCvServerFirst(
                        context = context,
                        preferences = host!!.preferences,
                        profile = profile,
                        audit = current.audit,
                        templateId = sniper.templateId,
                        summary = SniperContent.summary(sniper),
                        bullets = SniperContent.bullets(sniper),
                        jobId = sniper.jobId,
                        skills = SniperContent.skills(sniper),
                        extraEvidence = listOfNotNull(listing?.title, listing?.employer, listing?.description) +
                            listing?.skills.orEmpty(),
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
                label = "Tailored CV · ${sniper.jobTitle}",
                templateId = sniper.templateId,
                fileName = file.name,
                jobId = sniper.jobId,
            )
            withContext(Dispatchers.IO) { host!!.store.addExport(record) }
            update {
                it.copy(
                    exports = listOf(record.summary()) + it.exports,
                    message = "CV saved · $location · ${result.badge}",
                )
            }
        }
    }

    fun shareSniperCv() {
        val current = state
        val sniper = current.sniper ?: return
        val profile = current.profile ?: return
        val context = host!!.getApplication<android.app.Application>()
        val listing = current.ranked(sniper.jobId)?.listing
        viewModelScope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    PdfExport.exportCv(
                        context = context,
                        profile = profile,
                        audit = current.audit,
                        templateId = sniper.templateId,
                        summary = SniperContent.summary(sniper),
                        bullets = SniperContent.bullets(sniper),
                        jobId = sniper.jobId,
                        skills = SniperContent.skills(sniper),
                        extraEvidence = listOfNotNull(listing?.title, listing?.employer, listing?.description) +
                            listing?.skills.orEmpty(),
                    )
                }
            }
            val file = outcome.getOrElse { error ->
                update { it.copy(message = error.message ?: "Export blocked by preflight") }
                return@launch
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
        val context = host!!.getApplication<android.app.Application>()
        val template = AtsTemplateStudio.template(state.selectedTemplate)
        viewModelScope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    PdfExport.exportCv(
                        context = context,
                        profile = profile,
                        audit = audit,
                        templateId = template.id,
                        summary = "",
                        bullets = profile.bullets,
                    )
                }
            }
            val file = outcome.getOrElse { error ->
                update { it.copy(message = error.message ?: "Export blocked by preflight") }
                return@launch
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
        val context = host!!.getApplication<android.app.Application>()
        val listing = current.ranked(sniper.jobId)?.listing
        viewModelScope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    PdfExport.exportCover(
                        context = context,
                        profile = profile,
                        subject = "Application for ${sniper.jobTitle}",
                        paragraphs = SniperContent.coverLetter(sniper),
                        templateId = sniper.templateId,
                        jobId = sniper.jobId,
                        extraEvidence = listOfNotNull(
                            sniper.jobTitle,
                            listing?.employer,
                            listing?.description,
                        ) + listing?.skills.orEmpty(),
                    )
                }
            }
            val file = outcome.getOrElse { error ->
                update { it.copy(message = error.message ?: "Export blocked by preflight") }
                return@launch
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
            withContext(Dispatchers.IO) { host!!.store.addExport(record) }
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
            val check = host!!.revalidatePublic(listing.applyUrl)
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
            host!!.pendingApplyDraft = CvDraftEntity(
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
                host!!.store.saveSnapshot(snapshot)
                host!!.store.deleteDraft(sniper.jobId)
                val application = host!!.ensureApplicationPublic(
                    jobId = sniper.jobId,
                    initialStage = ApplicationStage.CV_DRAFT,
                    note = "Approved tailored application",
                )
                host!!.ensureReadyToApplyPublic(
                    application = application,
                    note = "CV r${sniper.cvRevision} and cover r${sniper.coverRevision} frozen",
                    snapshotId = snapshot.snapshotId,
                )
            }
            host!!.refreshWarRoomSuspend()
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
            withContext(Dispatchers.IO) { host!!.store.saveDraft(entity) }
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
            withContext(Dispatchers.IO) { host!!.store.saveDraft(draft) }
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
            withContext(Dispatchers.IO) { host!!.store.deleteDraft(jobId) }
        }
    }

}

class WarRoomViewModel(shared: RadarSharedState, host: RadarHost? = null) : RadarScreenViewModel(shared, host) {
    fun selectApplication(
        applicationId: String,
        tab: WarRoomDetailTab = WarRoomDetailTab.STAGE,
    ) = update { it.copy(selectedAppId = applicationId, warRoomDetailTab = tab) }

    fun clearSelectedApplication() = update {
        it.copy(selectedAppId = null, warRoomDetailTab = WarRoomDetailTab.STAGE)
    }

    fun setDetailTab(tab: WarRoomDetailTab) = update { it.copy(warRoomDetailTab = tab) }

    fun setContactRoleFilter(filter: String) =
        update { it.copy(contactRoleFilter = filter.ifBlank { "All" }) }

    fun refreshFollowUpNudges() = update {
        it.copy(dueFollowUps = com.jobradar.app.dueFollowUps(it.applications, System.currentTimeMillis()))
    }

    fun openWarRoom() {
        val o = host ?: return
        update { it.copy(tab = com.jobradar.app.data.RadarTab.WAR_ROOM) }
        viewModelScope.launch {
            o.refreshWarRoomSuspend()
            o.checkFirstMoverAlertsPublic()
            o.triggerFollowUpNudgeNotificationPublic()
        }
    }

    fun transitionApplication(applicationId: String, nextStage: com.jobradar.core.warroom.ApplicationStage, note: String?) {
        val o = host ?: return
        viewModelScope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                o.moveApplicationStagePublic(
                    applicationId = applicationId,
                    nextStage = nextStage,
                    note = note?.ifBlank { "Manual stage change" } ?: "Manual stage change",
                )
            }
            o.refreshWarRoomSuspend()
            o.triggerFollowUpNudgeNotificationPublic()
        }
    }

    fun setEmailIntelEnabled(enabled: Boolean) {
        val o = host ?: return
        o.preferences.edit().putBoolean("email_intel", enabled).apply()
        update { it.copy(emailIntelEnabled = enabled) }
    }

    fun addHiringContact(
        applicationId: String,
        name: String,
        roleTitle: String,
        email: String,
        verification: String,
        catchAllDomain: Boolean,
        sourceNote: String,
    ) {
        val o = host ?: return
        if (applicationId.isBlank() || email.isBlank()) {
            update { it.copy(message = "A contact needs an application and an email address") }
            return
        }
        val safeVerification = verification.trim().uppercase()
            .takeIf { it in com.jobradar.app.data.ContactVerification.ALL } ?: com.jobradar.app.data.ContactVerification.UNKNOWN
        viewModelScope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                o.store.saveHiringContact(
                    com.jobradar.app.data.HiringContactEntity(
                        contactId = java.util.UUID.randomUUID().toString(),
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
            o.refreshWarRoomSuspend()
        }
    }

    fun revealHiringTeam(
        applicationId: String,
        companyDomain: String,
        contactName: String,
        contactRole: String,
    ) {
        val o = host ?: return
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
            val allowHttp = com.jobradar.app.data.CvImportClient.isDebuggable(o.getApplication())
            val result = com.jobradar.app.data.RemoteRadarClient.research(
                preferences = o.preferences,
                jobId = application.jobId,
                companyDomain = companyDomain,
                contactName = contactName,
                contactRole = contactRole,
                allowHttp = allowHttp,
                consent = com.jobradar.app.data.ProcessingConsentStore.load(o.preferences),
            )
            when (result) {
                is com.jobradar.app.data.RemoteOutcome.Ok -> {
                    val contact = result.value
                    val verification = when (contact.verification.lowercase()) {
                        "public_verified" -> com.jobradar.app.data.ContactVerification.PUBLIC_VERIFIED
                        "pattern_inferred" -> com.jobradar.app.data.ContactVerification.PATTERN_INFERRED
                        "smtp_deliverable" -> com.jobradar.app.data.ContactVerification.SMTP_DELIVERABLE
                        else -> com.jobradar.app.data.ContactVerification.UNKNOWN
                    }
                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                        o.store.saveHiringContact(
                            com.jobradar.app.data.HiringContactEntity(
                                contactId = contact.contactId.ifBlank { java.util.UUID.randomUUID().toString() },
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
                    o.refreshWarRoomSuspend()
                    update { it.copy(message = "Inside Track verified ${contact.email}") }
                }
                is com.jobradar.app.data.RemoteOutcome.Error -> update { it.copy(message = result.message) }
            }
        }
    }

    fun recordInboxSignal(
        applicationId: String,
        senderDomain: String,
        subjectSummary: String,
        kind: String,
    ) {
        val o = host ?: return
        if (!state.emailIntelEnabled || applicationId.isBlank()) return
        val normalizedKind = kind.trim().uppercase().ifBlank { "UNKNOWN" }
        val suggested = suggestedStageForSignal(normalizedKind)
        viewModelScope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                o.store.saveInboxSignal(
                    com.jobradar.app.data.InboxSignalEntity(
                        signalId = java.util.UUID.randomUUID().toString(),
                        applicationId = applicationId,
                        senderDomain = senderDomain.trim().lowercase(),
                        subjectSummary = subjectSummary.trim(),
                        kind = normalizedKind,
                        suggestedStage = suggested.name,
                        status = com.jobradar.app.data.InboxSignalStatus.PENDING,
                        createdAt = System.currentTimeMillis(),
                    ),
                )
            }
            o.refreshWarRoomSuspend()
        }
    }

    private fun suggestedStageForSignal(kind: String): com.jobradar.core.warroom.ApplicationStage = when (kind) {
        "INTERVIEW", "INTERVIEW_INVITE" -> com.jobradar.core.warroom.ApplicationStage.INTERVIEW
        "ASSESSMENT", "TAKE_HOME", "CODING_CHALLENGE" -> com.jobradar.core.warroom.ApplicationStage.ASSESSMENT
        "FINAL_INTERVIEW", "ONSITE" -> com.jobradar.core.warroom.ApplicationStage.FINAL_INTERVIEW
        "OFFER" -> com.jobradar.core.warroom.ApplicationStage.OFFER
        "NEGOTIATION" -> com.jobradar.core.warroom.ApplicationStage.NEGOTIATION
        "SCREENING", "RECRUITER_SCREEN" -> com.jobradar.core.warroom.ApplicationStage.SCREENING
        "REJECTION", "REJECTED" -> com.jobradar.core.warroom.ApplicationStage.REJECTED
        "WITHDRAWAL", "WITHDRAWN" -> com.jobradar.core.warroom.ApplicationStage.WITHDRAWN
        "ACKNOWLEDGEMENT", "ACKNOWLEDGED", "APPLICATION_RECEIVED" ->
            com.jobradar.core.warroom.ApplicationStage.APPLIED
        else -> com.jobradar.core.warroom.ApplicationStage.APPLIED
    }

    fun confirmInboxSignalStage(signalId: String) {
        val o = host ?: return
        viewModelScope.launch {
            val signal = withContext(kotlinx.coroutines.Dispatchers.IO) { o.store.inboxSignalById(signalId) } ?: return@launch
            if (signal.status != com.jobradar.app.data.InboxSignalStatus.PENDING) return@launch
            val target = com.jobradar.core.warroom.ApplicationStage.fromStored(signal.suggestedStage)
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                o.store.saveInboxSignal(signal.copy(status = com.jobradar.app.data.InboxSignalStatus.CONFIRMED))
            }
            o.refreshWarRoomSuspend()
            if (target != null) {
                o.transitionApplication(
                    applicationId = signal.applicationId,
                    nextStage = target,
                    note = "Confirmed inbox signal: ${signal.subjectSummary}",
                )
            }
        }
    }

    fun dismissInboxSignal(signalId: String) {
        val o = host ?: return
        viewModelScope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                val signal = o.store.inboxSignalById(signalId) ?: return@withContext
                o.store.saveInboxSignal(signal.copy(status = com.jobradar.app.data.InboxSignalStatus.DISMISSED))
            }
            o.refreshWarRoomSuspend()
        }
    }

    fun saveApplicationNotes(applicationId: String, notes: String) {
        val o = host ?: return
        viewModelScope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                val current = o.store.applicationById(applicationId) ?: return@withContext
                o.store.saveApplication(
                    current.copy(
                        notes = notes,
                        updatedAt = System.currentTimeMillis(),
                        version = current.version + 1,
                    ),
                )
            }
            o.refreshWarRoomSuspend()
        }
    }

    fun updateOutreachDraft(draftId: String, subject: String, body: String, status: String) {
        val o = host ?: return
        val safeStatus = status.trim().uppercase()
            .takeIf { it in setOf("DRAFT", "SENT", "SKIPPED") }
            ?: "DRAFT"
        viewModelScope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                val current = o.store.outreachDraftById(draftId) ?: return@withContext
                o.store.saveOutreachDraft(
                    current.copy(
                        subject = subject,
                        body = body,
                        status = safeStatus,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            o.refreshWarRoomSuspend()
        }
    }

    fun generateInterviewPrep(applicationId: String) {
        val o = host ?: return
        val application = state.application(applicationId) ?: return
        val profile = state.profile ?: return
        val listing = state.ranked(application.jobId)?.listing
        viewModelScope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                val target = listing?.let { o.tailorTargetPublic(it) } ?: com.jobradar.core.tailor.TailorTarget(
                    jobTitle = application.jobTitle,
                    employer = application.employer,
                    description = application.notes.orEmpty(),
                    skills = emptyList(),
                    seniority = state.activePersona.seniority,
                    personaTitles = state.activePersona.targetTitles,
                )
                val dossier = com.jobradar.core.warroom.InterviewPrepEngine.build(
                    bullets = profile.bullets,
                    skills = profile.skills,
                    target = target,
                )
                val existing = o.store.interviewNotes(applicationId).firstOrNull()
                o.store.saveInterviewNote(
                    com.jobradar.app.data.InterviewNoteEntity(
                        interviewId = existing?.interviewId ?: java.util.UUID.randomUUID().toString(),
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
            o.refreshWarRoomSuspend()
        }
    }

    private fun formatInterviewPrep(dossier: com.jobradar.core.warroom.InterviewPrepDossier): String = buildString {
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

    fun saveInterviewNotes(
        applicationId: String,
        stageLabel: String,
        notes: String,
        outcome: String,
    ) {
        val o = host ?: return
        viewModelScope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                val existing = o.store.interviewNotes(applicationId).firstOrNull()
                o.store.saveInterviewNote(
                    com.jobradar.app.data.InterviewNoteEntity(
                        interviewId = existing?.interviewId ?: java.util.UUID.randomUUID().toString(),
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
            o.refreshWarRoomSuspend()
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
        val o = host ?: return
        val safeDecision = decision.trim().uppercase().takeIf {
            it in setOf(
                com.jobradar.app.data.OfferDecision.PENDING.name,
                com.jobradar.app.data.OfferDecision.ACCEPTED.name,
                com.jobradar.app.data.OfferDecision.DECLINED.name,
                com.jobradar.app.data.OfferDecision.NEGOTIATING.name,
            )
        } ?: com.jobradar.app.data.OfferDecision.PENDING.name
        viewModelScope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                val existing = o.store.offers(applicationId).firstOrNull()
                o.store.saveOffer(
                    com.jobradar.app.data.OfferEntity(
                        offerId = existing?.offerId ?: java.util.UUID.randomUUID().toString(),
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
            o.refreshWarRoomSuspend()
        }
    }
}

class IntelViewModel(shared: RadarSharedState, host: RadarHost? = null) : RadarScreenViewModel(shared, host) {
    fun openTab() = update { it.copy(tab = RadarTab.INTEL) }
}

class AuthSettingsViewModel(shared: RadarSharedState, host: RadarHost? = null) : RadarScreenViewModel(shared, host) {
    fun openSettings() = update { it.copy(showSettings = true) }

    fun closeSettings() = update { it.copy(showSettings = false) }

    fun setTheme(theme: com.jobradar.app.ThemeChoice) {
        val o = host ?: return
        o.preferences.edit()
            .putBoolean("oled", theme == com.jobradar.app.ThemeChoice.OLED_DARK)
            .putString("theme_choice", theme.name)
            .apply()
        update { it.copy(theme = theme) }
    }

    fun setFontScale(scale: Float) {
        val clamped = scale.coerceIn(0.85f, 1.3f)
        host?.preferences?.edit()?.putFloat("font_scale", clamped)?.apply()
        update { it.copy(fontScale = clamped) }
    }

    fun setRemoteProcessingConsent(enabled: Boolean) {
        val o = host ?: return
        val consent = com.jobradar.app.data.ProcessingConsentStore
            .setRemoteProcessing(o.preferences, enabled)
        update {
            it.copy(
                remoteProcessingConsent = consent.granted.isNotEmpty(),
                message = if (enabled) {
                    "Remote processing on · backend features allowed"
                } else {
                    "Remote processing off · on-device only"
                },
            )
        }
    }

    fun setTimezone(zoneId: String) {
        val o = host ?: return
        val resolved = com.jobradar.app.RadarNotifications.zoneOf(zoneId).id
        if (resolved == state.timezone) return
        o.preferences.edit().putString("timezone", resolved).apply()
        update { it.copy(timezone = resolved, message = "Quiet hours use $resolved") }
        if (state.apiAuthToken.isBlank()) return
        viewModelScope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.jobradar.app.data.RemoteRadarClient.patchPreferences(
                    preferences = o.preferences,
                    patch = kotlinx.serialization.json.buildJsonObject { put("timezone", resolved) },
                    allowHttp = com.jobradar.app.data.CvImportClient.isDebuggable(o.getApplication()),
                    consent = com.jobradar.app.data.ProcessingConsentStore.load(o.preferences),
                )
            }
        }
    }

    fun setApiBaseUrl(value: String) {
        val o = host ?: return
        val candidate = value.trim().trimEnd('/')
        val allowHttp = com.jobradar.app.data.CvImportClient.isDebuggable(o.getApplication())
        val valid = runCatching { java.net.URL(candidate) }.getOrNull()
            ?.let { com.jobradar.app.data.CvImportClient.isAllowedUrl(it, allowHttp) } == true
        if (!valid) {
            update {
                it.copy(
                    message = if (allowHttp) {
                        "Enter an http(s) API base URL, e.g. ${com.jobradar.app.data.CvImportClient.DEFAULT_BASE_URL}"
                    } else {
                        "Release builds require an https:// API base URL"
                    },
                )
            }
            return
        }
        o.preferences.edit().putString(com.jobradar.app.data.CvImportClient.PREFS_KEY, candidate).apply()
        update { it.copy(apiBaseUrl = candidate, message = "Import service set to $candidate") }
    }

    fun setApiAuthToken(token: String) {
        val o = host ?: return
        val clean = token.trim()
        val stored = runCatching { com.jobradar.app.data.AuthTokenCrypto.encrypt(clean) }.getOrNull()
        if (clean.isNotBlank() && stored == null) {
            update { it.copy(message = "Could not store the token securely on this device") }
            return
        }
        o.preferences.edit().putString(com.jobradar.app.data.CvImportClient.TOKEN_PREFS_KEY, stored.orEmpty()).apply()
        update {
            it.copy(
                apiAuthToken = clean,
                message = if (clean.isBlank()) "Backend token cleared" else "Backend token saved",
            )
        }
        o.refreshLiveFeedPublic()
    }

    fun registerAccount(email: String, password: String, fullName: String) {
        val o = host ?: return
        viewModelScope.launch {
            update { it.copy(authLoading = true, message = "Creating account…") }
            val allowHttp = com.jobradar.app.data.CvImportClient.isDebuggable(o.getApplication())
            when (val result = com.jobradar.app.data.AuthClient.authenticate(o.preferences, true, email, password, fullName, allowHttp)) {
                is com.jobradar.app.data.AuthResult.Success -> {
                    o.scheduleOutboxSyncPublic()
                    update { it.copy(apiAuthToken = result.accessToken, authLoading = false, message = "Account created", syncState = com.jobradar.app.data.SyncState.PENDING, syncStatus = com.jobradar.app.data.SyncState.PENDING, outboxSyncState = com.jobradar.app.data.SyncState.PENDING) }
                    o.refreshLiveFeedPublic()
                }
                is com.jobradar.app.data.AuthResult.Failure -> update { it.copy(authLoading = false, message = result.error) }
            }
        }
    }

    fun signInAccount(email: String, password: String) {
        val o = host ?: return
        viewModelScope.launch {
            update { it.copy(authLoading = true, message = "Signing in…") }
            val allowHttp = com.jobradar.app.data.CvImportClient.isDebuggable(o.getApplication())
            when (val result = com.jobradar.app.data.AuthClient.authenticate(o.preferences, false, email, password, "", allowHttp)) {
                is com.jobradar.app.data.AuthResult.Success -> {
                    o.scheduleOutboxSyncPublic()
                    update { it.copy(apiAuthToken = result.accessToken, authLoading = false, message = "Signed in", syncState = com.jobradar.app.data.SyncState.PENDING, syncStatus = com.jobradar.app.data.SyncState.PENDING, outboxSyncState = com.jobradar.app.data.SyncState.PENDING) }
                    o.refreshLiveFeedPublic()
                }
                is com.jobradar.app.data.AuthResult.Failure -> update { it.copy(authLoading = false, message = result.error) }
            }
        }
    }

    fun signOutAccount() {
        val o = host ?: return
        o.preferences.edit()
            .remove(com.jobradar.app.data.CvImportClient.TOKEN_PREFS_KEY)
            .remove(com.jobradar.app.data.AuthClient.REFRESH_TOKEN_PREFS_KEY)
            .apply()
        runCatching { com.jobradar.app.data.AuthTokenCrypto.delete(o.getApplication()) }
        update { it.copy(apiAuthToken = "", authLoading = false, message = "Signed out") }
        o.refreshLiveFeedPublic()
    }

    fun verifyPlayBilling(purchaseToken: String) {
        val o = host ?: return
        viewModelScope.launch {
            val result = withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.jobradar.app.data.AuthClient.verifyPlayPurchase(o.preferences, purchaseToken, com.jobradar.app.data.CvImportClient.isDebuggable(o.getApplication()))
            }
            update { it.copy(message = result) }
        }
    }

    fun continueWithGoogle(activity: android.app.Activity?) {
        val o = host ?: return
        if (activity == null) {
            update { it.copy(message = "Google Sign-In needs a foreground activity.") }
            return
        }
        val clientId = o.getApplication<android.app.Application>()
            .getString(com.jobradar.app.R.string.google_server_client_id).trim()
        if (clientId.isBlank()) {
            update { it.copy(message = "Google Sign-In is not configured for this build.") }
            return
        }
        viewModelScope.launch {
            val idToken = runCatching { com.jobradar.app.data.GoogleSignIn.idToken(activity, clientId) }.getOrNull()
            if (idToken.isNullOrBlank()) {
                update { it.copy(message = "Google Sign-In was cancelled.") }
                return@launch
            }
            val allowHttp = com.jobradar.app.data.CvImportClient.isDebuggable(o.getApplication())
            when (val result = com.jobradar.app.data.AuthClient.google(o.preferences, idToken, allowHttp)) {
                is com.jobradar.app.data.AuthResult.Success -> {
                    o.scheduleOutboxSyncPublic()
                    update { it.copy(apiAuthToken = result.accessToken, message = "Signed in with Google", syncState = com.jobradar.app.data.SyncState.PENDING, syncStatus = com.jobradar.app.data.SyncState.PENDING, outboxSyncState = com.jobradar.app.data.SyncState.PENDING) }
                    o.refreshLiveFeedPublic()
                }
                is com.jobradar.app.data.AuthResult.Failure -> update { it.copy(message = result.error) }
            }
        }
    }
}

/** Manual DI graph: one shared state, one VM per screen, no extra framework. */
class RadarViewModelGraph(
    val shared: RadarSharedState,
    refresh: (RadarUiState) -> RadarUiState = { it },
    host: RadarHost? = null,
) {
    val feed = RadarFeedViewModel(shared, refresh, host)
    val cvLab = CvLabViewModel(shared, host)
    val warRoom = WarRoomViewModel(shared, host)
    val intel = IntelViewModel(shared, host)
    val authSettings = AuthSettingsViewModel(shared, host)
}
