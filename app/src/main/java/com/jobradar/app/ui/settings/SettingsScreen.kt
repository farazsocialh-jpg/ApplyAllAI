package com.jobradar.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import com.jobradar.app.RadarNotifications
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.ThemeChoice
import com.jobradar.app.data.DemoData
import com.jobradar.app.ui.theme.LocalRadarColors

private val COMMON_TIMEZONES = listOf(
    "UTC", "Europe/Berlin", "Europe/London", "Europe/Lisbon", "America/New_York",
    "America/Chicago", "America/Los_Angeles", "America/Sao_Paulo", "Asia/Kolkata",
    "Asia/Singapore", "Asia/Tokyo", "Australia/Sydney", "Africa/Johannesburg",
)

/** Compact, searchable IANA zone list; blank query shows the current zone first. */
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
    val onboarding = state.onboarding
    val activity = LocalContext.current as? android.app.Activity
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

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { vm.closeSettings() }) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                }
                Text("Profile & settings", style = MaterialTheme.typography.titleMedium)
            }

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Theme", style = MaterialTheme.typography.titleMedium)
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
                    Text(
                        "Switches immediately; the choice is stored on this device.",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Timezone", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Quiet hours and follow-up nudges use this IANA zone: " +
                            RadarNotifications.quietHoursLabel(state.timezone),
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                    OutlinedTextField(
                        value = timezoneQuery,
                        onValueChange = { timezoneQuery = it },
                        label = { Text("Search IANA zones") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    timezoneMatches(state.timezone, timezoneQuery).forEach { zone ->
                        FilterChip(
                            selected = zone == state.timezone,
                            onClick = { vm.setTimezone(zone) },
                            label = { Text(zone) },
                        )
                    }
                    TextButton(onClick = { vm.setTimezone(java.time.ZoneId.systemDefault().id) }) {
                        Text("Use device zone (${java.time.ZoneId.systemDefault().id})")
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(Modifier.fillMaxWidth()) {
                        Text("Type scale", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Text("${(state.fontScale * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
                    }
                    Slider(
                        value = state.fontScale,
                        onValueChange = vm::setFontScale,
                        valueRange = 0.85f..1.3f,
                        steps = 8,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Account & Sync", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (state.apiAuthToken.isBlank()) "Status: Local-only (not signed in)"
                        else "Status: Signed in · server ${state.apiBaseUrl}",
                        style = MaterialTheme.typography.bodySmall,
                        color = extras.muted,
                    )
                    OutlinedTextField(
                        value = accountEmail,
                        onValueChange = { accountEmail = it },
                        label = { Text("Email") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = accountPassword,
                        onValueChange = { accountPassword = it },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = accountName,
                        onValueChange = { accountName = it },
                        label = { Text("Full name (for create account)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { vm.registerAccount(accountEmail, accountPassword, accountName) },
                            enabled = !state.authLoading,
                        ) { Text(if (state.authLoading) "Working…" else "Create Account") }
                        Button(
                            onClick = { vm.signInAccount(accountEmail, accountPassword) },
                            enabled = !state.authLoading,
                        ) { Text("Sign In") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.continueWithGoogle(activity) }) { Text("Continue with Google") }
                        OutlinedButton(
                            onClick = { vm.signOutAccount() },
                            enabled = !state.apiAuthToken.isBlank(),
                        ) { Text("Sign Out") }
                    }
                    val settingsMessage = state.message
                    if (!settingsMessage.isNullOrBlank()) {
                        Text(
                            settingsMessage + if (settingsMessage.contains("Could not reach", true))
                                " (server may be waking up from sleep)" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.muted,
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Backend import service", style = MaterialTheme.typography.titleMedium)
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
                        }) { Text("Use emulator default") }
                    }
                    OutlinedTextField(
                        value = apiToken,
                        onValueChange = { apiToken = it },
                        label = { Text("Bearer token (optional)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.setApiAuthToken(apiToken) }) { Text("Save token") }
                        OutlinedButton(onClick = {
                            vm.continueWithGoogle(activity)
                        }) { Text("Continue with Google") }
                    }
                    Text(
                        "Release builds only accept an https:// base URL; debug builds also allow http. " +
                            "With no reachable service, CV import falls back to pasted text or manual entry.",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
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
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("CV & Profile", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            cvLauncher.launch(arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "text/plain", "text/markdown"))
                        }) { Text("Upload / Replace CV") }
                        OutlinedButton(onClick = { vm.openTab(com.jobradar.app.data.RadarTab.CV_LAB) }) { Text("Open CV Lab") }
                        OutlinedButton(onClick = { vm.openProfileEditor() }) { Text("Edit Master Profile") }
                    }
                    Text(
                        "Edit Master Profile via CV Lab after confirming a profile.",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Trust gate", style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Show opt-in 'Plausible' listings",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = state.plausibleOptIn,
                            onCheckedChange = vm::setPlausibleOptIn,
                        )
                    }
                    Text(
                        "Quarantined, uncertain and closed listings never enter the feed; " +
                            "closed ones stay in the tracker history.",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Offline outbox", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${state.pendingOutbox} event(s) queued locally · appended with an event_id UUID, " +
                            "replayed after a restart, and deduplicated by the server once it exists.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "First mover threshold",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.muted,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "${(onboarding.firstMoverThreshold * 100).toInt()}%",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    Slider(
                        value = onboarding.firstMoverThreshold * 100f,
                        onValueChange = { value ->
                            vm.updateOnboarding { draft ->
                                draft.copy(
                                    firstMoverThreshold = (value / 100f).coerceIn(0.7f, 0.95f),
                                )
                            }
                        },
                        valueRange = 70f..95f,
                        steps = 24,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Quiet hours",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.muted,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = onboarding.quietHours,
                            onCheckedChange = { enabled ->
                                vm.updateOnboarding { draft -> draft.copy(quietHours = enabled) }
                            },
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Anonymous discovery", style = MaterialTheme.typography.titleMedium)
                    var shareDiscoveries by remember { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Share anonymous career-page discoveries",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = shareDiscoveries,
                            onCheckedChange = { shareDiscoveries = it },
                        )
                    }
                    Text(
                        "Reports only public ATS/career URLs. No CV or personal data is sent.",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Export", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(onClick = vm::exportData) { Text("Export JSON (profile + audit)") }
                    Text(
                        "Writes radar-export.json into this app's private files directory.",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Delete everything", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Removes the local outbox log, Master Profile, audit and preferences. " +
                            "Once the backend exists this becomes an authenticated multi-store deletion.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = { confirmDelete = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Delete local data", color = extras.danger) }
                }

                Text(
                    DemoData.DEMO_NOTICE,
                    style = MaterialTheme.typography.labelSmall,
                    color = extras.muted,
                )
                Text(
                    "Phase 6 · v0.3.0 · ${state.versions.size} immutable profile version(s) · " +
                        "${state.drafts.size} saved draft(s) · ${state.exports.size} export(s) on this device · " +
                        "no analytics, no third-party trackers.",
                    style = MaterialTheme.typography.labelSmall,
                    color = extras.muted,
                )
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
                    OutlinedTextField(
                        value = deletePhrase,
                        onValueChange = { deletePhrase = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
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
