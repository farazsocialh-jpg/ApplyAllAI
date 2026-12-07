package com.jobradar.app.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jobradar.app.FeedMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
 * app-scoped owner; navigation, selection and filter state live here.
 */
abstract class RadarScreenViewModel(
    protected val shared: RadarSharedState,
    protected val owner: RadarViewModel? = null,
) : ViewModel() {
    val state: RadarUiState get() = shared.state

    protected fun update(block: (RadarUiState) -> RadarUiState) = shared.update(block)
}

class RadarFeedViewModel(
    shared: RadarSharedState,
    private val refresh: (RadarUiState) -> RadarUiState = { it },
    owner: RadarViewModel? = null,
) : RadarScreenViewModel(shared, owner) {

    var applyLaunchAtMs: Long = 0L
    var applyReadyMarked: Boolean = false

    fun selectPersona(id: String) = update { refresh(it.copy(activePersonaId = id)) }
    fun setFilter(filter: com.jobradar.app.data.FeedFilter) =
        update { refresh(it.copy(filter = filter)) }

    fun setSearch(query: String) = update { refresh(it.copy(search = query)) }

    fun setMode(mode: FeedMode) = update { it.copy(mode = mode, focusIndex = 0) }

    fun setPlausibleOptIn(show: Boolean) = update { refresh(it.copy(plausibleOptIn = show)) }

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
        val o = owner ?: return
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
            update { it.copy(pendingOutbox = pending) }
        }
    }

    fun undoDismiss() {
        val o = owner ?: return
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
            update { it.copy(pendingOutbox = pending) }
        }
    }

    fun requestReport(id: String) = update { it.copy(reportingJobId = id) }

    fun cancelReport() = update { it.copy(reportingJobId = null) }

    fun report(reason: String) {
        val o = owner ?: return
        val id = state.reportingJobId ?: return
        update { it.copy(reportingJobId = null, reported = it.reported + id, message = "Reported · $reason") }
        viewModelScope.launch {
            o.outbox.append(com.jobradar.app.data.OutboxTypes.REPORT, id, reason)
            o.scheduleOutboxSyncPublic()
            val pending = o.outbox.pendingCount()
            update { it.copy(pendingOutbox = pending) }
        }
    }

    fun checkApplyLink() {
        val o = owner ?: return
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
        val o = owner ?: return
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
        val o = owner ?: return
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
            update { it.copy(pendingOutbox = pending) }
        }
    }

    fun saveDraftForJob(jobId: String) {
        val o = owner ?: return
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
        val o = owner ?: return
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
            update { it.copy(pendingOutbox = pending) }
        }
    }

    fun addPastedJobUrl(url: String) {
        val o = owner ?: return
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
            o.refreshFeedPublic(it.copy(liveListings = merged, message = "Added pasted job URL to Radar"))
        }
    }
}

class CvLabViewModel(shared: RadarSharedState, owner: RadarViewModel? = null) : RadarScreenViewModel(shared, owner) {
    fun selectTemplate(templateId: String) = update { it.copy(selectedTemplate = templateId) }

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
        val o = owner ?: return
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
        val o = owner ?: return
        val current = state
        val issue = current.fixQueue.firstOrNull { it.id == issueId } ?: return
        val card = current.fixStates[issueId] ?: com.jobradar.app.data.FixCardState()
        if (card.edited != null) {
            o.factDiffBlockPublic(card.edited, answers = listOfNotNull(issue.bullet, card.answer))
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
        val o = owner ?: return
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
}

class WarRoomViewModel(shared: RadarSharedState, owner: RadarViewModel? = null) : RadarScreenViewModel(shared, owner) {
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
        val o = owner ?: return
        update { it.copy(tab = com.jobradar.app.data.RadarTab.WAR_ROOM) }
        viewModelScope.launch {
            o.refreshWarRoomSuspend()
            o.checkFirstMoverAlertsPublic()
            o.triggerFollowUpNudgeNotificationPublic()
        }
    }

    fun transitionApplication(applicationId: String, nextStage: com.jobradar.core.warroom.ApplicationStage, note: String?) {
        val o = owner ?: return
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
        val o = owner ?: return
        o.preferences.edit().putBoolean("email_intel", enabled).apply()
        update { it.copy(emailIntelEnabled = enabled) }
    }
}

class IntelViewModel(shared: RadarSharedState, owner: RadarViewModel? = null) : RadarScreenViewModel(shared, owner) {
    fun openTab() = update { it.copy(tab = RadarTab.INTEL) }
}

class AuthSettingsViewModel(shared: RadarSharedState, owner: RadarViewModel? = null) : RadarScreenViewModel(shared, owner) {
    fun openSettings() = update { it.copy(showSettings = true) }

    fun closeSettings() = update { it.copy(showSettings = false) }

    fun setTheme(theme: com.jobradar.app.ThemeChoice) {
        val o = owner ?: return
        o.preferences.edit().putBoolean("oled", theme == com.jobradar.app.ThemeChoice.OLED_DARK).apply()
        update { it.copy(theme = theme) }
    }

    fun setFontScale(scale: Float) {
        val clamped = scale.coerceIn(0.85f, 1.3f)
        owner?.preferences?.edit()?.putFloat("font_scale", clamped)?.apply()
        update { it.copy(fontScale = clamped) }
    }

    fun setTimezone(zoneId: String) {
        val o = owner ?: return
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
                )
            }
        }
    }

    fun setApiBaseUrl(value: String) {
        val o = owner ?: return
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
        val o = owner ?: return
        val clean = token.trim()
        o.preferences.edit().putString(com.jobradar.app.data.CvImportClient.TOKEN_PREFS_KEY, clean).apply()
        update {
            it.copy(
                apiAuthToken = clean,
                message = if (clean.isBlank()) "Backend token cleared" else "Backend token saved",
            )
        }
        o.refreshLiveFeedPublic()
    }

    fun verifyPlayBilling(purchaseToken: String) {
        val o = owner ?: return
        viewModelScope.launch {
            val result = withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.jobradar.app.data.AuthClient.verifyPlayPurchase(o.preferences, purchaseToken, com.jobradar.app.data.CvImportClient.isDebuggable(o.getApplication()))
            }
            update { it.copy(message = result) }
        }
    }

    fun continueWithGoogle(activity: android.app.Activity?) {
        val o = owner ?: return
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
                    update { it.copy(apiAuthToken = result.accessToken, message = "Signed in with Google") }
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
    owner: RadarViewModel? = null,
) {
    val feed = RadarFeedViewModel(shared, refresh, owner)
    val cvLab = CvLabViewModel(shared, owner)
    val warRoom = WarRoomViewModel(shared, owner)
    val intel = IntelViewModel(shared, owner)
    val authSettings = AuthSettingsViewModel(shared, owner)
}
