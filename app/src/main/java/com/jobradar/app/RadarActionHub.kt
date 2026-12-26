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


private val defaultChecklistLabels = listOf(
    "Review the posting",
    "Tailor CV to the role",
    "Send outreach message",
    "Follow up after 5 days",
)

/** Reload the three Action Hub tables from the encrypted database. */
internal fun RadarViewModel.refreshActionHubImpl() {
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

internal fun RadarViewModel.closeActionPrepImpl() = update {
    it.copy(actionPrepEntryId = null, prepChecklist = emptyList())
}

internal fun RadarViewModel.loadPrepChecklistImpl(entryId: String) {
    viewModelScope.launch {
        val s = storeRef ?: return@launch
        val items = withContext(Dispatchers.IO) {
            runCatching { s.checklist(entryId) }.getOrDefault(emptyList())
        }
        update { if (it.actionPrepEntryId == entryId) it.copy(prepChecklist = items) else it }
    }
}

internal fun RadarViewModel.addPipelineEntryImpl(title: String, company: String, sourceUrl: String = "") {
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

internal fun RadarViewModel.persistPipelineEntry(entry: PipelineEntryEntity) {
    viewModelScope.launch {
        val s = storeRef ?: return@launch
        withContext(Dispatchers.IO) { runCatching { s.savePipelineEntry(entry) } }
    }
}

internal fun RadarViewModel.updateEntry(id: String, transform: (PipelineEntryEntity) -> PipelineEntryEntity) {
    val current = state.pipelineEntries.firstOrNull { it.id == id } ?: return
    val updated = transform(current).copy(updatedAt = System.currentTimeMillis())
    update { it.copy(pipelineEntries = it.pipelineEntries.map { e -> if (e.id == id) updated else e }) }
    persistPipelineEntry(updated)
}

internal fun RadarViewModel.updatePipelineNotesImpl(id: String, notes: String) = updateEntry(id) { it.copy(notes = notes) }

internal fun RadarViewModel.updatePipelineOutreachImpl(id: String, draft: String) = updateEntry(id) { it.copy(outreachDraft = draft) }

/** Set or clear the follow-up date for one pipeline entry. */
internal fun RadarViewModel.updatePipelineFollowUpImpl(id: String, nextFollowUpAt: Long?) {
    updateEntry(id) { it.copy(nextFollowUpAt = nextFollowUpAt) }
    update {
        it.copy(message = if (nextFollowUpAt == null) "Follow-up date cleared" else "Follow-up date saved")
    }
}

internal fun RadarViewModel.movePipelineStageImpl(id: String, target: PipelineStage) {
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

internal fun RadarViewModel.deletePipelineEntryImpl(id: String) {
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

internal fun RadarViewModel.addChecklistItemImpl(entryId: String, label: String) {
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

internal fun RadarViewModel.toggleChecklistItemImpl(item: PipelineChecklistEntity) {
    val next = item.copy(isDone = !item.isDone)
    update { current ->
        current.copy(prepChecklist = current.prepChecklist.map { if (it.id == item.id) next else it })
    }
    viewModelScope.launch {
        val s = storeRef ?: return@launch
        withContext(Dispatchers.IO) { runCatching { s.saveChecklistItem(next) } }
    }
}

internal fun RadarViewModel.deleteChecklistItemImpl(item: PipelineChecklistEntity) {
    update { current ->
        current.copy(prepChecklist = current.prepChecklist.filterNot { it.id == item.id })
    }
    viewModelScope.launch {
        val s = storeRef ?: return@launch
        withContext(Dispatchers.IO) { runCatching { s.deleteChecklistItem(item.id) } }
    }
}

internal fun RadarViewModel.setClientLeadSavedImpl(id: String, isSaved: Boolean) {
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

internal fun RadarViewModel.dismissClientLeadImpl(id: String) {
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

internal fun RadarViewModel.selectAtsTargetImpl(listingId: String) {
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

internal fun RadarViewModel.selectAtsTargetFromTextImpl(jdText: String) {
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
internal fun RadarViewModel.onAtsResumeSectionEditedImpl(section: AtsSection, body: String) {
    val updated = AtsResumeSections.replaceBody(state.atsResumeText, section, body)
    onAtsResumeEdited(updated)
}

/** Inline Quick Edit: debounce 300 ms, then re-score locally. */
internal fun RadarViewModel.onAtsResumeEditedImpl(text: String) {
    update { it.copy(atsResumeText = text) }
    atsRecheckJob?.cancel()
    atsRecheckJob = viewModelScope.launch {
        delay(300)
        runAtsRecheck()
        persistAtsDraft()
    }
}

internal fun RadarViewModel.toggleAtsFixImpl(fixId: String) {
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
internal fun RadarViewModel.applyAtsAuditFixImpl(item: AtsAuditItem) {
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
internal fun RadarViewModel.undoAtsAuditFixImpl() {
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

internal fun RadarViewModel.applyAtsFixImpl(fix: AtsFixItem) {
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

internal fun RadarViewModel.atsTarget(current: RadarUiState): AtsTarget? = when (current.atsTargetKind) {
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

internal fun RadarViewModel.runAtsRecheck() {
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

internal fun RadarViewModel.persistAtsDraft() {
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
internal fun RadarViewModel.masterResumeText(profile: Profile?): String {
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
