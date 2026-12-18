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
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.LaunchedEffect
import com.jobradar.app.RadarUiState
import com.jobradar.app.data.PhaseIntelligenceClient
import com.jobradar.app.data.PhaseOutcome
import com.jobradar.app.RadarViewModel
import com.jobradar.app.ThemeChoice
import com.jobradar.app.data.RadarTab
import com.jobradar.app.ui.theme.LocalRadarColors
import com.jobradar.app.ui.theme.SignalLime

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
    var apiUrl by remember(state.apiBaseUrl) { mutableStateOf(state.apiBaseUrl) }
    var apiToken by remember(state.apiAuthToken) { mutableStateOf(state.apiAuthToken) }
    var boardSlug by remember { mutableStateOf("") }
    var accountEmail by remember { mutableStateOf("") }
    var accountPassword by remember { mutableStateOf("") }
    var accountName by remember { mutableStateOf("") }
    var timezoneQuery by remember { mutableStateOf("") }
    var showSignInSheet by remember { mutableStateOf(false) }
    var showTimezoneSheet by remember { mutableStateOf(false) }
    var createAccountMode by remember { mutableStateOf(false) }
    var themeExpanded by remember { mutableStateOf(false) }
    var devExpanded by remember { mutableStateOf(false) }
    var trustGate by remember { mutableStateOf(state.plausibleOptIn) }
    var phaseSourceCount by remember { mutableStateOf<Int?>(null) }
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
    val activity = LocalContext.current as? android.app.Activity
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        val prefs = context.getSharedPreferences("radar", android.content.Context.MODE_PRIVATE)
        val allowHttp = com.jobradar.app.data.CvImportClient.isDebuggable(context)
        when (val r = PhaseIntelligenceClient.sourceRegistry(prefs, allowHttp)) {
            is PhaseOutcome.Ok -> phaseSourceCount = r.value
            is PhaseOutcome.Error -> Unit
        }
    }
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

    val signInSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                phaseSourceCount?.let { Text("Source registry: $it", style = MaterialTheme.typography.bodySmall) }
            }

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Top account banner
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(Icons.Filled.AccountCircle, contentDescription = null)
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (state.apiAuthToken.isBlank()) "Guest" else "Signed in",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                if (state.apiAuthToken.isBlank()) "Local-only · tap Sign In to sync" else state.apiBaseUrl,
                                style = MaterialTheme.typography.bodySmall,
                                color = extras.muted,
                            )
                        }
                        if (state.apiAuthToken.isBlank()) {
                            Button(
                                onClick = { showSignInSheet = true },
                                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                    containerColor = SignalLime,
                                    contentColor = androidx.compose.ui.graphics.Color(0xFF1B2B05),
                                ),
                            ) { Text("Sign In") }
                        } else {
                            OutlinedButton(onClick = { vm.signOutAccount() }) { Text("Sign Out") }
                        }
                    }
                }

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
                    SettingsRow(if (devExpanded) "Developer & Server ▾" else "Developer & Server ▸") { devExpanded = !devExpanded }
                    if (devExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = apiUrl,
                                onValueChange = { apiUrl = it },
                                label = { Text("API base URL") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { vm.setApiBaseUrl(apiUrl) }) { Text("Save URL") }
                                TextButton(onClick = {
                                    apiUrl = com.jobradar.app.data.CvImportClient.DEFAULT_BASE_URL
                                    vm.setApiBaseUrl(apiUrl)
                                }) { Text("Use default") }
                            }
                            OutlinedTextField(
                                value = apiToken,
                                onValueChange = { apiToken = it },
                                label = { Text("Bearer token (optional)") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedButton(onClick = { vm.setApiAuthToken(apiToken) }) { Text("Save token") }
                            OutlinedTextField(
                                value = boardSlug,
                                onValueChange = { boardSlug = it },
                                label = { Text("Board slug") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = { vm.syncLiveBoard("greenhouse", boardSlug) },
                                enabled = boardSlug.isNotBlank() && !state.discoveryInFlight,
                            ) { Text(if (state.discoveryInFlight) "Scanning…" else "Scan Greenhouse") }
                            Text(
                                "${state.pendingOutbox} event(s) queued locally",
                                style = MaterialTheme.typography.bodySmall,
                                color = extras.muted,
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("Delete Local Data", color = extras.danger)
                    }
                }
            }
        }
    }

    if (showSignInSheet) {
        ModalBottomSheet(onDismissRequest = { showSignInSheet = false }, sheetState = signInSheetState) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(selected = !createAccountMode, onClick = { createAccountMode = false }, shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)) { Text("Sign In") }
                    SegmentedButton(selected = createAccountMode, onClick = { createAccountMode = true }, shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)) { Text("Create Account") }
                }
                OutlinedTextField(value = accountEmail, onValueChange = { accountEmail = it }, label = { Text("Email") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = accountPassword, onValueChange = { accountPassword = it }, label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                if (createAccountMode) {
                    OutlinedTextField(value = accountName, onValueChange = { accountName = it }, label = { Text("Full name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                Button(
                    onClick = {
                        if (createAccountMode) vm.registerAccount(accountEmail, accountPassword, accountName)
                        else vm.signInAccount(accountEmail, accountPassword)
                    },
                    enabled = !state.authLoading,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (state.authLoading) "Working…" else if (createAccountMode) "Create Account" else "Sign In") }
                OutlinedButton(onClick = { vm.continueWithGoogle(activity) }, modifier = Modifier.fillMaxWidth()) { Text("Continue with Google") }
                val settingsMessage = state.message
                if (!settingsMessage.isNullOrBlank()) {
                    Text(settingsMessage, style = MaterialTheme.typography.labelSmall, color = extras.muted)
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
