package com.jobradar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.Stage
import com.jobradar.app.ThemeChoice
import com.jobradar.app.data.RadarTab
import com.jobradar.app.FeedMode
import com.jobradar.app.ui.action.ActionHubScreen
import com.jobradar.app.ui.action.PrepSheet
import com.jobradar.app.ui.components.StartupLoadingScreen
import com.jobradar.app.ui.cvlab.CvLabScreen
import com.jobradar.app.ui.cvlab.EditMasterProfileSheet
import com.jobradar.app.ui.feed.JobsHubScreen
import com.jobradar.app.ui.job.JobDeepDiveScreen
import com.jobradar.app.ui.onboarding.OnboardingScreen
import com.jobradar.app.ui.settings.SettingsScreen
import com.jobradar.app.ui.sniper.SniperReviewSheet
import com.jobradar.app.ui.theme.ApplyAllTheme
import com.jobradar.app.ui.theme.ApplyAllAppTheme
import com.jobradar.app.ui.theme.MonoTextStyle

private val dismissReasons = listOf(
    "Role", "Salary", "Location", "Employer", "Seniority", "Work mode", "Industry", "Duplicate",
)

private val reportReasons = listOf(
    "Scam signal", "Expired / removed", "Incorrect employer", "Incorrect details", "Other",
)

private enum class RadarBackState { RADAR_ROOT, FOCUS_DECK, JOB_DETAIL, SNIPER_REVIEW, PREP_SHEET, SETTINGS, CV_LAB, WAR_ROOM, INTEL, ACTION, INSIDE_TRACK, STAR_DRAWER, DEEP_LINK }

@Composable
fun RadarApp(vm: RadarViewModel) {
    val state = vm.state
    val darkTheme = when (state.theme) {
        ThemeChoice.SYSTEM -> isSystemInDarkTheme()
        ThemeChoice.SWISS_LIGHT -> false
        ThemeChoice.OLED_DARK -> true
    }
    ApplyAllAppTheme(
        darkTheme = darkTheme,
        fontScale = state.fontScale,
    ) {
        val snackbarHostState = remember { SnackbarHostState() }
        val listStates = remember { mutableStateMapOf<String, androidx.compose.foundation.lazy.LazyListState>() }
        val undo = state.undoDismiss
        val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
        var lastBackAt by remember { mutableStateOf(0L) }
        var insideTrackOpen by remember { mutableStateOf(false) }
        var starDrawerOpen by remember { mutableStateOf(false) }

        LaunchedEffect(state.message) {
            val message = state.message ?: return@LaunchedEffect
            snackbarHostState.showSnackbar(message)
            vm.consumeMessage()
        }

        LaunchedEffect(undo) {
            val pending = undo ?: return@LaunchedEffect
            val result = snackbarHostState.showSnackbar(
                message = "Dismissed · ${pending.reason}",
                actionLabel = "Undo",
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) vm.undoDismiss() else vm.clearUndo()
        }

        val backState = when {
            state.stage == Stage.ONBOARDING -> RadarBackState.RADAR_ROOT
            starDrawerOpen -> RadarBackState.STAR_DRAWER
            insideTrackOpen -> RadarBackState.INSIDE_TRACK
            state.actionPrepEntryId != null -> RadarBackState.PREP_SHEET
            state.showSettings -> RadarBackState.SETTINGS
            state.sniper != null -> RadarBackState.SNIPER_REVIEW
            state.deepLinkJobId != null && state.deepLinkJobId == state.openJobId -> RadarBackState.DEEP_LINK
            state.openJobId != null -> RadarBackState.JOB_DETAIL
            state.tab == RadarTab.CV_LAB -> RadarBackState.CV_LAB
            state.tab == RadarTab.WAR_ROOM -> RadarBackState.WAR_ROOM
            state.tab == RadarTab.INTEL -> RadarBackState.INTEL
            state.tab == RadarTab.ACTION -> RadarBackState.ACTION
            state.mode == FeedMode.FOCUS_DECK -> RadarBackState.FOCUS_DECK
            else -> RadarBackState.RADAR_ROOT
        }

        fun handlePredictiveBack() {
            when (backState) {
                RadarBackState.SNIPER_REVIEW -> { vm.saveDraft(); vm.closeSniper() } // auto-save + pinned banner
                RadarBackState.PREP_SHEET -> vm.closeActionPrep()
                RadarBackState.INSIDE_TRACK -> insideTrackOpen = false
                RadarBackState.STAR_DRAWER -> starDrawerOpen = false
                RadarBackState.SETTINGS -> vm.closeSettings()
                RadarBackState.JOB_DETAIL -> vm.closeJob()
                RadarBackState.FOCUS_DECK -> vm.setMode(FeedMode.COMPACT_LIST)
                RadarBackState.CV_LAB, RadarBackState.WAR_ROOM, RadarBackState.INTEL, RadarBackState.ACTION -> vm.openTab(RadarTab.RADAR)
                RadarBackState.DEEP_LINK -> vm.closeJob()
                RadarBackState.RADAR_ROOT -> {
                    val now = System.currentTimeMillis()
                    if (now - lastBackAt < 2000L) activity?.finish() else {
                        lastBackAt = now
                        vm.update { it.copy(message = "Press back again to exit") } // double-back toast
                    }
                }
            }
        }

        // 12-state predictive back (API 33+) with dispatcher fallback (API 26-32).
        var backProgress by remember { mutableStateOf(0f) }
        androidx.activity.compose.PredictiveBackHandler(enabled = state.stage == Stage.RADAR) { progress ->
            try {
                progress.collect { event -> backProgress = event.progress.coerceIn(0f, 1f) }
            } catch (_: Exception) {
                backProgress = 0f
                return@PredictiveBackHandler
            }
            backProgress = 0f
            handlePredictiveBack()
        }
        BackHandler(enabled = state.stage == Stage.RADAR) { handlePredictiveBack() }

        // Option 2 startup gate: render the loading screen on frame 1 while
        // bootstrapping; crossfade out to the main scaffold when it finishes.
        Crossfade(
            targetState = state.startup.isBootstrapping,
            label = "startup-gate",
        ) { bootstrapping ->
            if (bootstrapping) {
                StartupLoadingScreen(
                    state = state,
                    onRetry = vm::retryBootstrap,
                    onContinueOffline = vm::continueOfflineFromBootstrap,
                )
            } else {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                // Material 3 predictive-back transform: scale down and
                                // slide left as the gesture progresses.
                                val p = backProgress
                                scaleX = 1f - 0.08f * p
                                scaleY = 1f - 0.08f * p
                                translationX = -24.dp.toPx() * p
                                alpha = 1f - 0.10f * p
                            },
                    ) {
                        when (state.stage) {
                            Stage.ONBOARDING -> OnboardingScreen(state, vm)
                            Stage.RADAR -> Column(Modifier.fillMaxSize()) {
                                Box(Modifier.weight(1f)) {
                                    when (state.tab) {
                                        RadarTab.RADAR -> JobsHubScreen(state, vm, listStates = listStates)
                                        RadarTab.CV_LAB -> CvLabScreen(state, vm)
                                        RadarTab.WAR_ROOM -> com.jobradar.app.ui.warroom.WarRoomScreen(state, vm)
                                        RadarTab.INTEL -> com.jobradar.app.ui.intel.IntelScreen(state, vm)
                                        RadarTab.ACTION -> ActionHubScreen(state, vm)
                                    }
                                }
                                RadarTabBar(state, vm)
                            }
                        }

                        val open = state.feed.firstOrNull { it.listing.id == state.openJobId }
                        if (open != null && state.stage == Stage.RADAR) {
                            JobDeepDiveScreen(open, state, vm)
                            val sniper = state.sniper
                            if (sniper != null && sniper.jobId == open.listing.id) {
                                SniperReviewSheet(sniper, state, vm)
                            }
                        }

                        val prepEntryId = state.actionPrepEntryId
                        if (prepEntryId != null && state.stage == Stage.RADAR) {
                            PrepSheet(entryId = prepEntryId, state = state, vm = vm)
                        }

                        if (state.showSettings) {
                            SettingsScreen(state, vm)
                        }

                        EditMasterProfileSheet(state, vm)

                        SnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp).navigationBarsPadding(),
                        )
                    }
                }
            }
        }

        val dismissId = state.pendingDismissId
        if (dismissId != null) {
            BackHandler { vm.cancelDismiss() }
            AlertDialog(
                onDismissRequest = vm::cancelDismiss,
                title = { Text("Why dismiss this role?") },
                text = {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "The reason tags the outbox event so the local Rocchio update can learn " +
                                "which attribute subspace to move.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        FlowReasons(dismissReasons) { reason -> vm.dismissPending(reason) }
                    }
                },
                confirmButton = {
                    TextButton(onClick = vm::cancelDismiss) { Text("Cancel") }
                },
            )
        }

        val reportId = state.reportingJobId
        if (reportId != null) {
            BackHandler { vm.cancelReport() }
            AlertDialog(
                onDismissRequest = vm::cancelReport,
                title = { Text("Report this listing") },
                text = {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FlowReasons(reportReasons) { reason -> vm.report(reason) }
                        Text(
                            "Reports are append-only outbox events with a deduplicated event id.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = vm::cancelReport) { Text("Cancel") }
                },
            )
        }

        val applyPrompt = state.applyReturnPrompt
        if (applyPrompt != null) {
            BackHandler { vm.completeApplication(false) }
            AlertDialog(
                onDismissRequest = { vm.completeApplication(false) },
                title = { Text("Did you complete your application?") },
                confirmButton = { },
                dismissButton = { },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Only you can say. APPLYALLAI never infers \"Applied\" from a page visit, " +
                                "and a frozen snapshot is already linked to this job.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { vm.completeApplication(true) }) { Text("Applied") }
                            TextButton(onClick = { vm.completeApplication(false) }) { Text("Not yet") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { vm.saveDraftForJob(applyPrompt) }) { Text("Save draft") }
                            TextButton(onClick = { vm.reportBrokenLink(applyPrompt) }) { Text("Report broken link") }
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun RadarTabBar(state: RadarUiState, vm: RadarViewModel) {
    val extras = ApplyAllTheme.extras
    NavigationBar {
        NavigationBarItem(
            selected = state.tab == RadarTab.RADAR,
            onClick = { vm.openTab(RadarTab.RADAR) },
            icon = { Icon(Icons.Filled.Search, contentDescription = null) },
            label = { Text("Jobs") },
        )
        NavigationBarItem(
            selected = state.tab == RadarTab.CV_LAB,
            onClick = { vm.openTab(RadarTab.CV_LAB) },
            icon = { Icon(Icons.Filled.Edit, contentDescription = null) },
            label = {
                // Row keeps the label and the pending badge side by side; a Box
                // overlapped them on long labels and narrow fonts.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Tailor CV")
                    val open = state.fixQueue.count { state.fixStates[it.id]?.status ==
                        com.jobradar.app.data.IssueStatus.PENDING } + state.drafts.size
                    if (open > 0 && state.tab != RadarTab.CV_LAB) {
                        Text(
                            " •",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.warning,
                        )
                    }
                }
            },
        )
        NavigationBarItem(
            selected = state.tab == RadarTab.ACTION,
            onClick = { vm.openTab(RadarTab.ACTION) },
            icon = { Icon(Icons.AutoMirrored.Filled.List, contentDescription = null) },
            label = { Text("Action") },
        )
        NavigationBarItem(
            selected = state.tab == RadarTab.WAR_ROOM,
            onClick = { vm.openTab(RadarTab.WAR_ROOM) },
            icon = { Icon(Icons.Filled.CheckCircle, contentDescription = null) },
            label = { Text("Tracker") },
        )
    }
}

@Composable
private fun FlowReasons(reasons: List<String>, onSelect: (String) -> Unit) {
    var selected by remember { mutableStateOf<String?>(null) }
    reasons.forEach { reason ->
        FilterChip(
            selected = selected == reason,
            onClick = {
                selected = reason
                onSelect(reason)
            },
            label = { Text(reason) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
