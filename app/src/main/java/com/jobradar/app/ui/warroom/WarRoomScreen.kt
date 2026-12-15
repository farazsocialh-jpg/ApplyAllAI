package com.jobradar.app.ui.warroom

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import com.jobradar.app.ui.theme.LocalRadarColors
import com.jobradar.app.ui.theme.MonoTextStyle
import androidx.compose.ui.unit.dp
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.ApplicationEntity
import com.jobradar.app.data.ContactVerification
import com.jobradar.app.data.HiringContactEntity
import com.jobradar.app.data.InboxSignalEntity
import com.jobradar.app.data.InboxSignalStatus
import com.jobradar.app.data.RadarUiState
import com.jobradar.core.fractional.ConflictVerdict
import com.jobradar.core.fractional.FractionalEngine
import com.jobradar.core.fractional.FractionalEngagement
import com.jobradar.core.warroom.ApplicationStage
import com.jobradar.core.warroom.WarRoomTransitions
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WarRoomScreen(state: RadarUiState, vm: RadarViewModel) {
    val context = LocalContext.current
    var filter by remember { mutableStateOf("All") }
    var selectedAppId by remember { mutableStateOf<String?>(null) }
    var capacityExpanded by remember { mutableStateOf(false) }
    var budgetHours by remember { mutableFloatStateOf(40f) }
    var engagementHours by remember { mutableFloatStateOf(10f) }

    val filtered = state.applications.filter { app ->
        val stage = ApplicationStage.fromStored(app.stage)
        when (filter) {
            "All" -> true
            "Saved" -> app.jobId in state.saved
            "Applied" -> app.stage == ApplicationStage.APPLIED.name
            "Interview" -> app.stage == ApplicationStage.INTERVIEW.name || app.stage == ApplicationStage.ASSESSMENT.name || app.stage == ApplicationStage.FINAL_INTERVIEW.name
            "Offer" -> app.stage == ApplicationStage.OFFER.name || app.stage == ApplicationStage.NEGOTIATION.name
            else -> true
        }
    }

    var toolsOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Tracker", style = androidx.compose.material3.MaterialTheme.typography.headlineSmall)
            IconButton(onClick = { toolsOpen = true }) {
                Icon(Icons.Filled.Settings, contentDescription = "Tools")
            }
        }

        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SummaryCell("Saved", state.saved.size, Modifier.weight(1f))
            SummaryCell("Applied", state.applied.size, Modifier.weight(1f))
            SummaryCell("Interview", state.applications.count { it.stage == com.jobradar.core.warroom.ApplicationStage.INTERVIEW.name || it.stage == com.jobradar.core.warroom.ApplicationStage.ASSESSMENT.name || it.stage == com.jobradar.core.warroom.ApplicationStage.FINAL_INTERVIEW.name }, Modifier.weight(1f))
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

        LazyRow(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(listOf("All", "Saved", "Applied", "Interview", "Offer")) { f ->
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

    if (toolsOpen) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { toolsOpen = false }, sheetState = sheetState) {
            Column(Modifier.padding(16.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Tools", style = androidx.compose.material3.MaterialTheme.typography.headlineSmall)
                com.jobradar.app.ui.intel.IntelScreen(state, vm, embedded = true)
                FractionalCapacityCard(
                    expanded = capacityExpanded,
                    onToggle = { capacityExpanded = !capacityExpanded },
                    budgetHours = budgetHours,
                    onBudgetChange = { budgetHours = it },
                    engagementHours = engagementHours,
                    onEngagementChange = { engagementHours = it },
                )
                WeeklyTimeBlockGrid()
                NetIncomeSimulatorCard()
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
    val stage = com.jobradar.core.warroom.ApplicationStage.fromStored(app.stage)
    val badge = if (app.nextFollowUpAt != null) "${stage?.label ?: app.stage} · ${formatFollowUp(app.nextFollowUpAt)}" else (stage?.label ?: app.stage)
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.material3.MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(app.employer, style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            Text(app.jobTitle, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
            Box(
                Modifier
                    .background(com.jobradar.app.ui.theme.SignalLime.copy(alpha = 0.18f), androidx.compose.foundation.shape.RoundedCornerShape(999.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) { Text(badge, style = androidx.compose.material3.MaterialTheme.typography.labelSmall, color = com.jobradar.app.ui.theme.MatteInk) }
        }
    }
}

@Composable
private fun WeeklyTimeBlockGrid() {
    val extras = LocalRadarColors.current
    val days = listOf("Mon","Tue","Wed","Thu","Fri")
    // simple deterministic block model (no new state persistence needed)
    val blocks = remember { mutableStateOf(days.associateWith { mutableListOf("09:00-11:00 Focus", "14:00-16:00 Interviews") }) }
    Card(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp), elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Mon–Fri weekly time-block grid", style = androidx.compose.material3.MaterialTheme.typography.titleSmall)
            days.forEach { day ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(day, style = MonoTextStyle, modifier = Modifier.width(44.dp))
                    Text(blocks.value[day]?.joinToString(" · ") ?: "—", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                }
            }
            // conflict review card
            val conflict = blocks.value.values.flatten().groupingBy { it }.eachCount().any { it.value > 1 }
            val msg = if (conflict) "Conflict: overlapping blocks detected. Resolve before committing." else "No conflicts detected."
            Text(msg, style = androidx.compose.material3.MaterialTheme.typography.labelSmall, color = if (conflict) extras.warning else androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun NetIncomeSimulatorCard() {
    var rate by remember { mutableStateOf("80") }
    var hours by remember { mutableStateOf("20") }
    var tax by remember { mutableStateOf("25") }
    val gross = (rate.toDoubleOrNull() ?: 0.0) * (hours.toDoubleOrNull() ?: 0.0) * 4.3
    val net = gross * (1.0 - ((tax.toDoubleOrNull() ?: 0.0) / 100.0))
    Card(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp), elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Net Income Simulator", style = androidx.compose.material3.MaterialTheme.typography.titleSmall)
            OutlinedTextField(value = rate, onValueChange = { rate = it }, label = { Text("Hourly rate") }, singleLine = true)
            OutlinedTextField(value = hours, onValueChange = { hours = it }, label = { Text("Hours / week") }, singleLine = true)
            OutlinedTextField(value = tax, onValueChange = { tax = it }, label = { Text("Tax %") }, singleLine = true)
            Text("Est. monthly net: ${"%,.0f".format(net)}", style = MonoTextStyle)
            Text("Estimate only; excludes expenses/benefits.", style = androidx.compose.material3.MaterialTheme.typography.labelSmall, color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun FractionalCapacityCard(
    expanded: Boolean,
    onToggle: () -> Unit,
    budgetHours: Float,
    onBudgetChange: (Float) -> Unit,
    engagementHours: Float,
    onEngagementChange: (Float) -> Unit,
) {
    val extras = LocalRadarColors.current
    var exclusiveClause by remember { mutableStateOf(false) }
    var conflictIndustry by remember { mutableStateOf("") }
    val summary = FractionalEngine.capacity(
        budgetHours = budgetHours.toDouble(),
        engagements = listOf(
            FractionalEngagement(
                id = "active",
                clientName = "Active fractional work",
                weeklyHours = engagementHours.toDouble(),
            ),
        ),
    )
    // Single-field simulation: the entered industry stands in for the product
    // overlap too, so the three-state conflict engine is visible in the card.
    val conflict = FractionalEngine.reviewConflict(
        candidate = FractionalEngagement(
            id = "candidate",
            clientName = "Candidate client",
            weeklyHours = engagementHours.toDouble(),
            industry = conflictIndustry,
            product = conflictIndustry,
            exclusive = exclusiveClause,
        ),
        active = if (engagementHours > 0f && conflictIndustry.isNotBlank()) {
            listOf(
                FractionalEngagement(
                    id = "active",
                    clientName = "Active fractional work",
                    weeklyHours = engagementHours.toDouble(),
                    industry = conflictIndustry,
                    product = conflictIndustry,
                ),
            )
        } else {
            emptyList()
        },
    )
    val remaining = (summary.remainingHours * 10).roundToInt() / 10.0
    val committed = (summary.bufferedCommittedHours * 10).roundToInt() / 10.0
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            androidx.compose.material3.MaterialTheme.colorScheme.outline,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Fractional Capacity (15% buffer)",
                    style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                )
                TextButton(onClick = onToggle) { Text(if (expanded) "Hide" else "Adjust") }
            }
            Text(
                "Remaining: $remaining hrs/wk",
                style = MonoTextStyle,
                color = if (summary.overCapacity) {
                    extras.warning
                } else {
                    androidx.compose.material3.MaterialTheme.colorScheme.onSurface
                },
            )
            Text(
                "Committed with buffer: $committed hrs/wk",
                style = MonoTextStyle,
                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (expanded) {
                Text(
                    "Weekly budget · ${budgetHours.roundToInt()} h",
                    style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                )
                Slider(
                    value = budgetHours,
                    onValueChange = onBudgetChange,
                    valueRange = 0f..60f,
                    steps = 11,
                )
                Text(
                    "Active engagement hours · ${engagementHours.roundToInt()} h",
                    style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                )
                Slider(
                    value = engagementHours,
                    onValueChange = onEngagementChange,
                    valueRange = 0f..60f,
                    steps = 11,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Exclusive client clause",
                        style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = exclusiveClause,
                        onCheckedChange = { exclusiveClause = it },
                    )
                }
                OutlinedTextField(
                    value = conflictIndustry,
                    onValueChange = { conflictIndustry = it },
                    label = { Text("Industry") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                val conflictColor = if (conflict == ConflictVerdict.NO_CONFLICT) {
                    androidx.compose.material3.MaterialTheme.colorScheme.onSurface
                } else {
                    extras.warning
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (conflict == ConflictVerdict.NO_CONFLICT) {
                            Icons.Filled.CheckCircle
                        } else {
                            Icons.Filled.Warning
                        },
                        contentDescription = null,
                        tint = conflictColor,
                    )
                    Text(
                        conflict.label,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = conflictColor,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                Text(
                    "Not legal advice",
                    style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                )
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

    // Inside Track contact form state.
    var contactName by remember(app.applicationId) { mutableStateOf("") }
    var contactRole by remember(app.applicationId) { mutableStateOf("") }
    var contactEmail by remember(app.applicationId) { mutableStateOf("") }
    var contactVerification by remember(app.applicationId) {
        mutableStateOf(ContactVerification.PUBLIC_VERIFIED)
    }
    var contactCatchAll by remember(app.applicationId) { mutableStateOf(false) }
    var contactSource by remember(app.applicationId) { mutableStateOf("") }
    var researchDomain by remember(app.applicationId) { mutableStateOf("") }
    var researchName by remember(app.applicationId) { mutableStateOf("") }
    var researchRole by remember(app.applicationId) { mutableStateOf("") }

    LazyColumn(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("Application Detail", style = androidx.compose.material3.MaterialTheme.typography.headlineSmall) }

        // Stage stepper
        item {
            Text("Stage Stepper", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            val currentStage = ApplicationStage.fromStored(app.stage)
            Text("Current: ${currentStage?.label ?: app.stage}")
            val allowed = if (currentStage != null) WarRoomTransitions.allowedTransitions(currentStage) else emptySet()
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(allowed.toList()) { next ->
                    AssistChip(onClick = { vm.transitionApplication(app.applicationId, next, null) }, label = { Text(next.label) })
                }
            }
        }

        // Evidence vault
        item {
            Text("Evidence Vault", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            val snapshot = state.snapshot(app.snapshotId)
            if (snapshot != null) {
                Text(
                    "Snapshot frozen ${formatEventTime(snapshot.createdAt)} · v${snapshot.jobVersion}",
                    style = MonoTextStyle,
                )
            } else if (app.snapshotId != null) {
                Text("Snapshot recorded · details unavailable")
            } else {
                Text("No frozen snapshot")
            }
            if (app.applyUrl != null) {
                Text(app.applyUrl, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
            }
        }

        // Inside Track: hiring contacts and opt-in inbox signals.
        item {
            Text("Inside Track", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Settings, contentDescription = null)
                    Text(
                        "Email intelligence (opt-in)",
                        modifier = Modifier.padding(start = 8.dp),
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                    )
                }
                Switch(
                    checked = state.emailIntelEnabled,
                    onCheckedChange = { vm.setEmailIntelEnabled(it) },
                )
            }
            if (!state.emailIntelEnabled) {
                Text(
                    "Off by default. Inbox signals are stored as suggestions and never move a stage until you confirm.",
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                )
            }

            val allContacts = state.contactsByApp[app.applicationId] ?: emptyList()
            val visibleContacts = allContacts.filter { contact ->
                when (state.contactRoleFilter) {
                    "All" -> true
                    "Other" -> listOf("recruit", "talent", "hiring", "engineer", "manager")
                        .none { it in contact.roleTitle.lowercase() }
                    else -> contact.roleTitle.contains(state.contactRoleFilter, ignoreCase = true)
                }
            }
            Text(
                "Hiring team · ${visibleContacts.size} contact(s)",
                style = MonoTextStyle,
                modifier = Modifier.padding(top = 8.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("All", "Recruiter", "Hiring Manager", "Engineer", "Other").forEach { role ->
                    FilterChip(
                        selected = state.contactRoleFilter == role,
                        onClick = { vm.setContactRoleFilter(role) },
                        label = { Text(role) },
                    )
                }
            }

            if (visibleContacts.isEmpty()) {
                Text(
                    "No contacts yet. Add the recruiter or hiring manager you are talking to.",
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                )
            }
            visibleContacts.forEach { contact ->
                ContactRow(contact)
            }

            Text(
                "Reveal Hiring Team",
                style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 8.dp),
            )
            OutlinedTextField(
                value = researchDomain,
                onValueChange = { researchDomain = it },
                label = { Text("Company domain (e.g. acme.com)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = researchName,
                onValueChange = { researchName = it },
                label = { Text("Contact name (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = researchRole,
                onValueChange = { researchRole = it },
                label = { Text("Contact role (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    vm.revealHiringTeam(app.applicationId, researchDomain, researchName, researchRole)
                },
                enabled = state.apiAuthToken.isNotBlank() && researchDomain.isNotBlank(),
            ) { Text("Reveal Hiring Team") }
            Text(
                if (state.apiAuthToken.isNotBlank()) {
                    "The backend verifies the contact and only reports the evidence level it can prove."
                } else {
                    "Sign in to use live Inside Track research."
                },
                style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
            )

            Text(
                "Add Contact",
                style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 8.dp),
            )
            OutlinedTextField(
                value = contactName,
                onValueChange = { contactName = it },
                label = { Text("Name") },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = contactRole,
                onValueChange = { contactRole = it },
                label = { Text("Role / title") },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = contactEmail,
                onValueChange = { contactEmail = it },
                label = { Text("Email") },
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(ContactVerification.PUBLIC_VERIFIED, ContactVerification.PATTERN_INFERRED).forEach { v ->
                    FilterChip(
                        selected = contactVerification == v,
                        onClick = { contactVerification = v },
                        label = { Text(v.replace("_", " ").lowercase().replaceFirstChar { it.uppercase() }) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(ContactVerification.SMTP_DELIVERABLE, ContactVerification.UNKNOWN).forEach { v ->
                    FilterChip(
                        selected = contactVerification == v,
                        onClick = { contactVerification = v },
                        label = { Text(v.replace("_", " ").lowercase().replaceFirstChar { it.uppercase() }) },
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = contactCatchAll,
                    onCheckedChange = { contactCatchAll = it },
                )
                Text(
                    "Catch-all domain",
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                )
            }
            OutlinedTextField(
                value = contactSource,
                onValueChange = { contactSource = it },
                label = { Text("Source note (where this came from)") },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = {
                vm.addHiringContact(
                    app.applicationId,
                    contactName,
                    contactRole,
                    contactEmail,
                    contactVerification,
                    contactCatchAll,
                    contactSource,
                )
                contactName = ""
                contactRole = ""
                contactEmail = ""
                contactCatchAll = false
                contactSource = ""
            }) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Text("Add Contact", modifier = Modifier.padding(start = 8.dp))
            }

            val pendingSignals = (state.signalsByApp[app.applicationId] ?: emptyList())
                .filter { it.status == InboxSignalStatus.PENDING }
            if (pendingSignals.isNotEmpty()) {
                Text(
                    "Pending inbox signals · ${pendingSignals.size}",
                    style = MonoTextStyle,
                    modifier = Modifier.padding(top = 8.dp),
                )
                pendingSignals.forEach { signal ->
                    InboxSignalCard(
                        signal = signal,
                        onConfirm = { vm.confirmInboxSignalStage(signal.signalId) },
                        onDismiss = { vm.dismissInboxSignal(signal.signalId) },
                    )
                }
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
@Composable
private fun ContactRow(contact: HiringContactEntity) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            androidx.compose.material3.MaterialTheme.colorScheme.outline,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    contact.name.ifBlank { "Unnamed contact" },
                    style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                )
                ContactBadge(contact.verification)
            }
            if (contact.roleTitle.isNotBlank()) {
                Text(
                    contact.roleTitle,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                )
            }
            Text(contact.email, style = MonoTextStyle)
            if (contact.catchAllDomain) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Warning, contentDescription = null)
                    Text(
                        "Catch-all domain — this address may not reach a person",
                        modifier = Modifier.padding(start = 8.dp),
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (contact.sourceNote.isNotBlank()) {
                Text(
                    contact.sourceNote,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                )
            }
            Text(formatEventTime(contact.createdAt), style = MonoTextStyle)
        }
    }
}

@Composable
private fun ContactBadge(verification: String) {
    Card(
        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            androidx.compose.material3.MaterialTheme.colorScheme.outline,
        ),
    ) {
        Text(
            verification.replace("_", " "),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
private fun InboxSignalCard(
    signal: InboxSignalEntity,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            androidx.compose.material3.MaterialTheme.colorScheme.outline,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                signal.subjectSummary,
                style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
            )
            Text(
                "${signal.senderDomain} · ${signal.kind} → ${signal.suggestedStage}",
                style = MonoTextStyle,
            )
            Text(formatEventTime(signal.createdAt), style = MonoTextStyle)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onConfirm) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null)
                    Text("Confirm Stage Update", modifier = Modifier.padding(start = 8.dp))
                }
                TextButton(onClick = onDismiss) { Text("Dismiss") }
            }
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

@Composable
private fun SummaryCell(label: String, count: Int, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.material3.MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$count", style = androidx.compose.material3.MaterialTheme.typography.headlineSmall)
            Text(label, style = androidx.compose.material3.MaterialTheme.typography.labelSmall)
        }
    }
}
