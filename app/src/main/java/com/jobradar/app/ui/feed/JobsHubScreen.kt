package com.jobradar.app.ui.feed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jobradar.app.EXPLORE_PAGE_SIZE
import com.jobradar.app.RadarUiState
import com.jobradar.app.data.DefaultLocationResolver
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.RadarTab
import com.jobradar.app.ui.theme.ApplyAllTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Jobs Hub: pill tab bar (Matched | Explore) with a swipeable pager, one
 * independent filter state per tab, and a shared all-filters sheet.
 *
 * Matched filters the local feed with its own query. Explore sends its query
 * to the server search and pages through all matching results.
 */
@Composable
fun JobsHubScreen(
    state: RadarUiState,
    vm: RadarViewModel,
    modifier: Modifier = Modifier,
    listStates: MutableMap<String, LazyListState> = remember { mutableStateMapOf() },
) {
    val p = ApplyAllTheme.palette
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = if (state.allJobsMode) 1 else 0) { 2 }

    // Shared location state used by both tabs so they can never drift.
    val initialLocationToken = remember(state.profile, state.activePersona, state.onboarding) {
        DefaultLocationResolver.resolve(
            saved = vm.preferences.getString("saved_location", null),
            resume = state.profile?.location ?: state.activePersona.location,
            onboarding = state.onboarding.location,
            fallback = "All",
        )
    }
    val initialLocation = remember(initialLocationToken) {
        when (initialLocationToken) {
            "All" -> Triple(emptyList<String>(), emptyList<String>(), false)
            "Remote" -> Triple(emptyList(), emptyList(), true)
            else -> Triple(listOf(initialLocationToken), emptyList(), false)
        }
    }

    // Canonical location lives in RadarUiState. Tab filters copy it below.
    val initialLocationText = (state.selectedCities + state.selectedCountries).joinToString(", ")
    var matchedFilter by remember {
        mutableStateOf(
            JobFilterState(
                selectedCountries = state.selectedCountries,
                selectedCities = state.selectedCities,
                includeGlobalRemote = state.includeGlobalRemote,
                location = initialLocationText,
            ),
        )
    }
    var exploreFilter by remember {
        mutableStateOf(
            JobFilterState(
                selectedCountries = state.selectedCountries,
                selectedCities = state.selectedCities,
                includeGlobalRemote = state.includeGlobalRemote,
                location = initialLocationText,
            ),
        )
    }
    var matchedSort by remember { mutableStateOf(JobsSort.BEST_MATCH) }
    var exploreSort by remember { mutableStateOf(JobsSort.BEST_MATCH) }
    var filtersTab by remember { mutableStateOf<JobsTab?>(null) }
    var filterDraft by remember { mutableStateOf(JobFilterState()) }
    var showLocationSheet by remember { mutableStateOf(false) }

    fun applySharedLocation(countries: List<String>, cities: List<String>, globalRemote: Boolean) {
        vm.preferences.edit().putString(
            "saved_location",
            when {
                countries.isNotEmpty() -> countries.first()
                globalRemote -> "Remote"
                else -> "All"
            },
        ).apply()
        vm.setLocationSelection(countries, cities, globalRemote)
    }

    // Keep both tab filters on the same canonical location as RadarUiState.
    LaunchedEffect(state.selectedCountries, state.selectedCities, state.includeGlobalRemote) {
        val locationText = (state.selectedCities + state.selectedCountries).joinToString(", ")
        fun sync(filter: JobFilterState) = if (
            filter.selectedCountries == state.selectedCountries &&
            filter.selectedCities == state.selectedCities &&
            filter.includeGlobalRemote == state.includeGlobalRemote &&
            filter.location == locationText
        ) {
            filter
        } else {
            filter.copy(
                selectedCountries = state.selectedCountries,
                selectedCities = state.selectedCities,
                includeGlobalRemote = state.includeGlobalRemote,
                location = locationText,
            )
        }
        matchedFilter = sync(matchedFilter)
        exploreFilter = sync(exploreFilter)
    }

    // Compute the default location once on load if nothing is selected yet.
    LaunchedEffect(Unit) {
        if (vm.state.selectedCountry.isBlank() && vm.state.selectedCountries.isEmpty() &&
            !vm.state.includeGlobalRemote
        ) {
            val (countries, cities, globalRemote) = initialLocation
            applySharedLocation(countries, cities, globalRemote)
        }
    }

    val reviewedIds = remember(state.saved, state.dismissed, state.applied) {
        state.saved + state.dismissed.keys + state.applied
    }

    // Explore owns the server query so it can page all matching results.
    // Matched keeps its own query local and never sends it to the server.
    // Only react once the swipe has settled to avoid per-pixel recomposition.
    LaunchedEffect(pagerState.settledPage, exploreFilter.query) {
        val explore = pagerState.settledPage == 1
        val targetQuery = if (explore) exploreFilter.query.trim() else ""
        if (state.search != targetQuery) vm.setSearch(targetQuery)
        if (state.allJobsMode != explore) vm.setAllJobsMode(explore)
    }

    // Explore chip or sheet filter changes restart at Page 1 on the server.
    // Query changes are handled by the debounced effect above.
    var previousExploreFilter by remember { mutableStateOf(exploreFilter) }
    LaunchedEffect(exploreFilter) {
        val previous = previousExploreFilter
        previousExploreFilter = exploreFilter
        val initialLoadRunning = state.exploreInFlight && state.currentPage == 1
        if (
            pagerState.settledPage == 1 &&
            previous != exploreFilter &&
            previous.query == exploreFilter.query &&
            !initialLoadRunning
        ) {
            val serverWorkMode = when {
                exploreFilter.remoteOnly -> "remote"
                exploreFilter.workModes.size == 1 -> exploreFilter.workModes.first()
                else -> null
            }
            vm.setExploreWorkMode(serverWorkMode)
        }
    }

    val exploreTotalCount = if (state.exploreTotal > 0) state.exploreTotal else state.totalJobsCount
    val exploreTotalPages = maxOf(
        1,
        (exploreTotalCount + EXPLORE_PAGE_SIZE - 1) / EXPLORE_PAGE_SIZE,
    )
    val matchedVisible = filterJobs(
        feed = state.feed,
        tab = JobsTab.MATCHED,
        filter = matchedFilter,
        targetTitles = state.activePersona.targetTitles,
        reviewedIds = reviewedIds,
        strictEligibility = state.strictEligibility,
        sort = matchedSort,
    )
    var matchedPage by remember { mutableStateOf(1) }
    val matchedTotalPages = maxOf(
        1,
        (matchedVisible.size + EXPLORE_PAGE_SIZE - 1) / EXPLORE_PAGE_SIZE,
    )
    // Reset to Page 1 when the user changes Matched filters or sort.
    LaunchedEffect(matchedFilter, matchedSort) {
        matchedPage = 1
    }
    // Clamp if jobs disappear (for example after dismissing or reviewing an item).
    val safeMatchedPage = matchedPage.coerceIn(1, matchedTotalPages)
    LaunchedEffect(safeMatchedPage) {
        if (matchedPage != safeMatchedPage) matchedPage = safeMatchedPage
    }
    val matchedPageItems = remember(matchedVisible, safeMatchedPage) {
        val from = (safeMatchedPage - 1) * EXPLORE_PAGE_SIZE
        val to = minOf(from + EXPLORE_PAGE_SIZE, matchedVisible.size)
        if (from in 0..matchedVisible.size) matchedVisible.subList(from, to) else emptyList()
    }
    val exploreVisible = filterJobs(
        feed = state.exploreFeed,
        tab = JobsTab.EXPLORE,
        filter = exploreFilter,
        targetTitles = state.activePersona.targetTitles,
        reviewedIds = reviewedIds,
        strictEligibility = state.strictEligibility,
        sort = exploreSort,
    )
    Column(modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 20.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Jobs",
                style = MaterialTheme.typography.displayMedium,
                color = p.primaryText,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { vm.openTab(RadarTab.INTEL) }) {
                Icon(Icons.Filled.Info, contentDescription = "Tools & intel", tint = p.secondaryText)
            }
            val refreshing = state.discoveryInFlight || state.exploreInFlight
            IconButton(onClick = { vm.refreshLiveFeed() }, enabled = !refreshing) {
                Icon(
                    Icons.Filled.Refresh,
                    contentDescription = "Refresh jobs",
                    tint = if (refreshing) p.secondaryText.copy(alpha = 0.4f) else p.secondaryText,
                )
            }
            IconButton(onClick = { vm.openSettings() }) {
                Icon(Icons.Filled.Settings, contentDescription = "Profile & settings", tint = p.secondaryText)
            }
        }

        PagerPillBar(pagerState = pagerState, scope = scope)

        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            key = { it },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { page ->
            val tab = if (page == 0) JobsTab.MATCHED else JobsTab.EXPLORE
            val filter = if (tab == JobsTab.MATCHED) matchedFilter else exploreFilter
            val setFilter: (JobFilterState) -> Unit = { next ->
                if (tab == JobsTab.MATCHED) matchedFilter = next else exploreFilter = next
            }
            val sort = if (tab == JobsTab.MATCHED) matchedSort else exploreSort
            val setSort: (JobsSort) -> Unit = { next ->
                if (tab == JobsTab.MATCHED) matchedSort = next else exploreSort = next
            }
            val pageItems = if (tab == JobsTab.MATCHED) matchedPageItems else exploreVisible
            val totalCount = if (tab == JobsTab.MATCHED) matchedVisible.size else exploreTotalCount
            val currentPage = if (tab == JobsTab.MATCHED) safeMatchedPage else state.currentPage
            val totalPages = if (tab == JobsTab.MATCHED) matchedTotalPages else exploreTotalPages
            val showPagination = if (tab == JobsTab.MATCHED) {
                totalCount > EXPLORE_PAGE_SIZE
            } else {
                totalCount > EXPLORE_PAGE_SIZE || state.hasMoreJobs || state.currentPage > 1
            }
            val onPageChange: (Int) -> Unit = { target ->
                if (tab == JobsTab.MATCHED) {
                    matchedPage = target.coerceIn(1, matchedTotalPages)
                } else {
                    vm.loadPage(target)
                }
            }
            val listState = listStates.getOrPut("hub_${tab.name}") { LazyListState() }
            LaunchedEffect(tab, currentPage) {
                listState.scrollToItem(0)
            }
            val chips = if (tab == JobsTab.MATCHED) {
                listOf(
                    QuickChipSpec("90%+ Match", filter.minMatch >= 90) {
                        setFilter(filter.copy(minMatch = if (filter.minMatch >= 90) 0 else 90))
                    },
                    QuickChipSpec("Unreviewed", filter.unreviewedOnly) {
                        setFilter(filter.copy(unreviewedOnly = !filter.unreviewedOnly))
                    },
                    QuickChipSpec("Remote", filter.remoteOnly) {
                        setFilter(filter.copy(remoteOnly = !filter.remoteOnly))
                    },
                    QuickChipSpec("Past 24h", filter.past24h) {
                        setFilter(filter.copy(past24h = !filter.past24h))
                    },
                    QuickChipSpec("With Salary", filter.withSalaryOnly) {
                        setFilter(filter.copy(withSalaryOnly = !filter.withSalaryOnly))
                    },
                    QuickChipSpec("Filters +", filter.activeFilterCount > 0) {
                        filterDraft = filter
                        filtersTab = tab
                    },
                )
            } else {
                listOf(
                    QuickChipSpec("Remote", filter.remoteOnly) {
                        setFilter(filter.copy(remoteOnly = !filter.remoteOnly))
                    },
                    QuickChipSpec("Past 24h", filter.past24h) {
                        setFilter(filter.copy(past24h = !filter.past24h))
                    },
                    QuickChipSpec("Full-time", filter.fullTimeOnly) {
                        setFilter(filter.copy(fullTimeOnly = !filter.fullTimeOnly))
                    },
                    QuickChipSpec("Direct Apply", filter.directApplyOnly) {
                        setFilter(filter.copy(directApplyOnly = !filter.directApplyOnly))
                    },
                    QuickChipSpec("Filters +", filter.activeFilterCount > 0) {
                        filterDraft = filter
                        filtersTab = tab
                    },
                )
            }

            val isLoadingTab = if (tab == JobsTab.MATCHED) {
                state.discoveryInFlight || state.startup.isBootstrapping
            } else {
                state.exploreInFlight || state.startup.isBootstrapping
            }
            Column(Modifier.fillMaxSize()) {
                JobsTopProgressBar(isLoading = isLoadingTab)
                val locationLabel = when {
                    state.selectedCities.isNotEmpty() -> state.selectedCities.first()
                    state.selectedCountries.size == 1 -> state.selectedCountries.first()
                    state.includeGlobalRemote -> "Remote"
                    else -> "All"
                }
                SearchAndFilterBar(
                    query = filter.query,
                    placeholder = if (tab == JobsTab.MATCHED) {
                        "Search matched jobs..."
                    } else {
                        "Search role, company, or skill..."
                    },
                    activeFilters = filter.activeFilterCount,
                    onQueryChange = { setFilter(filter.copy(query = it)) },
                    locationLabel = locationLabel,
                    onLocationClick = { showLocationSheet = true },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Column(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QuickChipRow(chips = chips)
                    ResultsMetaRow(
                        count = totalCount,
                        sort = sort,
                        onSortChange = setSort,
                    )
                    if (
                        tab == JobsTab.MATCHED &&
                        isLoadingTab &&
                        state.startup.matchTotal > 0 &&
                        state.startup.matchProcessed < state.startup.matchTotal
                    ) {
                        Text(
                            "Matching ${state.startup.matchProcessed} / ${state.startup.matchTotal} jobs…",
                            style = MaterialTheme.typography.labelSmall,
                            color = p.secondaryText,
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                    }
                }
                if (isLoadingTab && pageItems.isEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().weight(1f).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        JobsRadarStatusRow(
                            isMatchedTab = tab == JobsTab.MATCHED,
                            locationLabel = locationLabel,
                        )
                        JobsSkeletonFeed(cardCount = 4)
                    }
                } else if (pageItems.isEmpty()) {
                    val exploreError = if (tab == JobsTab.EXPLORE) state.exploreError else null
                    val empty = jobsEmptyCopy(
                        tab = tab,
                        hasProfile = state.profile != null,
                        hasError = exploreError != null,
                        activeFilterCount = filter.activeFilterCount,
                        locationFiltered = state.selectedCountries.isNotEmpty() ||
                            state.selectedCities.isNotEmpty() ||
                            state.includeGlobalRemote,
                    )
                    Column(
                        Modifier.fillMaxWidth().weight(1f).padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            empty.title,
                            style = MaterialTheme.typography.headlineSmall,
                            color = p.primaryText,
                        )
                        val body = exploreError ?: empty.message
                        if (body != null) {
                            Text(
                                body,
                                style = MaterialTheme.typography.bodyMedium,
                                color = p.secondaryText,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        if (empty.action != null && empty.actionLabel != null) {
                            val onEmptyAction: () -> Unit = when (empty.action) {
                                EmptyAction.RETRY -> { { vm.refreshLiveFeed() } }
                                EmptyAction.CLEAR_FILTERS -> {
                                    {
                                        setFilter(filter.reset())
                                        applySharedLocation(emptyList(), emptyList(), false)
                                    }
                                }
                                EmptyAction.CLEAR_LOCATION -> {
                                    { applySharedLocation(emptyList(), emptyList(), false) }
                                }
                                EmptyAction.OPEN_EXPLORE -> {
                                    { scope.launch { pagerState.animateScrollToPage(1) } }
                                }
                            }
                            TextButton(onClick = onEmptyAction) {
                                Text(empty.actionLabel)
                            }
                        }
                        if (showPagination) {
                            PaginationBar(
                                currentPage = currentPage,
                                totalPages = totalPages,
                                inFlight = tab == JobsTab.EXPLORE && state.exploreInFlight,
                                onPrev = { onPageChange(currentPage - 1) },
                                onNext = { onPageChange(currentPage + 1) },
                            )
                        }
                    }
                } else {
                    Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(
                                start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(pageItems, key = { it.listing.id }, contentType = { "job_card" }) { ranked ->
                                JobsHubCard(
                                    ranked = ranked,
                                    saved = ranked.listing.id in state.saved,
                                    onOpen = { vm.openJob(ranked.listing.id) },
                                    onTailor = { vm.openJob(ranked.listing.id) },
                                )
                            }
                            if (showPagination) {
                                item(key = "pager_${tab.name}") {
                                    PaginationBar(
                                        currentPage = currentPage,
                                        totalPages = totalPages,
                                        inFlight = tab == JobsTab.EXPLORE && state.exploreInFlight,
                                        onPrev = { onPageChange(currentPage - 1) },
                                        onNext = { onPageChange(currentPage + 1) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showLocationSheet) {
        LocationPickerBottomSheet(
            selectedCode = state.selectedCountries.firstOrNull().orEmpty(),
            includeGlobalRemote = state.includeGlobalRemote,
            onDismiss = { showLocationSheet = false },
            onLocationSelected = { code, city, globalRemote ->
                applySharedLocation(
                    if (code.isBlank()) emptyList() else listOf(code),
                    if (city.isBlank()) emptyList() else listOf(city),
                    globalRemote,
                )
            },
        )
    }

    val openTab = filtersTab
    if (openTab != null) {
        val previewCount = if (openTab == JobsTab.MATCHED) {
            filterJobs(
                feed = state.feed,
                tab = JobsTab.MATCHED,
                filter = filterDraft,
                targetTitles = state.activePersona.targetTitles,
                reviewedIds = reviewedIds,
                strictEligibility = state.strictEligibility,
                sort = matchedSort,
            ).size
        } else {
            filterJobs(
                feed = state.exploreFeed,
                tab = JobsTab.EXPLORE,
                filter = filterDraft,
                targetTitles = state.activePersona.targetTitles,
                reviewedIds = reviewedIds,
                strictEligibility = state.strictEligibility,
                sort = exploreSort,
            ).size
        }
        AllFiltersBottomSheet(
            draft = filterDraft,
            previewCount = previewCount,
            showMatchControls = openTab == JobsTab.MATCHED,
            onChange = { filterDraft = it },
            onDismiss = { filtersTab = null },
            onReset = {
                val cleared = filterDraft.reset()
                if (openTab == JobsTab.MATCHED) matchedFilter = cleared else exploreFilter = cleared
                applySharedLocation(emptyList(), emptyList(), false)
                filtersTab = null
            },
            onApply = {
                if (openTab == JobsTab.MATCHED) matchedFilter = filterDraft else exploreFilter = filterDraft
                applySharedLocation(
                    filterDraft.selectedCountries,
                    filterDraft.selectedCities,
                    filterDraft.includeGlobalRemote,
                )
                filtersTab = null
            },
        )
    }
}

@Composable
private fun PagerPillBar(
    pagerState: androidx.compose.foundation.pager.PagerState,
    scope: CoroutineScope,
) {
    val selectedTab by remember { derivedStateOf { pagerState.targetPage } }
    SegmentedPillTabBar(
        selected = if (selectedTab == 0) JobsTab.MATCHED else JobsTab.EXPLORE,
        onSelect = { tab -> scope.launch { pagerState.animateScrollToPage(tab.ordinal) } },
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
private fun PaginationBar(
    currentPage: Int,
    totalPages: Int,
    inFlight: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    val p = ApplyAllTheme.palette
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onPrev, enabled = currentPage > 1 && !inFlight) {
            Text("Prev")
        }
        Text(
            "Page $currentPage of $totalPages",
            style = MaterialTheme.typography.labelSmall,
            color = p.secondaryText,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        TextButton(onClick = onNext, enabled = currentPage < totalPages && !inFlight) {
            Text("Next")
        }
    }
}
