package com.jobradar.app.ui.feed

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import com.jobradar.app.FeedMode
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.DemoData
import com.jobradar.app.data.FeedFilter
import com.jobradar.app.data.RankedListing
import com.jobradar.app.ui.theme.LocalRadarColors
import kotlin.math.roundToInt

@Composable
fun RadarFeedScreen(
    state: RadarUiState,
    vm: RadarViewModel,
    modifier: Modifier = Modifier,
    listStates: MutableMap<String, LazyListState> = remember { mutableStateMapOf() },
) {
    val persona = state.activePersona
    val listState = listStates.getOrPut(persona.id) { LazyListState() }
    val extras = LocalRadarColors.current

    androidx.activity.compose.BackHandler(enabled = state.mode == FeedMode.FOCUS_DECK) { vm.setMode(FeedMode.COMPACT_LIST) }

    Column(modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Radar", style = MaterialTheme.typography.displayMedium)
                Text(
                    "${state.feed.size} ranked · ${persona.name}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { vm.openSettings() }) {
                Icon(Icons.Filled.Settings, contentDescription = "Profile & settings")
            }
        }

        LazyRow(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.personas, key = { it.id }) { item ->
                FilterChip(
                    selected = item.id == state.activePersonaId,
                    onClick = { vm.selectPersona(item.id) },
                    label = { Text(item.name) },
                )
            }
        }

        OutlinedTextField(
            value = state.search,
            onValueChange = vm::setSearch,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
            label = { Text("Search title or employer") },
            singleLine = true,
        )

        // Cold-start recovery (Tier 3): paste a job URL when feed is empty.
        if (state.feed.isEmpty()) {
            var pastedUrl by remember { mutableStateOf("") }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = pastedUrl,
                    onValueChange = { pastedUrl = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("Paste a job URL (Tier 3)") },
                    singleLine = true,
                )
                TextButton(onClick = { if (pastedUrl.isNotBlank()) { vm.addPastedJobUrl(pastedUrl); pastedUrl = "" } }) { Text("Add") }
            }
            Text(
                "Cold-start: broaden radius/adjacent roles, or paste a job URL to start tracking.",
                style = MaterialTheme.typography.labelSmall,
                color = extras.muted,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
            )
        }

        LazyRow(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(FeedFilter.entries.toList(), key = { it.name }) { filter ->
                FilterChip(
                    selected = filter == state.filter,
                    onClick = { vm.setFilter(filter) },
                    label = { Text(filter.label) },
                )
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                SegmentedButton(
                    selected = state.mode == FeedMode.COMPACT_LIST,
                    onClick = { vm.setMode(FeedMode.COMPACT_LIST) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                ) { Text("List") }
                SegmentedButton(
                    selected = state.mode == FeedMode.FOCUS_DECK,
                    onClick = { vm.setMode(FeedMode.FOCUS_DECK) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                ) { Text("Focus deck") }
            }
        }

        if (!state.plausibleOptIn) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Plausible listings hidden by the trust gate.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.setPlausibleOptIn(true) }) { Text("Show opt-in") }
            }
        }

        Text(
            DemoData.DEMO_NOTICE,
            style = MaterialTheme.typography.labelSmall,
            color = extras.muted,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
        )

        Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) {
            when {
                state.feed.isEmpty() -> EmptyFeed(
                    message = if (state.profile == null) "Confirm your Master Profile first."
                    else "No listings match this persona and filter.",
                )

                state.mode == FeedMode.COMPACT_LIST -> LazyColumn(
                    state = listState,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(state.feed, key = { it.listing.id }) { ranked ->
                        JobCard(
                            ranked = ranked,
                            saved = ranked.listing.id in state.saved,
                            reported = ranked.listing.id in state.reported,
                            applied = ranked.listing.id in state.applied,
                            onOpen = { vm.openJob(ranked.listing.id) },
                            onSave = { vm.toggleSave(ranked.listing.id) },
                            onDismiss = { vm.requestDismiss(ranked.listing.id) },
                            draft = state.drafts[ranked.listing.id],
                            onReviewDraft = { vm.reviewDraft(ranked.listing.id) },
                        )
                    }
                }

                else -> FocusDeck(
                    ranked = state.feed[state.focusIndex % state.feed.size],
                    saved = state.feed[state.focusIndex % state.feed.size].listing.id in state.saved,
                    reported = state.feed[state.focusIndex % state.feed.size].listing.id in state.reported,
                    applied = state.feed[state.focusIndex % state.feed.size].listing.id in state.applied,
                    onOpen = { vm.openJob(state.feed[state.focusIndex % state.feed.size].listing.id) },
                    onSave = { vm.toggleSave(state.feed[state.focusIndex % state.feed.size].listing.id) },
                    onDismiss = { vm.requestDismiss(state.feed[state.focusIndex % state.feed.size].listing.id) },
                    onSkip = { vm.focusNext() },
                    draft = state.drafts[state.feed[state.focusIndex % state.feed.size].listing.id],
                    onReviewDraft = {
                        vm.reviewDraft(state.feed[state.focusIndex % state.feed.size].listing.id)
                    },
                )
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
