package com.jobradar.app.ui.warroom

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.TextStyle
import com.jobradar.app.ui.theme.MonoTextStyle
import androidx.compose.ui.unit.dp
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.ApplicationEntity
import com.jobradar.app.data.RadarUiState
import com.jobradar.core.warroom.ApplicationStage
import com.jobradar.core.warroom.WarRoomTransitions

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WarRoomScreen(state: RadarUiState, vm: RadarViewModel) {
    val context = LocalContext.current
    var filter by remember { mutableStateOf("All") }
    var selectedAppId by remember { mutableStateOf<String?>(null) }

    val filtered = state.applications.filter { app ->
        val stage = runCatching { ApplicationStage.valueOf(app.stage) }.getOrNull()
        when (filter) {
            "All" -> true
            "Active" -> stage != null && !stage.isTerminal
            "Applied" -> app.stage == ApplicationStage.APPLIED.name || app.stage == ApplicationStage.ACKNOWLEDGED.name
            "Interview" -> app.stage == ApplicationStage.INTERVIEW.name || app.stage == ApplicationStage.ASSESSMENT.name || app.stage == ApplicationStage.FINAL_INTERVIEW.name
            "Offer" -> app.stage == ApplicationStage.OFFER.name || app.stage == ApplicationStage.NEGOTIATION.name
            "Closed" -> stage?.isTerminal == true
            else -> true
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("War Room", style = androidx.compose.material3.MaterialTheme.typography.headlineSmall)
            IconButton(onClick = { vm.openSettings() }) {
                Icon(Icons.Filled.Settings, contentDescription = "Settings")
            }
        }

        if (state.dueFollowUps.isNotEmpty()) {
            Card(
                onClick = { selectedAppId = state.dueFollowUps.firstOrNull()?.applicationId },
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                colors = CardDefaults.cardColors(),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Warning, contentDescription = null)
                    Text("  ${state.dueFollowUps.size} follow-up(s) due", modifier = Modifier.padding(start = 8.dp), style = com.jobradar.app.ui.theme.MonoTextStyle)
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Active", "Applied", "Interview", "Offer", "Closed").forEach { f ->
                FilterChip(
                    selected = filter == f,
                    onClick = { filter = f },
                    label = { Text(f) },
                )
            }
        }

        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(filtered, key = { it.applicationId }) { app ->
                ApplicationCard(app = app, onClick = { selectedAppId = app.applicationId })
            }
        }
    }

    val selected = state.applications.firstOrNull { it.applicationId == selectedAppId }
    if (selected != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { selectedAppId = null },
            sheetState = sheetState,
        ) {
            ApplicationDetailSheet(
                app = selected,
                state = state,
                vm = vm,
                onClose = { selectedAppId = null },
            )
        }
    }
}

@Composable
private fun ApplicationCard(app: ApplicationEntity, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.material3.MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(app.jobTitle, style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            Text(app.employer, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
            Text("Stage: ${app.stage}", style = androidx.compose.material3.MaterialTheme.typography.labelSmall)
            if (app.nextFollowUpAt != null) {
                Text("Follow-up: ${formatFollowUp(app.nextFollowUpAt)}", style = MonoTextStyle)
            }
        }
    }
}

@Composable
private fun ApplicationDetailSheet(
    app: ApplicationEntity,
    state: RadarUiState,
    vm: RadarViewModel,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val latestNote = state.interviewNotes[app.applicationId]?.firstOrNull()
    var notes by remember(app.applicationId) { mutableStateOf(latestNote?.notes ?: "") }
    var outcome by remember(app.applicationId) { mutableStateOf(latestNote?.outcome ?: "") }
    val latestOffer = state.offers[app.applicationId]?.firstOrNull()
    var offerBase by remember(app.applicationId) { mutableStateOf(latestOffer?.baseSalary?.toString() ?: "") }
    var offerCurrency by remember(app.applicationId) { mutableStateOf(latestOffer?.currency ?: "USD") }
    var offerBonus by remember(app.applicationId) { mutableStateOf(latestOffer?.bonusOrEquity ?: "") }
    var offerNotes by remember(app.applicationId) { mutableStateOf(latestOffer?.notes ?: "") }
    var offerDecision by remember(app.applicationId) { mutableStateOf(latestOffer?.decision ?: "") }

    LazyColumn(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("Application Detail", style = androidx.compose.material3.MaterialTheme.typography.headlineSmall) }

        // Stage stepper
        item {
            Text("Stage Stepper", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            val currentStage = runCatching { ApplicationStage.valueOf(app.stage) }.getOrNull()
            Text("Current: ${currentStage?.label ?: app.stage}")
            val allowed = if (currentStage != null) WarRoomTransitions.allowedTransitions(currentStage) else emptySet()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                allowed.forEach { next ->
                    AssistChip(onClick = { vm.transitionApplication(app.applicationId, next, null) }, label = { Text(next.label) })
                }
            }
        }

        // Evidence vault
        item {
            Text("Evidence Vault", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            if (app.snapshotId != null) {
                Text("Snapshot: ${app.snapshotId}")
            } else {
                Text("No frozen snapshot")
            }
            if (app.applyUrl != null) {
                Text(app.applyUrl, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
            }
        }

        // Application events (chronological)
        item {
            Text("Application Events", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            val events = state.applicationEvents[app.applicationId] ?: emptyList()
            if (events.isEmpty()) {
                Text("No events yet", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
            } else {
                events.forEach { e ->
                    Text(
                        "${e.fromStage ?: "—"} → ${e.toStage}  ${formatEventTime(e.createdAt)}",
                        style = MonoTextStyle,
                    )
                    if (!e.note.isNullOrBlank()) {
                        Text(e.note, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        // 3-touch outreach
        item {
            Text("3-Touch Outreach", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            val drafts = state.outreachDrafts[app.applicationId] ?: emptyList()
            drafts.forEach { d ->
                Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Touch ${d.touchDay}", style = androidx.compose.material3.MaterialTheme.typography.labelMedium)
                        OutlinedTextField(
                            value = d.subject,
                            onValueChange = { vm.updateOutreachDraft(d.draftId, it, d.body, d.status) },
                            label = { Text("Subject") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = d.body,
                            onValueChange = { vm.updateOutreachDraft(d.draftId, d.subject, it, d.status) },
                            label = { Text("Body") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                clipboard.setText(AnnotatedString(d.body))
                            }) { Text("Copy") }
                            TextButton(onClick = {
                                val intent = Intent(Intent.ACTION_SENDTO).apply {
                                    data = android.net.Uri.parse("mailto:")
                                    putExtra(Intent.EXTRA_SUBJECT, d.subject)
                                    putExtra(Intent.EXTRA_TEXT, d.body)
                                }
                                context.startActivity(intent)
                            }) { Text("Email") }
                            TextButton(onClick = {
                                vm.updateOutreachDraft(d.draftId, d.subject, d.body, "sent")
                            }) { Text("Mark Sent") }
                        }
                    }
                }
            }
        }

        // Interview prep + notes
        item {
            Text("Interview Prep", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            TextButton(onClick = { vm.generateInterviewPrep(app.applicationId) }) {
                Text("Generate Prep")
            }
            val notesList = state.interviewNotes[app.applicationId] ?: emptyList()
            notesList.forEach { n ->
                if (n.prepJson != null) {
                    Text(n.prepJson, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                }
            }
            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("Notes") },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = outcome,
                onValueChange = { outcome = it },
                label = { Text("Outcome") },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { vm.saveInterviewNotes(app.applicationId, app.stage, notes, outcome) }) {
                Text("Save Notes")
            }
        }

        // Offer & negotiation
        item {
            Text("Offer & Negotiation", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = offerBase,
                onValueChange = { offerBase = it.filter { c -> c.isDigit() } },
                label = { Text("Base Salary") },
                modifier = Modifier.fillMaxWidth(),
                textStyle = MonoTextStyle,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            OutlinedTextField(value = offerCurrency, onValueChange = { offerCurrency = it }, label = { Text("Currency") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = offerBonus, onValueChange = { offerBonus = it }, label = { Text("Bonus/Equity") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = offerNotes, onValueChange = { offerNotes = it }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = offerDecision, onValueChange = { offerDecision = it }, label = { Text("Decision") }, modifier = Modifier.fillMaxWidth())
            Button(onClick = {
                val base = offerBase.toLongOrNull() ?: 0L
                vm.saveOffer(app.applicationId, base, offerCurrency, offerBonus, offerNotes, offerDecision)
            }) { Text("Save Offer") }
            val offers = state.offers[app.applicationId] ?: emptyList()
            offers.forEach { o ->
                Text("Offer: ${o.baseSalary} ${o.currency} · ${o.decision}", style = MonoTextStyle)
            }
        }

        item {
            TextButton(onClick = onClose) { Text("Close") }
        }
    }
}
private fun formatEventTime(ts: Long): String {
    val dt = java.time.Instant.ofEpochMilli(ts).atZone(java.time.ZoneId.systemDefault())
    return dt.format(java.time.format.DateTimeFormatter.ofPattern("MMM d, HH:mm"))
}

private fun formatFollowUp(ts: Long): String {
    val now = System.currentTimeMillis()
    if (ts <= now) return "Due now"
    val dt = java.time.Instant.ofEpochMilli(ts).atZone(java.time.ZoneId.systemDefault())
    return dt.format(java.time.format.DateTimeFormatter.ofPattern("MMM d, HH:mm"))
}
