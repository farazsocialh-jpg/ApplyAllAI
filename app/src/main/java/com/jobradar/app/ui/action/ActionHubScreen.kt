package com.jobradar.app.ui.action

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.ActionHubCodecs
import com.jobradar.app.data.ClientLeadEntity
import com.jobradar.app.data.PipelineEntryEntity
import com.jobradar.app.ui.theme.ApplyAllTheme
import com.jobradar.core.action.AtsAuditItem
import com.jobradar.core.action.AtsAuditResult
import com.jobradar.core.action.AtsPassedCheck
import com.jobradar.core.action.AtsResumeSections
import com.jobradar.core.action.AtsSection
import com.jobradar.core.action.PipelinePolicy
import com.jobradar.core.action.PipelineStage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class ActionTab(val label: String) {
    PIPELINE("Pipeline"),
    CLIENTS("Clients"),
    ATS("ATS Check"),
}

private enum class ClientFilter(val label: String) {
    ALL("All"),
    LOW_RISK("Low Risk"),
    HIGH_FIT("High Fit"),
    REMOTE("Remote"),
    FIXED_HOURLY("Fixed / Hourly"),
}

private const val HIGH_FIT_THRESHOLD = 70

private val REMOTE_REGEX = Regex("""\bremote\b""", RegexOption.IGNORE_CASE)
private val PAY_KIND_REGEX = Regex(
    """\b(fixed|hourly|per hour|per hr|/hr|/hour)\b""",
    RegexOption.IGNORE_CASE,
)

/**
 * Action Hub: segmented pill bar (Pipeline | Clients | ATS Check) with a
 * swipeable pager. Every tab reads and writes the encrypted local Room tables.
 */
@Composable
fun ActionHubScreen(
    state: RadarUiState,
    vm: RadarViewModel,
    modifier: Modifier = Modifier,
) {
    val p = ApplyAllTheme.palette
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = 0) { ActionTab.entries.size }

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Action Hub",
                style = MaterialTheme.typography.displayMedium,
                color = p.primaryText,
            )
        }

        ActionPillBar(pagerState = pagerState, scope = scope)

        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            key = { it },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { page ->
            when (ActionTab.entries[page]) {
                ActionTab.PIPELINE -> PipelineTab(state, vm)
                ActionTab.CLIENTS -> ClientsTab(state, vm)
                ActionTab.ATS -> AtsTab(state, vm)
            }
        }
    }
}

@Composable
private fun ActionPillBar(pagerState: PagerState, scope: CoroutineScope) {
    val p = ApplyAllTheme.palette
    val selectedTab by remember { derivedStateOf { pagerState.targetPage } }
    Row(
        Modifier
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .fillMaxWidth()
            .background(p.surfaceTrack, RoundedCornerShape(999.dp))
            .border(1.dp, p.border, RoundedCornerShape(999.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ActionTab.entries.forEachIndexed { index, tab ->
            val isSelected = index == selectedTab
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (isSelected) p.accentPill else Color.Transparent)
                    .clickable { scope.launch { pagerState.animateScrollToPage(index) } }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    tab.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) p.onAccentPill else p.secondaryText,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun ActionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val p = ApplyAllTheme.palette
    val bg = if (selected) p.chipSelectedBg else p.chipUnselectedBg
    val border = if (selected) p.chipSelectedBorder else p.chipUnselectedBorder
    val textColor = if (selected) p.chipSelectedText else p.chipUnselectedText
    Box(
        Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg, RoundedCornerShape(999.dp))
            .border(
                BorderStroke(if (selected) 1.5.dp else 1.dp, border),
                RoundedCornerShape(999.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = textColor, maxLines = 1)
    }
}

// ------------------------------------------------------------------- Pipeline

@Composable
private fun PipelineTab(state: RadarUiState, vm: RadarViewModel) {
    val p = ApplyAllTheme.palette
    var stageFilter by remember { mutableStateOf<PipelineStage?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    val entries = remember(state.pipelineEntries, stageFilter) {
        state.pipelineEntries
            .filter { entry -> stageFilter == null || PipelineStage.fromStorage(entry.stage) == stageFilter }
            .sortedByDescending { it.updatedAt }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${entries.size} ${if (entries.size == 1) "entry" else "entries"}",
                style = MaterialTheme.typography.labelSmall,
                color = p.secondaryText,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { showAdd = true }) { Text("+ Add") }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PipelineStage.chipOrder.forEach { stage ->
                val selected = stageFilter == stage
                ActionChip(label = stage.label, selected = selected) {
                    stageFilter = if (selected) null else stage
                }
            }
        }
        if (entries.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("No applications yet", style = MaterialTheme.typography.headlineSmall, color = p.primaryText)
                Text(
                    "Add a role to track its prep sheet, outreach and follow-ups.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.secondaryText,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Button(onClick = { showAdd = true }, modifier = Modifier.padding(top = 12.dp)) {
                    Text("Add application")
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().navigationBarsPadding(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(entries, key = { it.id }) { entry ->
                    PipelineCard(entry = entry, onClick = { vm.openActionPrep(entry.id) })
                }
            }
        }
    }

    if (showAdd) {
        AddPipelineDialog(
            onDismiss = { showAdd = false },
            onAdd = { title, company, url ->
                vm.addPipelineEntry(title, company, url)
                showAdd = false
            },
        )
    }
}

@Composable
private fun PipelineCard(entry: PipelineEntryEntity, onClick: () -> Unit) {
    val p = ApplyAllTheme.palette
    val extras = ApplyAllTheme.extras
    val now = remember(entry.updatedAt) { System.currentTimeMillis() }
    val stage = PipelineStage.fromStorage(entry.stage)
    val followUp = entry.nextFollowUpAt
    val due = stage != null && PipelinePolicy.isFollowUpDue(stage, followUp, now)

    Surface(
        color = p.surfaceCard,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, p.border),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(
                        entry.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = p.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        entry.company,
                        style = MaterialTheme.typography.bodySmall,
                        color = p.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                entry.matchScoreSnapshot?.let { score ->
                    Box(
                        Modifier
                            .background(p.matchBadgeBg, RoundedCornerShape(999.dp))
                            .border(1.dp, p.matchBadgeBorder, RoundedCornerShape(999.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            "$score%",
                            style = MaterialTheme.typography.labelSmall,
                            color = p.matchBadgeText,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                stage?.let { stageValue ->
                    Box(
                        Modifier
                            .background(p.chipUnselectedBg, RoundedCornerShape(999.dp))
                            .border(1.dp, p.border, RoundedCornerShape(999.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(stageValue.label, style = MaterialTheme.typography.labelSmall, color = p.secondaryText)
                    }
                }
                Text(
                    daysSinceTouch(entry, now),
                    style = MaterialTheme.typography.labelSmall,
                    color = p.secondaryText,
                )
            }
            if (followUp != null) {
                val label = if (due) "Follow-up due · ${formatDay(followUp)}" else "Follow-up · ${formatDay(followUp)}"
                Box(
                    Modifier
                        .background(if (due) extras.warningBg else p.chipUnselectedBg, RoundedCornerShape(999.dp))
                        .border(1.dp, if (due) extras.warning else p.border, RoundedCornerShape(999.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (due) extras.warning else p.secondaryText,
                    )
                }
            }
        }
    }
}

@Composable
private fun AddPipelineDialog(
    onDismiss: () -> Unit,
    onAdd: (String, String, String) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var company by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add application") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Role") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = company,
                    onValueChange = { company = it },
                    label = { Text("Company") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Application link (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onAdd(title, company, url) },
                enabled = title.isNotBlank() && company.isNotBlank(),
            ) { Text("Add") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

private fun daysSinceTouch(entry: PipelineEntryEntity, now: Long): String {
    val last = entry.lastContactAt ?: entry.appliedAt ?: entry.updatedAt
    val days = ((now - last).coerceAtLeast(0L)) / 86_400_000L
    return when (days) {
        0L -> "Touched today"
        1L -> "1 day since touch"
        else -> "$days days since touch"
    }
}

private fun formatDay(millis: Long): String =
    Instant.ofEpochMilli(millis)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .format(DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()))

// -------------------------------------------------------------------- Clients

@Composable
private fun ClientsTab(state: RadarUiState, vm: RadarViewModel) {
    val p = ApplyAllTheme.palette
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ClientFilter.ALL) }
    var expandedId by remember { mutableStateOf<String?>(null) }

    val visible = remember(state.clientLeads, query, filter) {
        val needle = query.trim().lowercase()
        state.clientLeads
            .filterNot { it.isDismissed }
            .filter { lead ->
                needle.isEmpty() || listOf(
                    lead.title,
                    lead.platform,
                    lead.budgetText.orEmpty(),
                    lead.descriptionText,
                ).any { it.lowercase().contains(needle) }
            }
            .filter { lead -> matchesClientFilter(lead, filter) }
    }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            placeholder = { Text("Search client leads...", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            shape = RoundedCornerShape(999.dp),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ClientFilter.entries.forEach { option ->
                ActionChip(label = option.label, selected = option == filter) { filter = option }
            }
        }
        if (visible.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("No client leads", style = MaterialTheme.typography.headlineSmall, color = p.primaryText)
                Text(
                    if (state.clientLeads.isEmpty()) {
                        "Synced leads appear here. Risk flags and fit scores are computed on this device."
                    } else {
                        "No lead matches this search or filter."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.secondaryText,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().navigationBarsPadding(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(visible, key = { it.id }) { lead ->
                    LeadCard(
                        lead = lead,
                        expanded = expandedId == lead.id,
                        onToggleExpanded = { expandedId = if (expandedId == lead.id) null else lead.id },
                        onSave = { vm.setClientLeadSaved(lead.id, !lead.isSaved) },
                        onDismiss = { vm.dismissClientLead(lead.id) },
                    )
                }
            }
        }
    }
}

private fun matchesClientFilter(lead: ClientLeadEntity, filter: ClientFilter): Boolean {
    val text = listOfNotNull(lead.title, lead.budgetText, lead.descriptionText).joinToString("\n")
    return when (filter) {
        ClientFilter.ALL -> true
        ClientFilter.LOW_RISK -> lead.riskLevel.equals("LOW", ignoreCase = true)
        ClientFilter.HIGH_FIT -> (lead.matchScore ?: -1) >= HIGH_FIT_THRESHOLD
        ClientFilter.REMOTE -> REMOTE_REGEX.containsMatchIn(text)
        ClientFilter.FIXED_HOURLY -> PAY_KIND_REGEX.containsMatchIn(text)
    }
}

@Composable
private fun LeadCard(
    lead: ClientLeadEntity,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val p = ApplyAllTheme.palette
    val extras = ApplyAllTheme.extras
    val flags = remember(lead.riskFlagsJson) { ActionHubCodecs.decodeFlags(lead.riskFlagsJson) }
    val riskColor = when (lead.riskLevel.uppercase()) {
        "HIGH" -> extras.danger
        "CAUTION" -> extras.warning
        else -> extras.success
    }
    val riskLabel = when (lead.riskLevel.uppercase()) {
        "HIGH" -> "High Risk"
        "CAUTION" -> "Caution"
        else -> "Low Risk"
    }

    Surface(
        color = p.surfaceCard,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, p.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    lead.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = p.primaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                lead.matchScore?.let { score ->
                    Box(
                        Modifier
                            .background(p.matchBadgeBg, RoundedCornerShape(999.dp))
                            .border(1.dp, p.matchBadgeBorder, RoundedCornerShape(999.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            "$score% fit",
                            style = MaterialTheme.typography.labelSmall,
                            color = p.matchBadgeText,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            Text(
                listOfNotNull(lead.platform.takeIf { it.isNotBlank() }, lead.budgetText?.takeIf { it.isNotBlank() })
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = p.secondaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier
                        .background(riskColor.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
                        .border(1.dp, riskColor, RoundedCornerShape(999.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        "Scam risk: $riskLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = riskColor,
                    )
                }
                if (lead.isSaved) {
                    Text("Saved", style = MaterialTheme.typography.labelSmall, color = p.accentPill)
                }
            }
            if (flags.isNotEmpty()) {
                TextButton(
                    onClick = onToggleExpanded,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
                ) {
                    Text(
                        if (expanded) "Hide warnings (${flags.size})" else "Why flagged (${flags.size})",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (expanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        flags.forEach { flag ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(p.chipUnselectedBg, RoundedCornerShape(8.dp))
                                    .border(1.dp, p.chipUnselectedBorder, RoundedCornerShape(8.dp))
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    flag.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = p.chipUnselectedText,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "+${flag.weight}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = p.secondaryText,
                                )
                            }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = onSave,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) { Text(if (lead.isSaved) "Unsave" else "Save") }
                TextButton(
                    onClick = onDismiss,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) { Text("Dismiss") }
            }
        }
    }
}

// ------------------------------------------------------------------ ATS Check

@Composable
private fun AtsTab(state: RadarUiState, vm: RadarViewModel) {
    val p = ApplyAllTheme.palette
    var showPicker by remember { mutableStateOf(false) }
    val recheck = state.atsRecheck
    val audit = recheck?.currentAudit
    val notice = recheck?.notice

    Column(Modifier.fillMaxSize()) {
        Surface(
            color = p.surfaceCard,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, p.border),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Target job", style = MaterialTheme.typography.labelSmall, color = p.secondaryText)
                    Text(
                        state.atsTargetLabel.ifBlank { "No target selected" },
                        style = MaterialTheme.typography.titleSmall,
                        color = p.primaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(
                    onClick = { showPicker = true },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(if (state.atsTargetKind.isEmpty()) "Choose" else "Change")
                }
            }
        }

        if (state.atsTargetKind.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Check a resume against a role", style = MaterialTheme.typography.headlineSmall, color = p.primaryText)
                Text(
                    "Pick a job from your feed or paste a job description. Scores and fixes run on this device.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.secondaryText,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        } else if (recheck == null || audit == null) {
            Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Scoring...", style = MaterialTheme.typography.bodyMedium, color = p.secondaryText)
            }
        } else if (notice != null) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                val extras = ApplyAllTheme.extras
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(extras.warningBg, RoundedCornerShape(10.dp))
                        .border(1.dp, extras.warning, RoundedCornerShape(10.dp))
                        .padding(12.dp),
                ) {
                    Text(notice, style = MaterialTheme.typography.bodyMedium, color = extras.warning)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().navigationBarsPadding(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "score") { AtsScoreCard(recheck.baselineAudit, audit) }
                val lastApplied = state.atsLastAppliedFix
                if (lastApplied != null && lastApplied.id in state.atsAppliedFixIds) {
                    item(key = "applied") {
                        AtsAppliedRow(lastApplied, onUndo = { vm.undoAtsAuditFix() })
                    }
                }
                item(key = "sections") {
                    AtsSectionEditor(
                        resumeText = state.atsResumeText,
                        onEdit = { section, body -> vm.onAtsResumeSectionEdited(section, body) },
                    )
                }
                if (audit.criticalFixes.isNotEmpty()) {
                    item(key = "fix-header") { AtsGroupHeader("Fix Before Applying (${audit.criticalFixes.size})") }
                    items(audit.criticalFixes, key = { "fix-${it.id}" }) { item ->
                        AtsAuditFixRow(
                            item = item,
                            applied = item.id in state.atsAppliedFixIds,
                            onAdd = { vm.applyAtsAuditFix(item) },
                        )
                    }
                } else {
                    item(key = "fix-empty") {
                        Text(
                            "No critical gaps. Your resume covers the required skills and format checks.",
                            style = MaterialTheme.typography.bodySmall,
                            color = p.secondaryText,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                if (audit.polishItems.isNotEmpty()) {
                    item(key = "polish-header") { AtsGroupHeader("Optional Polish (${audit.polishItems.size})") }
                    items(audit.polishItems, key = { "polish-${it.id}" }) { item ->
                        AtsAuditFixRow(
                            item = item,
                            applied = item.id in state.atsAppliedFixIds,
                            onAdd = { vm.applyAtsAuditFix(item) },
                        )
                    }
                }
                item(key = "passed") { AtsPassedChecksRow(audit.passedChecks) }
            }
        }
    }

    if (showPicker) {
        AtsTargetPicker(
            state = state,
            onDismiss = { showPicker = false },
            onPickListing = { listingId ->
                vm.selectAtsTarget(listingId)
                showPicker = false
            },
            onPickText = { jd ->
                vm.selectAtsTargetFromText(jd)
                showPicker = false
            },
        )
    }
}

@Composable
private fun AtsScoreCard(baseline: AtsAuditResult?, current: AtsAuditResult) {
    val p = ApplyAllTheme.palette
    val accent = Color(0xFF58A6FF)
    val baselineScore = baseline?.overallScore
    val delta = baselineScore?.let { current.overallScore - it } ?: 0
    Surface(
        color = p.surfaceCard,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, p.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (baselineScore != null) {
                    Text(
                        "$baselineScore% →",
                        style = MaterialTheme.typography.titleMedium,
                        color = p.secondaryText,
                    )
                }
                Text(
                    "${current.overallScore}%",
                    style = MaterialTheme.typography.headlineSmall,
                    color = p.primaryText,
                    fontWeight = FontWeight.SemiBold,
                )
                if (delta > 0) {
                    Box(
                        Modifier
                            .background(p.matchBadgeBg, RoundedCornerShape(999.dp))
                            .border(1.dp, p.matchBadgeBorder, RoundedCornerShape(999.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            "+$delta",
                            style = MaterialTheme.typography.labelSmall,
                            color = p.matchBadgeText,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            AtsSubScoreBar("Skills", current.skillsScore, 45, accent)
            AtsSubScoreBar("Role Fit", current.roleFitScore, 20, accent)
            AtsSubScoreBar("Format", current.formatScore, 20, accent)
            AtsSubScoreBar("Evidence", current.placementScore, 15, accent)
        }
    }
}

@Composable
private fun AtsSubScoreBar(label: String, score: Int, weight: Int, color: Color) {
    val p = ApplyAllTheme.palette
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "$label · $weight%",
                style = MaterialTheme.typography.labelSmall,
                color = p.secondaryText,
                modifier = Modifier.weight(1f),
            )
            Text(
                "$score%",
                style = MaterialTheme.typography.labelSmall,
                color = p.primaryText,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(p.surfaceTrack),
        ) {
            Box(
                Modifier
                    .fillMaxWidth((score.coerceIn(0, 100)) / 100f)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(color),
            )
        }
    }
}

@Composable
private fun AtsGroupHeader(text: String) {
    val p = ApplyAllTheme.palette
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = p.primaryText,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun AtsAuditFixRow(item: AtsAuditItem, applied: Boolean, onAdd: () -> Unit) {
    val p = ApplyAllTheme.palette
    val green = Color(0xFF238636)
    Surface(
        color = p.surfaceCard,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (applied) green else p.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = p.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    item.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = p.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (applied) {
                Text("✓", color = green, fontWeight = FontWeight.Bold)
            } else {
                OutlinedButton(
                    onClick = onAdd,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                ) {
                    Text("+ Add", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun AtsAppliedRow(item: AtsAuditItem, onUndo: () -> Unit) {
    val p = ApplyAllTheme.palette
    val green = Color(0xFF238636)
    Surface(
        color = p.surfaceCard,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, green),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("✓", color = green, fontWeight = FontWeight.Bold)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = p.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "Added · +${item.impactPts} pts",
                    style = MaterialTheme.typography.labelSmall,
                    color = p.secondaryText,
                )
            }
            TextButton(
                onClick = onUndo,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text("Undo")
            }
        }
    }
}

@Composable
private fun AtsSectionEditor(resumeText: String, onEdit: (AtsSection, String) -> Unit) {
    val p = ApplyAllTheme.palette
    var selected by remember { mutableStateOf(AtsSection.SKILLS) }
    val sectionBody = remember(resumeText, selected) { AtsResumeSections.body(resumeText, selected) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Resume sections", style = MaterialTheme.typography.titleSmall, color = p.primaryText)
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(AtsSection.SKILLS, AtsSection.SUMMARY, AtsSection.EXPERIENCE).forEach { section ->
                val active = section == selected
                Box(
                    Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (active) p.chipSelectedBg else p.surfaceCard)
                        .border(
                            1.dp,
                            if (active) p.chipSelectedBorder else p.border,
                            RoundedCornerShape(999.dp),
                        )
                        .clickable { selected = section }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        section.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (active) p.chipSelectedText else p.secondaryText,
                    )
                }
            }
        }
        OutlinedTextField(
            value = sectionBody,
            onValueChange = { onEdit(selected, it) },
            modifier = Modifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodySmall,
            label = { Text("${selected.label} section") },
            minLines = 3,
            maxLines = 10,
        )
        Text(
            "Edits re-score locally after a short pause. Nothing leaves this device.",
            style = MaterialTheme.typography.labelSmall,
            color = p.secondaryText,
        )
    }
}

@Composable
private fun AtsPassedChecksRow(checks: List<AtsPassedCheck>) {
    val p = ApplyAllTheme.palette
    val green = Color(0xFF238636)
    var expanded by remember { mutableStateOf(false) }
    Surface(
        color = p.surfaceCard,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, p.border),
        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "✓ Passed Checks (${checks.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = p.primaryText,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (expanded) "Hide" else "Show",
                    style = MaterialTheme.typography.labelSmall,
                    color = p.secondaryText,
                )
            }
            if (expanded) {
                if (checks.isEmpty()) {
                    Text("No passed checks yet.", style = MaterialTheme.typography.bodySmall, color = p.secondaryText)
                } else {
                    checks.forEach { check ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("✓", color = green, style = MaterialTheme.typography.labelMedium)
                            Text(check.title, style = MaterialTheme.typography.bodySmall, color = p.primaryText)
                            if (check.detail.isNotBlank()) {
                                Text(
                                    "· ${check.detail}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = p.secondaryText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AtsTargetPicker(

    state: RadarUiState,
    onDismiss: () -> Unit,
    onPickListing: (String) -> Unit,
    onPickText: (String) -> Unit,
) {
    var jdText by remember { mutableStateOf("") }
    val jobs = remember(state.feed) { state.feed.take(30) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pick a target") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Paste a job description", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = jdText,
                    onValueChange = { jdText = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Paste the role text here") },
                    minLines = 3,
                    maxLines = 5,
                )
                Button(
                    onClick = { onPickText(jdText) },
                    enabled = jdText.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Use pasted text") }
                Text("Or pick a job from your feed", style = MaterialTheme.typography.titleSmall)
                if (jobs.isEmpty()) {
                    Text("No jobs in the feed yet.", style = MaterialTheme.typography.bodySmall)
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                        items(jobs, key = { it.listing.id }) { ranked ->
                            TextButton(
                                onClick = { onPickListing(ranked.listing.id) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(
                                        ranked.listing.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        ranked.listing.employer,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
