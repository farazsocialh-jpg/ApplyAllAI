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


internal fun RadarViewModel.rankMatchedFeed(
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

internal fun RadarViewModel.refreshFeedAsync() {
    rankFeedJob?.cancel()
    val snapshot = state
    rankFeedJob = viewModelScope.launch {
        val ranked = withContext(Dispatchers.Default) {
            rankMatchedFeed(snapshot)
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
