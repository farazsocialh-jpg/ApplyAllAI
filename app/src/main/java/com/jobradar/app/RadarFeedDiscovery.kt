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


internal fun RadarViewModel.loadPageImpl(page: Int) {
    val target = clampExplorePage(page, state.totalJobsCount)
    update { current -> current.copy(currentPage = target, hasMoreJobs = false) }
    refreshLiveFeed(append = false)
}

internal fun RadarViewModel.loadNextPageImpl() {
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

internal fun RadarViewModel.loadMoreImpl() = loadNextPage()
internal fun RadarViewModel.loadMoreJobsImpl() = loadNextPage()

internal fun RadarViewModel.fetchForTabImpl(isMatched: Boolean, force: Boolean = false) {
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

internal fun RadarViewModel.refreshLiveFeedImpl(append: Boolean = false) {
    if (append && (state.discoveryInFlight || !state.hasMoreJobs)) return
    if (!append) {
        liveFeedJob?.cancel()
        if (state.allJobsMode) update { it.copy(currentPage = 1) }
    }
    val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { performLiveFeed(append) }
    liveFeedJob = job
    job.start()
}

/** One pull of the live feed. The startup gate awaits this directly. */
internal suspend fun RadarViewModel.performLiveFeedImpl(append: Boolean = false) {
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
                val cached = runCatching { withContext(Dispatchers.IO) { store.cachedListings() } }.getOrDefault(emptyList())
                update { cur ->
                    val withCache = if (cur.liveListings.isEmpty() && cached.isNotEmpty()) {
                        cur.copy(liveListings = cached)
                    } else cur
                    withCache.copy(
                        discoveryInFlight = false,
                        message = if (cached.isNotEmpty()) "Offline - showing cached jobs" else shard.error,
                    )
                }
                if (cached.isNotEmpty()) runCatching { refreshFeedAsync() }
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
internal suspend fun RadarViewModel.performExplorePage() {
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
            update { it.copy(exploreInFlight = false, exploreError = "Offline - could not load this page") }
        }
        else -> {
            update { it.copy(exploreInFlight = false) }
        }
    }
}

// ------------------------------------------------------------- startup gate


/**
 * Startup gate: four steps tied strictly to real work, with no timers and
 * no backend middleman. Step 1 checks the saved Room cache and saved Master
 * Profile on IO. Step 2 fetches the HF CDN shard on IO. Step 3 scores the
 * listings with RadarRanker / MatchEngine on Default and reports the real
 * processed / total tick. Step 4 sorts and commits the ranked feed once.
 */
internal fun RadarViewModel.bootstrapAppImpl() {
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
                rankMatchedFeed(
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
internal fun RadarViewModel.updateFromWorker(transform: (RadarUiState) -> RadarUiState) {
    if (Looper.myLooper() == Looper.getMainLooper()) update(transform)
    else viewModelScope.launch(Dispatchers.Main.immediate) { update(transform) }
}

internal fun RadarViewModel.retryBootstrapImpl() = bootstrapApp()

/** Close the gate with whatever the Room cache holds when the service is down. */
internal fun RadarViewModel.continueOfflineFromBootstrapImpl() {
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
internal fun RadarViewModel.setLocationSelectionImpl(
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
internal fun RadarViewModel.setLocationFilterImpl(country: String, city: String) {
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

internal fun RadarViewModel.clearLocationFilterImpl() {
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

internal fun RadarViewModel.setRemoteOnlyImpl(enabled: Boolean) {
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


/** Load the dynamic country list (GeoNames + live catalog). */
internal fun RadarViewModel.loadGeoCountriesImpl(query: String = "") {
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
internal fun RadarViewModel.loadGeoCitiesImpl(country: String, query: String = "") {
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

internal fun RadarViewModel.setClosingSoonImpl(enabled: Boolean) {
    update { it.copy(closingSoonOnly = enabled) }
    refreshLiveFeed(append = false)
}

/**
 * Apply the chip filters once, on the sheet's Apply tap, and run a single search.
 */
internal fun RadarViewModel.applyFiltersImpl(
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
internal fun RadarViewModel.resetFiltersImpl() {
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
