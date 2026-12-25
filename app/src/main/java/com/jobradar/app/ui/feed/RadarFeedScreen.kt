package com.jobradar.app.ui.feed

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.LocationManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.jobradar.app.FeedMode
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.FeedFilter
import com.jobradar.app.data.JobBrowseMode
import com.jobradar.app.data.RadarTab
import com.jobradar.app.data.RankedListing
import com.jobradar.app.data.seniorityLabel
import com.jobradar.app.ui.theme.ApplyAllTheme
import com.jobradar.app.ui.components.EligibilityBadge
import com.jobradar.app.ui.components.SponsorshipBadge
import com.jobradar.app.ui.components.SponsorLicenceBadge
import com.jobradar.app.ui.components.RemoteScopeBadge
import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.contracts.RemoteScope
import com.jobradar.core.contracts.SponsorLicence
import com.jobradar.core.contracts.SponsorshipState
import com.jobradar.core.match.SkillLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * True when the listing shares a skill or a target-role word with the profile.
 * Used by the Matched tab so unrelated roles stay under Explore.
 */
private fun hasRoleTie(ranked: RankedListing, targetTitles: List<String>): Boolean {
    if (ranked.skillHits.isNotEmpty() || ranked.fit.matches.any { it.link != SkillLink.NONE }) {
        return true
    }
    val titleLower = ranked.listing.title.lowercase()
    val stopWords = setOf("senior", "junior", "lead", "global", "manager", "associate", "remote", "usa", "pakistan")
    val roleWords = targetTitles
        .flatMap { it.lowercase().split(Regex("""[^a-z0-9]+""")) }
        .filter { it.length >= 4 && it !in stopWords }
        .toSet()
    return roleWords.any { titleLower.contains(it) }
}

/** `Posted Dec 7 (2d ago)` from an ISO-8601 instant. */
private fun postedLine(iso: String?, hoursAgo: Double): String {
    val instant = parseInstant(iso)
    return if (instant == null) {
        // postedLabel already starts with "posted", so only its first letter changes.
        postedLabel(hoursAgo).replaceFirstChar { it.uppercase() }
    } else {
        val date = DateTimeFormatter.ofPattern("MMM d", Locale.US).withZone(ZoneOffset.UTC).format(instant)
        "Posted $date (${agoLabel(instant)})"
    }
}

/** `Closes Dec 28 (19d left)` or `Closing: Not listed`. */
private fun closingLine(iso: String?): String {
    val instant = parseInstant(iso) ?: return "Closing: Not listed"
    val date = DateTimeFormatter.ofPattern("MMM d", Locale.US).withZone(ZoneOffset.UTC).format(instant)
    val days = Duration.between(Instant.now(), instant).toDays()
    return when {
        days < 0 -> "Closed $date"
        days == 0L -> "Closes $date (today)"
        else -> "Closes $date (${days}d left)"
    }
}

private fun parseInstant(value: String?): Instant? {
    val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching { Instant.parse(text) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
}

private fun agoLabel(instant: Instant): String {
    val days = Duration.between(instant, Instant.now()).toDays().coerceAtLeast(0)
    return if (days < 1) "today" else "${days}d ago"
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RadarFeedScreen(
    state: RadarUiState,
    vm: RadarViewModel,
    modifier: Modifier = Modifier,
    listStates: MutableMap<String, LazyListState> = remember { mutableStateMapOf() },
) {
    val persona = state.activePersona
    val listState = listStates.getOrPut(persona.id) { LazyListState() }
    val extras = ApplyAllTheme.extras
    val p = ApplyAllTheme.palette
    val filtersSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val locationSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    androidx.activity.compose.BackHandler(enabled = state.mode == FeedMode.FOCUS_DECK) {
        vm.setMode(FeedMode.COMPACT_LIST)
    }

    var query by remember { mutableStateOf(state.search) }
    LaunchedEffect(state.search) { query = state.search }
    var showFilters by remember { mutableStateOf(false) }
    var showLocation by remember { mutableStateOf(false) }
    // Draft filter values: applied to the ViewModel only on Apply.
    var workModes by remember { mutableStateOf(state.workModeFilter) }
    var employmentTypes by remember { mutableStateOf(state.employmentTypeFilter) }
    var remoteScopes by remember { mutableStateOf(state.remoteScopeFilter) }
    var seniorities by remember { mutableStateOf(state.seniorityFilter) }
    var postedWithinDaysDraft by remember { mutableStateOf(state.postedWithinDays) }
    var minMatch by remember { mutableStateOf(state.minMatchPercent) }
    var closingSoonDraft by remember { mutableStateOf(state.closingSoonOnly) }
    var customCity by remember { mutableStateOf("") }
    var countryQuery by remember { mutableStateOf("") }
    var cityQuery by remember { mutableStateOf("") }

    LaunchedEffect(showFilters) {
        if (showFilters) {
            workModes = state.workModeFilter
            employmentTypes = state.employmentTypeFilter
            remoteScopes = state.remoteScopeFilter
            seniorities = state.seniorityFilter
            postedWithinDaysDraft = state.postedWithinDays
            minMatch = state.minMatchPercent
            closingSoonDraft = state.closingSoonOnly
        }
    }

    // Coarse location: only asked while the country is still unknown, and only
    // fills fields the CV/persona did not already provide.
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun detectCoarseLocation() {
        scope.launch {
            val resolved = withContext(Dispatchers.IO) {
                runCatching {
                    val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                    val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
                    val loc = providers
                        .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
                        .firstOrNull()
                    if (loc == null) return@runCatching null
                    @Suppress("DEPRECATION")
                    val address = Geocoder(context, Locale.getDefault())
                        .getFromLocation(loc.latitude, loc.longitude, 1)
                        ?.firstOrNull()
                    if (address == null) null
                    else address.countryCode.orEmpty() to (address.locality ?: address.subAdminArea).orEmpty()
                }.getOrNull()
            }
            resolved?.let { (cc, city) -> vm.applyDetectedLocation(cc, city) }
        }
    }
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> if (granted) detectCoarseLocation() }
    LaunchedEffect(Unit) {
        if (state.selectedCountry.isBlank()) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) detectCoarseLocation() else locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }

    val activeFilters = state.workModeFilter.size + state.employmentTypeFilter.size +
        state.remoteScopeFilter.size + state.seniorityFilter.size +
        (if (state.postedWithinDays > 0) 1 else 0) +
        (if (state.minMatchPercent > 0) 1 else 0) +
        (if (state.closingSoonOnly) 1 else 0)
    val isUrl = query.trim().startsWith("http://") || query.trim().startsWith("https://")
    val allJobs = state.allJobsMode || state.jobBrowseMode == JobBrowseMode.ALL_JOBS

    Column(modifier.fillMaxSize()) {
        JobsTopProgressBar(isLoading = state.discoveryInFlight || state.startup.isBootstrapping)
        // Edge-to-edge window: the header sits below the system status bar.
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 20.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Jobs", style = MaterialTheme.typography.displayMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { vm.openTab(RadarTab.INTEL) }) {
                Icon(Icons.Filled.Info, contentDescription = "Tools & intel")
            }
            IconButton(onClick = { vm.refreshLiveFeed() }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh jobs")
            }
            IconButton(onClick = { vm.openSettings() }) {
                Icon(Icons.Filled.Settings, contentDescription = "Profile & settings")
            }
        }

        // Search + integrated filter control.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    if (!(it.trim().startsWith("http://") || it.trim().startsWith("https://"))) {
                        vm.setSearch(it)
                    }
                },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Search role, skill, or paste job URL") },
                singleLine = true,
                shape = RoundedCornerShape(999.dp),
                trailingIcon = {
                    Box {
                        IconButton(onClick = { showFilters = true }) {
                            Icon(Icons.Filled.Settings, contentDescription = "Filters")
                        }
                        if (activeFilters > 0) {
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .size(16.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(ApplyAllTheme.palette.accentPill),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    activeFilters.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ApplyAllTheme.palette.onAccentPill,
                                )
                            }
                        }
                    }
                },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    imeAction = ImeAction.Search,
                    keyboardType = KeyboardType.Text,
                ),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                    onSearch = { vm.submitSearch() },
                ),
            )
            if (isUrl) {
                Button(
                    onClick = {
                        if (query.isNotBlank()) {
                            vm.addPastedJobUrl(query)
                            query = ""
                            vm.setSearch("")
                        }
                    },
                    modifier = Modifier.padding(start = 8.dp),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = ApplyAllTheme.palette.accentPill,
                        contentColor = ApplyAllTheme.palette.onAccentPill,
                    ),
                ) { Text("Add") }
            }
        }

        // Two-part control strip: Matched | Explore + location capsule.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                SegmentedButton(
                    selected = !allJobs,
                    onClick = { vm.setAllJobsMode(false) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                ) { Text("Matched") }
                SegmentedButton(
                    selected = allJobs,
                    onClick = { vm.setAllJobsMode(true) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                ) { Text("Explore") }
            }
            Surface(
                color = p.surfaceInput,
                contentColor = p.accentPill,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.clickable { showLocation = true },
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val isRemote = "remote" in state.workModeFilter
                    val place = when {
                        state.selectedCity.isNotBlank() && state.selectedCountry.isNotBlank() && isRemote ->
                            "Remote · ${state.selectedCity}, ${state.selectedCountry}"
                        state.selectedCity.isNotBlank() && state.selectedCountry.isNotBlank() ->
                            "${state.selectedCity}, ${state.selectedCountry}"
                        state.selectedCountry.isNotBlank() && isRemote -> "Remote · ${state.selectedCountry}"
                        state.selectedCountry.isNotBlank() -> state.selectedCountry
                        isRemote -> "Remote"
                        else -> "Worldwide"
                    }
                    Text(
                        "$place ▾",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        Icons.Filled.ArrowDropDown,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        if (state.feedFetchedAt > 0L) {
            val ageMinutes = ((System.currentTimeMillis() - state.feedFetchedAt) / 60_000L).coerceAtLeast(0L)
            val ageLabel = when {
                ageMinutes < 1L -> "Feed updated just now"
                ageMinutes < 60L -> "Feed updated $ageMinutes min ago"
                ageMinutes < 24L * 60L -> "Feed updated ${ageMinutes / 60L} h ago"
                else -> "Feed updated ${ageMinutes / (24L * 60L)} d ago · may be out of date"
            }
            Text(
                ageLabel,
                style = MaterialTheme.typography.labelSmall,
                color = if (ageMinutes >= 6L * 60L) extras.danger else extras.muted,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
            )
        }
        if (!state.plausibleOptIn) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Plausible listings hidden by the trust gate.",
                    style = MaterialTheme.typography.labelSmall,
                    color = extras.muted,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.setPlausibleOptIn(true) }) { Text("Show opt-in") }
            }
        }

        val visibleFeed = state.feed.filter { ranked ->
            val mode = ranked.listing.workMode.trim().lowercase()
            // Matched keeps only roles with a skill or target-title tie.
            // Roles with no overlap stay under Explore.
            (allJobs || hasRoleTie(ranked, state.activePersona.targetTitles)) &&
                (state.workModeFilter.isEmpty() || mode in state.workModeFilter || mode == "unknown") &&
                (
                    state.employmentTypeFilter.isEmpty() ||
                        state.employmentTypeFilter.any { it.equals(ranked.listing.employmentType, ignoreCase = true) }
                    ) &&
                ranked.percent >= state.minMatchPercent
        }

        Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) {
            when {
                visibleFeed.isEmpty() -> if (state.startup.isBootstrapping || state.discoveryInFlight) {
                    EmptyFeed(message = "Loading jobs…")
                } else {
                    EmptyFeed(
                        message = if (state.profile == null) "Confirm your Master Profile first."
                        else "No listings match this persona and filter.",
                    )
                }

                state.mode == FeedMode.COMPACT_LIST -> {
                    LaunchedEffect(listState, visibleFeed.size, state.hasMoreJobs) {
                        androidx.compose.runtime.snapshotFlow {
                            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                        }.collect { last ->
                            if (state.hasMoreJobs && last >= visibleFeed.size - 3) vm.loadNextPage()
                        }
                    }
                    LazyColumn(
                        state = listState,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(visibleFeed, key = { it.listing.id }) { ranked ->
                            CompactJobCard(
                                ranked = ranked,
                                saved = ranked.listing.id in state.saved,
                                onOpen = { vm.openJob(ranked.listing.id) },
                                onTailor = { vm.openJob(ranked.listing.id) },
                            )
                        }
                        if (state.hasMoreJobs) {
                            item {
                                TextButton(
                                    onClick = { vm.loadNextPage() },
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("Load more jobs") }
                            }
                        }
                    }
                }

                else -> {
                    val focused = visibleFeed[state.focusIndex % visibleFeed.size]
                    FocusDeck(
                        ranked = focused,
                        saved = focused.listing.id in state.saved,
                        reported = focused.listing.id in state.reported,
                        applied = focused.listing.id in state.applied,
                        onOpen = { vm.openJob(focused.listing.id) },
                        onSave = { vm.toggleSave(focused.listing.id) },
                        onDismiss = { vm.requestDismiss(focused.listing.id) },
                        onSkip = { vm.focusNext() },
                        draft = state.drafts[focused.listing.id],
                        onReviewDraft = { vm.reviewDraft(focused.listing.id) },
                    )
                }
            }
        }
    }

    if (showFilters) {
        ModalBottomSheet(onDismissRequest = { showFilters = false }, sheetState = filtersSheetState) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Filters", style = MaterialTheme.typography.titleLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = state.strictEligibility,
                        onClick = { vm.setStrictEligibility(!state.strictEligibility) },
                        label = { Text("Strict eligibility") },
                    )
                }
                Text("Work mode", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = workModes.isEmpty(),
                        onClick = { workModes = emptySet() },
                        label = { Text("Any") },
                    )
                    listOf(
                        "remote" to "Remote",
                        "hybrid" to "Hybrid",
                        "onsite" to "Onsite",
                    ).forEach { (value, label) ->
                        FilterChip(
                            selected = value in workModes,
                            onClick = {
                                workModes = if (value in workModes) workModes - value else workModes + value
                            },
                            label = { Text(label) },
                        )
                    }
                }
                Text("Employment type", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = employmentTypes.isEmpty(),
                        onClick = { employmentTypes = emptySet() },
                        label = { Text("Any") },
                    )
                    listOf("Full-time", "Part-time", "Contract", "Fractional", "Internship").forEach { value ->
                        FilterChip(
                            selected = value in employmentTypes,
                            onClick = {
                                employmentTypes =
                                    if (value in employmentTypes) employmentTypes - value else employmentTypes + value
                            },
                            label = { Text(value) },
                        )
                    }
                }
                Text("Remote scope", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = remoteScopes.isEmpty(),
                        onClick = { remoteScopes = emptySet() },
                        label = { Text("Any") },
                    )
                    listOf("WORLDWIDE", "REGION", "COUNTRY", "UNCLEAR").forEach { value ->
                        FilterChip(
                            selected = value in remoteScopes,
                            onClick = {
                                remoteScopes = if (value in remoteScopes) remoteScopes - value else remoteScopes + value
                            },
                            label = { Text(value.lowercase().replaceFirstChar { it.uppercase() }) },
                        )
                    }
                }
                Text("Seniority", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = seniorities.isEmpty(),
                        onClick = { seniorities = emptySet() },
                        label = { Text("Any") },
                    )
                    listOf("Intern", "Graduate", "Junior", "Mid", "Senior", "Staff", "Lead", "Principal", "Head", "Director", "Chief", "VP", "Unspecified").forEach { value ->
                        FilterChip(
                            selected = value in seniorities,
                            onClick = {
                                seniorities = if (value in seniorities) seniorities - value else seniorities + value
                            },
                            label = { Text(value) },
                        )
                    }
                }
                Text("Posted", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "Any", 1 to "24h", 7 to "7d", 30 to "30d").forEach { (days, label) ->
                        FilterChip(
                            selected = postedWithinDaysDraft == days,
                            onClick = { postedWithinDaysDraft = days },
                            label = { Text(label) },
                        )
                    }
                }
                Text(
                    if (minMatch == 0) "Minimum match · Any" else "Minimum match · $minMatch%+",
                    style = MaterialTheme.typography.titleSmall,
                )
                Slider(
                    value = minMatch.toFloat(),
                    onValueChange = { raw -> minMatch = ((raw / 5f).roundToInt() * 5).coerceIn(0, 90) },
                    valueRange = 0f..90f,
                    steps = 17,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Closing soon", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Only roles that close in the next 21 days.",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.muted,
                        )
                    }
                    Switch(
                        checked = closingSoonDraft,
                        onCheckedChange = { closingSoonDraft = it },
                    )
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = {
                        workModes = emptySet()
                        employmentTypes = emptySet()
                        remoteScopes = emptySet()
                        seniorities = emptySet()
                        postedWithinDaysDraft = 0
                        minMatch = 0
                        closingSoonDraft = false
                        vm.resetFilters()
                        showFilters = false
                    }) { Text("Reset") }
                    Button(onClick = {
                        vm.applyFilters(workModes, employmentTypes, minMatch, closingSoonDraft, remoteScopes, seniorities, postedWithinDaysDraft)
                        showFilters = false
                    }) { Text("Apply") }
                }
            }
        }
    }

    if (showLocation) {
        ModalBottomSheet(onDismissRequest = { showLocation = false }, sheetState = locationSheetState) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Location", style = MaterialTheme.typography.titleLarge)
                LaunchedEffect(showLocation) {
                    if (showLocation && state.geoCountries.isEmpty()) {
                        vm.loadGeoCountries("")
                    }
                }
                LaunchedEffect(showLocation, state.selectedCountry, cityQuery) {
                    if (showLocation && state.selectedCountry.isNotBlank()) {
                        kotlinx.coroutines.delay(250L)
                        vm.loadGeoCities(state.selectedCountry, cityQuery)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.selectedCountry.isBlank() && state.selectedCity.isBlank() && "remote" !in state.workModeFilter,
                        onClick = {
                            vm.clearLocationFilter()
                            showLocation = false
                        },
                        label = { Text("Worldwide") },
                    )
                    FilterChip(
                        selected = "remote" in state.workModeFilter,
                        onClick = {
                            vm.setRemoteOnly("remote" !in state.workModeFilter)
                            showLocation = false
                        },
                        label = { Text("Remote") },
                    )
                }
                Text("Country", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = countryQuery,
                    onValueChange = { countryQuery = it },
                    label = { Text("Search country") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.geoLoading) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Loading locations…", style = MaterialTheme.typography.labelSmall, color = extras.muted)
                    }
                } else if (state.geoCountries.isEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Country list is empty.",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.muted,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { vm.loadGeoCountries(countryQuery) }) { Text("Retry") }
                    }
                }
                val visibleCountries = state.geoCountries.filter { country ->
                    countryQuery.isBlank() ||
                        country.name.contains(countryQuery.trim(), ignoreCase = true) ||
                        country.code.contains(countryQuery.trim(), ignoreCase = true)
                }
                visibleCountries.forEach { country ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                vm.setLocationFilter(country.code, "")
                                cityQuery = ""
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            country.name,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(country.code, style = MaterialTheme.typography.labelSmall, color = extras.muted)
                    }
                }
                if (state.selectedCountry.isNotBlank()) {
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Cities in ${state.selectedCountry}",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            vm.setLocationFilter(state.selectedCountry, "")
                            showLocation = false
                        }) { Text("Apply country only") }
                        if (state.selectedCity.isNotBlank()) {
                            TextButton(onClick = {
                                vm.setLocationFilter(state.selectedCountry, "")
                            }) { Text("Clear city") }
                        }
                    }
                    OutlinedTextField(
                        value = cityQuery,
                        onValueChange = { cityQuery = it },
                        label = { Text("Search city") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val visibleCities = state.geoCities.filter { city ->
                        cityQuery.isBlank() || city.name.contains(cityQuery.trim(), ignoreCase = true)
                    }
                    if (!state.geoLoading && state.geoCities.isEmpty()) {
                        Text(
                            "No cities listed for this country.",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.muted,
                        )
                    }
                    visibleCities.forEach { city ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    vm.setLocationFilter(state.selectedCountry, city.name)
                                    showLocation = false
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(city.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            customCity,
                            { customCity = it },
                            label = { Text("Use custom city") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                if (customCity.isNotBlank()) {
                                    vm.setLocationFilter(state.selectedCountry, customCity.trim())
                                    customCity = ""
                                    showLocation = false
                                }
                            },
                            enabled = customCity.isNotBlank(),
                        ) { Text("Use") }
                    }
                }
            }
        }
    }
}

/** Compact card: about 160dp tall, three fit on a standard phone screen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactJobCard(
    ranked: RankedListing,
    saved: Boolean,
    onOpen: () -> Unit,
    onTailor: () -> Unit,
) {
    val listing = ranked.listing
    val extras = ApplyAllTheme.extras
    val p = ApplyAllTheme.palette
    val monogram = listing.employer.trim().firstOrNull()?.uppercase() ?: "?"
    Surface(
        color = p.surfaceCard,
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, p.border),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(p.surfaceTrack),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(monogram, style = MaterialTheme.typography.labelLarge, color = p.accentPill)
                }
                Text(
                    listing.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier
                        .background(p.matchBadgeBg, RoundedCornerShape(999.dp))
                        .border(1.dp, p.matchBadgeBorder, RoundedCornerShape(999.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        ranked.fit.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = p.matchBadgeText,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Text(
                "${listing.employer} · ${listing.location} · ${if (listing.remote) "Remote" else listing.employmentType}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // Gates are shown, not hidden, and the reason comes from the
            // publisher's stated facts.
            blockedBadgeText(ranked)?.let { reason ->
                BlockedPill(badge = reason, modifier = Modifier.fillMaxWidth())
            }
            // Eligibility and sponsorship are always shown, so an unclear or
            // unstated state is visible instead of silently looking eligible.
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                EligibilityBadge(listing.eligibility)
                SponsorshipBadge(listing.sponsorship)
                if (listing.sponsorLicence != SponsorLicence.UNKNOWN) SponsorLicenceBadge(listing.sponsorLicence)
                if (listing.remoteScope != RemoteScope.UNCLEAR) {
                    RemoteScopeBadge(listing.remoteScope, region = listing.remoteRegion, countries = listing.remoteCountries)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    postedLine(listing.postedAt, listing.postedHoursAgo),
                    style = MaterialTheme.typography.labelSmall,
                    color = extras.muted,
                )
                Text(
                    closingLine(listing.closingAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = extras.muted,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listing.skills.take(3).forEach { skill ->
                        Box(
                            Modifier
                                .background(p.chipSelectedBg, RoundedCornerShape(999.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(skill, style = MaterialTheme.typography.labelSmall, color = p.chipSelectedText, maxLines = 1)
                        }
                    }
                }
                Text(listing.sourceLabel, style = MaterialTheme.typography.labelSmall, color = extras.muted, maxLines = 1)
                TextButton(onClick = onTailor) { Text("Tailor CV →") }
            }
        }
    }
}

@Composable
private fun EmptyFeed(message: String) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Nothing on the radar", style = MaterialTheme.typography.headlineSmall)
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun FocusDeck(
    ranked: RankedListing,
    saved: Boolean,
    reported: Boolean = false,
    applied: Boolean = false,
    onOpen: () -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    onSkip: () -> Unit,
    draft: com.jobradar.app.data.CvDraftInfo? = null,
    onReviewDraft: () -> Unit = {},
) {
    val density = LocalDensity.current
    val threshold = with(density) { 120.dp.toPx() }
    val scope = rememberCoroutineScope()
    val offsetX = remember(ranked.listing.id) { Animatable(0f) }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Swipe right to save, left to dismiss — or use the buttons.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(Modifier.fillMaxWidth()) {
            JobCard(
                ranked = ranked,
                saved = saved,
                reported = reported,
                applied = applied,
                onOpen = onOpen,
                onSave = onSave,
                onDismiss = onDismiss,
                draft = draft,
                onReviewDraft = onReviewDraft,
                modifier = Modifier
                    .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                    .pointerInput(ranked.listing.id) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                when {
                                    offsetX.value > threshold -> {
                                        onSave()
                                        scope.launch { offsetX.snapTo(0f) }
                                    }
                                    offsetX.value < -threshold -> {
                                        onDismiss()
                                        scope.launch { offsetX.snapTo(0f) }
                                    }
                                    else -> scope.launch { offsetX.animateTo(0f) }
                                }
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                scope.launch { offsetX.snapTo(offsetX.value + dragAmount) }
                            },
                        )
                    },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onSkip) { Text("Skip for now") }
            TextButton(onClick = onDismiss) { Text("Dismiss") }
            TextButton(onClick = onOpen) { Text("Deep dive") }
        }
        Text(
            "Focus deck · one card at a time",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
