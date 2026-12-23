package com.jobradar.app.ui.action

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.PipelineEntryEntity
import com.jobradar.app.ui.theme.ApplyAllTheme
import com.jobradar.core.action.PipelinePolicy
import com.jobradar.core.action.PipelineStage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Prep Sheet overlay for one pipeline entry: stage moves, company notes,
 * editable outreach draft with copy, checklist, and "Open Application" through
 * Chrome Custom Tabs. It never submits an application.
 */
@Composable
fun PrepSheet(
    entryId: String,
    state: RadarUiState,
    vm: RadarViewModel,
) {
    val p = ApplyAllTheme.palette
    val extras = ApplyAllTheme.extras
    val entry = state.pipelineEntries.firstOrNull { it.id == entryId }

    LaunchedEffect(entryId) { vm.loadPrepChecklist(entryId) }

    Surface(color = p.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = vm::closeActionPrep) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close prep sheet", tint = p.primaryText)
                }
                Text(
                    "Prep Sheet",
                    style = MaterialTheme.typography.headlineSmall,
                    color = p.primaryText,
                    modifier = Modifier.weight(1f),
                )
                if (entry != null) {
                    TextButton(onClick = { vm.deletePipelineEntry(entry.id) }) {
                        Text("Delete", color = extras.danger)
                    }
                }
            }
            if (entry == null) {
                Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("This entry is not loaded.", style = MaterialTheme.typography.titleMedium, color = p.primaryText)
                    Text(
                        "Open the Pipeline tab to refresh it.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = p.secondaryText,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            } else {
                PrepSheetContent(entry = entry, state = state, vm = vm)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrepSheetContent(
    entry: PipelineEntryEntity,
    state: RadarUiState,
    vm: RadarViewModel,
) {
    val p = ApplyAllTheme.palette
    val extras = ApplyAllTheme.extras
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val currentStage = PipelineStage.fromStorage(entry.stage)
    val followUp = entry.nextFollowUpAt
    val followUpDue = currentStage != null && PipelinePolicy.isFollowUpDue(currentStage, followUp, System.currentTimeMillis())
    var newItem by remember(entry.id) { mutableStateOf("") }
    var showDatePicker by remember(entry.id) { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                entry.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = p.primaryText,
            )
            Text(entry.company, style = MaterialTheme.typography.bodyMedium, color = p.secondaryText)
            entry.matchScoreSnapshot?.let { score ->
                Text(
                    "Match snapshot: $score%",
                    style = MaterialTheme.typography.labelSmall,
                    color = p.secondaryText,
                )
            }
        }

        if (currentStage != null) {
            Text("Stage", style = MaterialTheme.typography.titleSmall, color = p.primaryText)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ActionChip(label = currentStage.label, selected = true, onClick = {})
                currentStage.nextStages.forEach { next ->
                    ActionChip(label = next.label, selected = false) {
                        vm.movePipelineStage(entry.id, next)
                    }
                }
            }
        }

        Text("Follow-up", style = MaterialTheme.typography.titleSmall, color = p.primaryText)
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    when {
                        followUp == null -> "No follow-up date"
                        followUpDue -> "Due · ${formatFollowUpDay(followUp)}"
                        else -> formatFollowUpDay(followUp)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (followUpDue) extras.warning else p.primaryText,
                )
                if (currentStage != null && !currentStage.isActive) {
                    Text(
                        "Closed and offer stages do not send reminders.",
                        style = MaterialTheme.typography.labelSmall,
                        color = p.secondaryText,
                    )
                }
            }
            OutlinedButton(onClick = { showDatePicker = true }) { Text("Pick date") }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf("Tomorrow" to 1L, "In 3 days" to 3L, "In 7 days" to 7L).forEach { (label, days) ->
                ActionChip(label = label, selected = false) {
                    vm.updatePipelineFollowUp(entry.id, endOfLocalDay(LocalDate.now().plusDays(days)))
                }
            }
            if (followUp != null) {
                ActionChip(label = "Clear", selected = false) {
                    vm.updatePipelineFollowUp(entry.id, null)
                }
            }
        }

        Text("Company notes", style = MaterialTheme.typography.titleSmall, color = p.primaryText)
        OutlinedTextField(
            value = entry.notes,
            onValueChange = { vm.updatePipelineNotes(entry.id, it) },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Contacts, interviewers, salary notes...") },
            minLines = 3,
            maxLines = 6,
        )

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Outreach / cover draft",
                style = MaterialTheme.typography.titleSmall,
                color = p.primaryText,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    clipboard.setText(AnnotatedString(entry.outreachDraft))
                    vm.update { it.copy(message = "Outreach draft copied") }
                },
                enabled = entry.outreachDraft.isNotBlank(),
            ) { Text("Copy") }
        }
        OutlinedTextField(
            value = entry.outreachDraft,
            onValueChange = { vm.updatePipelineOutreach(entry.id, it) },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Write the message you plan to send...") },
            minLines = 4,
            maxLines = 10,
        )

        Text("Checklist", style = MaterialTheme.typography.titleSmall, color = p.primaryText)
        if (state.prepChecklist.isEmpty()) {
            Text(
                "No checklist items yet.",
                style = MaterialTheme.typography.bodySmall,
                color = p.secondaryText,
            )
        } else {
            state.prepChecklist.forEach { item ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = item.isDone,
                        onCheckedChange = { vm.toggleChecklistItem(item) },
                    )
                    Text(
                        item.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (item.isDone) p.secondaryText else p.primaryText,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { vm.deleteChecklistItem(item) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) { Text("×") }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = newItem,
                onValueChange = { newItem = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Add a checklist item", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
            )
            TextButton(
                onClick = {
                    vm.addChecklistItem(entry.id, newItem)
                    newItem = ""
                },
                enabled = newItem.isNotBlank(),
            ) { Text("Add") }
        }

        Surface(
            color = p.surfaceCard,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, p.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = { openApplicationUrl(context, entry.sourceUrl) },
                    enabled = entry.sourceUrl.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Open Application") }
                Text(
                    if (entry.sourceUrl.isBlank()) {
                        "Add an application link from the Pipeline entry to open it here."
                    } else {
                        "Opens the application page in your browser. ApplyAllAI never submits it for you."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = p.secondaryText,
                )
            }
        }
    }

    if (showDatePicker) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = followUp?.let(::localDateToUtcMillis),
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        pickerState.selectedDateMillis?.let { picked ->
                            vm.updatePipelineFollowUp(entry.id, endOfLocalDay(utcMillisToLocalDate(picked)))
                        }
                        showDatePicker = false
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("Cancel") }
            },
        ) {
            DatePicker(state = pickerState)
        }
    }
}

/** Stores the chosen day as its last local millisecond, the same boundary the reminder worker uses. */
private fun endOfLocalDay(date: LocalDate): Long =
    date.atTime(23, 59, 59, 999_000_000)
        .atZone(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

/** Material3 DatePicker uses UTC midnight for its selected day. */
private fun localDateToUtcMillis(millis: Long): Long =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
        .atStartOfDay(ZoneOffset.UTC)
        .toInstant()
        .toEpochMilli()

private fun utcMillisToLocalDate(millis: Long): LocalDate =
    Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()

private fun formatFollowUpDay(millis: Long): String =
    Instant.ofEpochMilli(millis)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.getDefault()))

/** Opens the application page in a Chrome Custom Tab. Never auto-submits. */
fun openApplicationUrl(context: Context, url: String) {
    val trimmed = url.trim()
    if (trimmed.isBlank()) return
    val normalized = if (trimmed.contains("://")) trimmed else "https://$trimmed"
    val uri = runCatching { Uri.parse(normalized) }.getOrNull() ?: return
    runCatching {
        CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, uri)
    }.onFailure {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
