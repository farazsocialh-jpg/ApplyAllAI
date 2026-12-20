package com.jobradar.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.LaunchedEffect
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.ThemeChoice
import com.jobradar.app.data.RadarTab
import com.jobradar.app.ui.theme.LocalRadarColors

private val COMMON_TIMEZONES = listOf(
    "UTC", "Europe/Berlin", "Europe/London", "Europe/Lisbon", "America/New_York",
    "America/Chicago", "America/Los_Angeles", "America/Sao_Paulo", "Asia/Kolkata",
    "Asia/Singapore", "Asia/Tokyo", "Australia/Sydney", "Africa/Johannesburg",
)

private fun timezoneMatches(current: String, query: String): List<String> {
    val available = java.time.ZoneId.getAvailableZoneIds()
    val trimmed = query.trim()
    if (trimmed.isBlank()) {
        return (listOf(current) + COMMON_TIMEZONES).filter { it in available }.distinct().take(5)
    }
    return available.asSequence()
        .filter { it.contains(trimmed, ignoreCase = true) }
        .sorted()
        .take(6)
        .toList()
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(state: RadarUiState, vm: RadarViewModel) {
    val extras = LocalRadarColors.current
    var confirmDelete by remember { mutableStateOf(false) }
    var deletePhrase by remember { mutableStateOf("") }
    var timezoneQuery by remember { mutableStateOf("") }
    var showTimezoneSheet by remember { mutableStateOf(false) }
    var themeExpanded by remember { mutableStateOf(false) }
    var devExpanded by remember { mutableStateOf(false) }
    var trustGate by remember { mutableStateOf(state.plausibleOptIn) }
    var anonymousDiscovery by remember { mutableStateOf(false) }
    var residence by remember(state.profile) { mutableStateOf(state.profile?.location ?: "") }
    var needsSponsorship by remember(state.profile) { mutableStateOf(state.profile?.needsSponsorship ?: false) }
    var holdsLicense by remember(state.profile) { mutableStateOf(state.profile?.holdsLicense ?: false) }
    var holdsClearance by remember(state.profile) { mutableStateOf(state.profile?.holdsClearance ?: false) }
    var salaryCurrency by remember(state.activePersona) { mutableStateOf(state.activePersona.salaryCurrency ?: "") }
    var preferredCountriesText by remember(state.activePersona) {
        mutableStateOf(state.activePersona.preferredCountries.joinToString(", "))
    }
    val onboarding = state.onboarding
    val context = LocalContext.current
    val cvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val resolver = context.contentResolver
        val name = uri.lastPathSegment?.substringAfterLast('/') ?: "cv"
        val mime = resolver.getType(uri)?.lowercase().orEmpty()
        val bytes = runCatching { resolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        if (bytes == null) return@rememberLauncherForActivityResult
        vm.importCvFile(bytes, name, mime)
    }

    BackHandler { vm.closeSettings() }

    val timezoneSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { vm.closeSettings() }) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                }
                Text("Settings", style = MaterialTheme.typography.titleMedium)
            }

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Section 1: Profile & CV
                SettingsGroup {
                    SettingsRow("Master Profile") { vm.openProfileEditor() }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsRow("Upload or Replace CV") {
                        cvLauncher.launch(arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "text/plain", "text/markdown"))
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsRow("Open Tailor CV") {
                        vm.openTab(RadarTab.CV_LAB)
                        vm.closeSettings()
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsRow("Export JSON") { vm.exportData() }
                }

                // Section 1b: Job preferences
                SettingsGroup {
                    Text("Job preferences", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = residence,
                        onValueChange = { residence = it },
                        label = { Text("Residence / location") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = {
                            val profile = state.profile ?: return@TextButton
                            val titles = state.activePersona.targetTitles
                            vm.saveMasterProfile(profile.copy(location = residence.trim()), titles)
                        }) { Text("Save residence") }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Needs visa sponsorship", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = needsSponsorship, onCheckedChange = {
                            needsSponsorship = it
                            val profile = state.profile ?: return@Switch
                            val titles = state.activePersona.targetTitles
                            vm.saveMasterProfile(profile.copy(needsSponsorship = it), titles)
                        })
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Holds work licence", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = holdsLicense, onCheckedChange = {
                            holdsLicense = it
                            val profile = state.profile ?: return@Switch
                            val titles = state.activePersona.targetTitles
                            vm.saveMasterProfile(profile.copy(holdsLicense = it), titles)
                        })
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Holds security clearance", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = holdsClearance, onCheckedChange = {
                            holdsClearance = it
                            val profile = state.profile ?: return@Switch
                            val titles = state.activePersona.targetTitles
                            vm.saveMasterProfile(profile.copy(holdsClearance = it), titles)
                        })
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text("Remote preference", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Any", "remote", "hybrid", "onsite").forEach { value ->
                            FilterChip(
                                selected = (value == "Any" && state.activePersona.workMode.isBlank()) || value.equals(state.activePersona.workMode, ignoreCase = true),
                                onClick = {
                                    vm.setWorkModeFilter(if (value == "Any") null else value)
                                },
                                label = { Text(value.replaceFirstChar { it.uppercase() }) },
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text("Job types", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Full-time", "Part-time", "Contract", "Fractional", "Internship").forEach { value ->
                            FilterChip(
                                selected = value in state.activePersona.employmentTypes,
                                onClick = {
                                    val current = state.activePersona.employmentTypes
                                    val updated = if (value in current) current - value else current + value
                                    vm.setEmploymentTypeFilter(updated.ifEmpty { null })
                                },
                                label = { Text(value) },
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    OutlinedTextField(
                        value = salaryCurrency,
                        onValueChange = { salaryCurrency = it },
                        label = { Text("Salary currency (ISO 4217)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = {
                            vm.setSalaryCurrency(salaryCurrency)
                            val profile = state.profile ?: return@TextButton
                            val titles = state.activePersona.targetTitles
                            vm.saveMasterProfile(profile, titles)
                        }) { Text("Save currency") }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    OutlinedTextField(
                        value = preferredCountriesText,
                        onValueChange = { preferredCountriesText = it },
                        label = { Text("Preferred countries (ISO codes, comma separated)") },
                        supportingText = {
                            Text("The first country is used when no location filter is set.")
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = {
                            val countries = preferredCountriesText.split(",")
                                .map { it.trim().uppercase() }
                                .filter { it.isNotBlank() }
                                .distinct()
                            vm.setPreferredCountries(countries)
                            val profile = state.profile ?: return@TextButton
                            val titles = state.activePersona.targetTitles
                            vm.saveMasterProfile(
                                profile.copy(persona = profile.persona.copy(preferredCountries = countries)),
                                titles,
                            )
                        }) { Text("Save countries") }
                    }
                }

                // Section 2: Preferences
                SettingsGroup {
                    SettingsRow("Theme: ${themeLabel(state.theme)}") { themeExpanded = !themeExpanded }
                    if (themeExpanded) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = state.theme == ThemeChoice.SWISS_LIGHT,
                                onClick = { vm.setTheme(ThemeChoice.SWISS_LIGHT) },
                                label = { Text("Swiss Light") },
                            )
                            FilterChip(
                                selected = state.theme == ThemeChoice.SYSTEM,
                                onClick = { vm.setTheme(ThemeChoice.SYSTEM) },
                                label = { Text("System") },
                            )
                            FilterChip(
                                selected = state.theme == ThemeChoice.OLED_DARK,
                                onClick = { vm.setTheme(ThemeChoice.OLED_DARK) },
                                label = { Text("OLED Dark") },
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(Modifier.padding(vertical = 8.dp)) {
                        Row(Modifier.fillMaxWidth()) {
                            Text("Type Scale", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Text("${(state.fontScale * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
                        }
                        Slider(
                            value = state.fontScale,
                            onValueChange = vm::setFontScale,
                            valueRange = 0.85f..1.3f,
                            steps = 8,
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsRow("Timezone: ${state.timezone}") { showTimezoneSheet = true }
                }

                // Section 3: Privacy & Advanced
                SettingsGroup {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Remote processing", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Allow tailoring, CV export, cover letters, research and settings sync to use the backend.",
                                style = MaterialTheme.typography.bodySmall,
                                color = extras.muted,
                            )
                        }
                        Switch(
                            checked = state.remoteProcessingConsent,
                            onCheckedChange = { vm.setRemoteProcessingConsent(it) },
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Trust Gate", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = trustGate, onCheckedChange = { trustGate = it; vm.setPlausibleOptIn(it) })
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Strict eligibility", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Hide jobs whose eligibility is unclear instead of showing them.",
                                style = MaterialTheme.typography.bodySmall,
                                color = extras.muted,
                            )
                        }
                        Switch(checked = state.strictEligibility, onCheckedChange = { vm.setStrictEligibility(it) })
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Anonymous Discovery", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = anonymousDiscovery, onCheckedChange = { anonymousDiscovery = it })
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsRow(if (devExpanded) "Developer ▾" else "Developer ▸") { devExpanded = !devExpanded }
                    if (devExpanded) {
                        Text(
                            "${state.pendingOutbox} event(s) queued locally",
                            style = MaterialTheme.typography.bodySmall,
                            color = extras.muted,
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("Delete Local Data", color = extras.danger)
                    }
                }
            }
        }
    }

    if (showTimezoneSheet) {
        ModalBottomSheet(onDismissRequest = { showTimezoneSheet = false }, sheetState = timezoneSheetState) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = timezoneQuery, onValueChange = { timezoneQuery = it }, label = { Text("Search IANA zones") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                timezoneMatches(state.timezone, timezoneQuery).forEach { zone ->
                    FilterChip(selected = zone == state.timezone, onClick = { vm.setTimezone(zone) }, label = { Text(zone) })
                }
                TextButton(onClick = { vm.setTimezone(java.time.ZoneId.systemDefault().id) }) {
                    Text("Use device zone (${java.time.ZoneId.systemDefault().id})")
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete local data?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This cannot be undone. Type DELETE to confirm.")
                    OutlinedTextField(value = deletePhrase, onValueChange = { deletePhrase = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        deletePhrase = ""
                        vm.deleteEverything()
                    },
                    enabled = deletePhrase == "DELETE",
                ) { Text("Delete", color = extras.danger) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false; deletePhrase = "" }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun SettingsGroup(content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
        }
    }
}

@Composable
private fun SettingsRow(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Start)
    }
}

private fun themeLabel(theme: ThemeChoice): String = when (theme) {
    ThemeChoice.SWISS_LIGHT -> "Swiss Light"
    ThemeChoice.SYSTEM -> "System"
    ThemeChoice.OLED_DARK -> "OLED Dark"
}
