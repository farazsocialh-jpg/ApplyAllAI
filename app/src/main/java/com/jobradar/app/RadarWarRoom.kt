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


internal fun RadarViewModel.checkFirstMoverAlertsImpl() {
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
internal fun RadarViewModel.triggerFollowUpNudgeNotificationImpl() {        val enabled = state.onboarding.notifications ||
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

internal fun RadarViewModel.followUpFor(stage: ApplicationStage, now: Long): Long? = when (stage) {
    ApplicationStage.APPLIED -> now + FOLLOW_UP_WINDOW_MS
    else -> null
}
internal suspend fun RadarViewModel.ensureApplication(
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
internal suspend fun RadarViewModel.moveApplicationStage(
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
internal suspend fun RadarViewModel.ensureApplied(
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
internal suspend fun RadarViewModel.ensureReadyToApply(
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
internal suspend fun RadarViewModel.persistOutreachSequence(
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
internal suspend fun RadarViewModel.refreshWarRoom() {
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
