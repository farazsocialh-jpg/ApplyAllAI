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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.RadarTab
import com.jobradar.app.ui.theme.ApplyAllTheme
import kotlinx.coroutines.delay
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

    var matchedFilter by remember { mutableStateOf(JobFilterState()) }
    var exploreFilter by remember { mutableStateOf(JobFilterState()) }
    var matchedSort by remember { mutableStateOf(JobsSort.BEST_MATCH) }
    var exploreSort by remember { mutableStateOf(JobsSort.BEST_MATCH) }
    var filtersTab by remember { mutableStateOf<JobsTab?>(null) }
    var filterDraft by remember { mutableStateOf(JobFilterState()) }

    val reviewedIds = remember(state.saved, state.dismissed, state.applied) {
        state.saved + state.dismissed.keys + state.applied
    }

    // Explore owns the server query so it can page all matching results.
    // Matched keeps its own query local and never sends it to the server.
    LaunchedEffect(pagerState.currentPage, exploreFilter.query) {
        val explore = pagerState.currentPage == 1
        val targetQuery = if (explore) exploreFilter.query.trim() else ""
        if (explore) delay(300L)
        if (state.search != targetQuery) vm.setSearch(targetQuery)
        if (state.allJobsMode != explore) vm.setAllJobsMode(explore)
    }

    val matchedVisible = filterJobs(
        feed = state.feed,
        tab = JobsTab.MATCHED,
        filter = matchedFilter,
        targetTitles = state.activePersona.targetTitles,
        reviewedIds = reviewedIds,
        strictEligibility = state.strictEligibility,
        sort = matchedSort,
    )
    val exploreVisible = filterJobs(
        feed = state.feed,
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
            IconButton(onClick = { vm.refreshLiveFeed() }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh jobs", tint = p.secondaryText)
            }
            IconButton(onClick = { vm.openSettings() }) {
                Icon(Icons.Filled.Settings, contentDescription = "Profile & settings", tint = p.secondaryText)
            }
        }

        SegmentedPillTabBar(
            selected = if (pagerState.currentPage == 0) JobsTab.MATCHED else JobsTab.EXPLORE,
            onSelect = { tab ->
                scope.launch { pagerState.animateScrollToPage(tab.ordinal) }
            },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        HorizontalPager(
            state = pagerState,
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
            val visible = if (tab == JobsTab.MATCHED) matchedVisible else exploreVisible
            val listState = listStates.getOrPut("hub_${tab.name}") { LazyListState() }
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

            Column(Modifier.fillMaxSize()) {
                SearchAndFilterBar(
                    query = filter.query,
                    placeholder = if (tab == JobsTab.MATCHED) {
                        "Search matched jobs..."
                    } else {
                        "Search role, company, or skill..."
                    },
                    activeFilters = filter.activeFilterCount,
                    onQueryChange = { setFilter(filter.copy(query = it)) },
                    onFilterClick = {
                        filterDraft = filter
                        filtersTab = tab
                    },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Column(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QuickChipRow(chips = chips)
                    ResultsMetaRow(
                        count = visible.size,
                        sort = sort,
                        onSortChange = setSort,
                    )
                }
                if (visible.isEmpty()) {
                    Column(
                        Modifier.fillMaxSize().padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("Nothing on the radar", style = MaterialTheme.typography.headlineSmall, color = p.primaryText)
                        Text(
                            if (state.profile == null) "Confirm your Master Profile first."
                            else "No listings match this filter.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = p.secondaryText,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                } else {
                    LaunchedEffect(listState, visible.size, state.hasMoreJobs) {
                        snapshotFlow {
                            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                        }.collect { last ->
                            if (tab == JobsTab.EXPLORE && state.hasMoreJobs && last >= visible.size - 3) {
                                vm.loadNextPage()
                            }
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(
                                start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(visible, key = { it.listing.id }) { ranked ->
                                JobsHubCard(
                                    ranked = ranked,
                                    saved = ranked.listing.id in state.saved,
                                    onOpen = { vm.openJob(ranked.listing.id) },
                                    onTailor = { vm.openJob(ranked.listing.id) },
                                )
                            }
                            if (state.hasMoreJobs && tab == JobsTab.EXPLORE) {
                                item {
                                    TextButton(
                                        onClick = { vm.loadNextPage() },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) { Text("Load more jobs") }
                                }
                            }
                        }
                    }
                }
            }
        }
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
                feed = state.feed,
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
                filtersTab = null
            },
            onApply = {
                if (openTab == JobsTab.MATCHED) matchedFilter = filterDraft else exploreFilter = filterDraft
                filtersTab = null
            },
        )
    }
}
