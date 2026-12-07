package com.jobradar.app.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.jobradar.app.OnboardingDraft
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.DemoData
import com.jobradar.app.data.EducationEntry
import com.jobradar.app.data.ExperienceEntry
import com.jobradar.app.ui.audit.AuditRadarChart
import com.jobradar.app.ui.feed.MatchDnaStrip
import com.jobradar.app.ui.theme.LocalRadarColors
import com.jobradar.app.ui.theme.SignalLime
import com.jobradar.core.audit.AuditPillar

private val stepTitles = listOf(
    "Welcome",
    "Account",
    "CV Import",
    "Parse & Diagnose",
    "Structured Review",
    "Suggested Persona",
    "Baseline Audit",
    "Preferences",
    "Notifications",
    "Billing",
    "Radar",
)

@Composable
fun OnboardingScreen(state: RadarUiState, vm: RadarViewModel) {
    val draft = state.onboarding
    val extras = LocalRadarColors.current
    androidx.activity.compose.BackHandler(enabled = draft.step > 0) { vm.backStep() }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Step ${draft.step + 1} of ${stepTitles.size} · ${stepTitles[draft.step]}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
            LinearProgressIndicator(
                progress = { (draft.step + 1) / stepTitles.size.toFloat() },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(3.dp),
                color = SignalLime,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (draft.step) {
                0 -> WelcomeStep()
                1 -> AccountStep(draft, vm)
                2 -> CvImportStep(state, draft, vm)
                3 -> ParseDiagnoseStep(draft, vm)
                4 -> ReviewStep(draft, vm)
                5 -> PersonaSuggestionStep(state, draft, vm)
                6 -> AuditStep(state)
                7 -> PreferencesStep(draft, vm)
                8 -> NotificationsStep(draft, vm)
                9 -> BillingStep(vm)
                else -> InitialFeedStep(state)
            }
            Box(Modifier.height(4.dp))
        }

        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (draft.step > 0 && draft.parseStatus != "parsing") {
                TextButton(onClick = vm::backStep) { Text("Back") }
            }
            Button(
                onClick = vm::next,
                enabled = vm.canContinue(),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    when (draft.step) {
                        0 -> "Start"
                        2 -> "Parse & diagnose"
                        3 -> "Review extracted profile"
                        4 -> "Suggest persona"
                        5 -> "Confirm & run audit"
                        7 -> "Open radar"
                        8 -> "Enter radar"
                        else -> "Continue"
                    },
                )
            }
        }
    }
}

@Composable
private fun StepTitle(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.headlineLarge)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun WelcomeStep() {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Broad discovery. No fabricated listings.", style = MaterialTheme.typography.displayMedium)
        Text(
            "APPLYALLAI reads public ATS feeds and sitemaps, checks every listing's " +
                "trust evidence, and ranks what is actually worth your time.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Promise("3D trust evidence", "Employer legitimacy, listing authenticity and recruitment activity are shown for every job.")
        Promise("Explainable CV audit", "Five deterministic pillars; every deduction has a stated reason.")
        Promise("User-controlled outreach", "Nothing is sent on your behalf. No auto-applications, no inferred 'Applied'.")
        Promise("Honest about state", "Empty feeds stay empty. Demo fixtures are labelled as demo.")
    }
}

@Composable
private fun Promise(title: String, body: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier
                .padding(top = 6.dp)
                .background(SignalLime, RoundedCornerShape(999.dp))
                .padding(4.dp),
        )
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AccountStep(draft: OnboardingDraft, vm: RadarViewModel) {
    StepTitle("Create your account", "Local-first account. Passwords are hashed with Argon2id server-side; this increment keeps nothing on a server yet.")
    OutlinedTextField(
        value = draft.fullName,
        onValueChange = { value -> vm.updateOnboarding { it.copy(fullName = value) } },
        label = { Text("Full name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = draft.email,
        onValueChange = { value -> vm.updateOnboarding { it.copy(email = value) } },
        label = { Text("Email") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = draft.password,
        onValueChange = { value -> vm.updateOnboarding { it.copy(password = value) } },
        label = { Text("Password (8+ characters)") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
    )
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    OutlinedButton(
        onClick = { vm.continueWithGoogle(activity) },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Continue with Google") }
    Text(
        "Google Sign-In uses AndroidX Credential Manager and exchanges the ID token with " +
            "the same backend account as email and password.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun CvImportStep(state: RadarUiState, draft: OnboardingDraft, vm: RadarViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val extras = LocalRadarColors.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val resolver = context.contentResolver
        val name = uri.lastPathSegment?.substringAfterLast('/') ?: "cv"
        val mime = resolver.getType(uri)?.lowercase().orEmpty()
        val allowed = mime in setOf(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "text/plain", "text/markdown",
        ) || name.endsWith(".pdf", ignoreCase = true) ||
            name.endsWith(".docx", ignoreCase = true) ||
            name.endsWith(".txt", ignoreCase = true) ||
            name.endsWith(".md", ignoreCase = true)
        if (!allowed) {
            android.widget.Toast.makeText(
                context,
                "Use a PDF, DOCX, TXT or MD file.",
                android.widget.Toast.LENGTH_LONG,
            ).show()
            return@rememberLauncherForActivityResult
        }
        val bytes = runCatching {
            resolver.openInputStream(uri)?.use { stream -> stream.readBytes() }
        }.getOrNull()
        if (bytes == null) {
            android.widget.Toast.makeText(
                context,
                "That file could not be read. Paste the CV text instead.",
                android.widget.Toast.LENGTH_LONG,
            ).show()
            return@rememberLauncherForActivityResult
        }
        vm.importCvFile(bytes, name, mime)
    }

    StepTitle(
        "Import your career history",
        "Upload a CV for real backend parsing, paste text for local parsing, or enter details manually. " +
            "No role, city, salary or sample text is pre-filled.",
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {
                launcher.launch(
                    arrayOf(
                        "application/pdf",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        "text/plain", "text/markdown",
                    ),
                )
            },
        ) { Text("Upload PDF / DOCX") }
        OutlinedButton(onClick = vm::loadSample) { Text("Load sample") }
    }
    TextButton(onClick = vm::buildManually) { Text("Build manually instead") }
    OutlinedTextField(
        value = draft.cvText,
        onValueChange = { value -> vm.updateOnboarding { it.copy(cvText = value, importSource = "pasted") } },
        label = { Text("Paste CV text") },
        supportingText = { Text("Section headings such as Experience and Education improve the local parse.") },
        modifier = Modifier.fillMaxWidth().height(240.dp),
    )
    if (draft.uploadedFileName.isNotBlank()) {
        Text("Selected file: ${draft.uploadedFileName}", style = MaterialTheme.typography.labelSmall, color = extras.muted)
    }
    Text(
        "Import service: ${state.apiBaseUrl} · configure this in Settings. " +
            "If the service is offline, paste text or build manually; no fake parse stage is shown.",
        style = MaterialTheme.typography.labelSmall,
        color = extras.muted,
    )
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ChipRow(
    label: String,
    options: List<String>,
    multi: Boolean = false,
    selected: Set<String> = emptySet(),
    selectedValue: String? = null,
    onSelect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            options.forEach { option ->
                FilterChip(
                    selected = if (multi) option in selected else option == selectedValue,
                    onClick = { onSelect(option) },
                    label = { Text(option) },
                )
            }
        }
    }
}

@Composable
private fun ParseDiagnoseStep(draft: OnboardingDraft, vm: RadarViewModel) {
    val extras = LocalRadarColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val retryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val resolver = context.contentResolver
        val name = uri.lastPathSegment?.substringAfterLast('/') ?: "cv"
        val mime = resolver.getType(uri)?.lowercase().orEmpty()
        val bytes = runCatching { resolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        if (bytes == null) return@rememberLauncherForActivityResult
        vm.importCvFile(bytes, name, mime)
    }
    StepTitle(
        "Parse & diagnose",
        "Real parser status only. No timed progress bar and no invented stages; " +
            "diagnostics tell you exactly what the parser could and could not see.",
    )
    when (draft.parseStatus) {
        "parsing" -> Text(
            "Uploading and parsing: ${draft.parseStageLabel.ifBlank { "contacting the import service" }}",
            style = MaterialTheme.typography.bodyMedium,
        )
        "error" -> {
            val importError = draft.parseError
            Text(
                if (importError.startsWith("Import failed", ignoreCase = true)) importError
                else "Import failed: $importError",
                style = MaterialTheme.typography.bodyMedium,
                color = extras.danger,
            )
            Text(
                "You can still paste CV text and parse it locally, or enter the profile manually.",
                style = MaterialTheme.typography.labelSmall,
                color = extras.muted,
            )
        }
        "done" -> Text("Complete: ${draft.parseStageLabel}", style = MaterialTheme.typography.bodyMedium)
        else -> Text("Nothing has been parsed yet. Go back and import or paste a CV.", style = MaterialTheme.typography.bodyMedium)
    }
    if (draft.backendStatus.isNotBlank()) {
        Text("Backend status: ${draft.backendStatus}", style = MaterialTheme.typography.labelSmall, color = extras.muted)
    }
    if (draft.backendStage.isNotBlank()) {
        Text("Backend stage: ${draft.backendStage}", style = MaterialTheme.typography.labelSmall, color = extras.muted)
    }
    if (draft.parseStatus == "parsing") {
        OutlinedButton(onClick = vm::cancelParse) { Text("Cancel import") }
    }
    draft.diagnostics.forEach { line ->
        Text("• $line", style = MaterialTheme.typography.labelSmall, color = extras.muted)
    }
    // Fallback UX for failed/unavailable backend import.
    OutlinedButton(
        onClick = {
            retryLauncher.launch(
                arrayOf(
                    "application/pdf",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "text/plain", "text/markdown",
                ),
            )
        },
        enabled = draft.parseStatus != "parsing",
    ) { Text(if (draft.parseStatus == "parsing") "Retrying…" else "Retry backend import") }
    Text(
        "Server may take up to 60s to wake up",
        style = MaterialTheme.typography.labelSmall,
        color = extras.muted,
    )
    OutlinedTextField(
        value = draft.cvText,
        onValueChange = { value -> vm.updateOnboarding { it.copy(cvText = value, importSource = "pasted") } },
        label = { Text("Paste CV text here") },
        minLines = 4,
        modifier = Modifier.fillMaxWidth(),
    )
    FilledTonalButton(
        onClick = vm::startParse,
        enabled = draft.cvText.isNotBlank() && draft.parseStatus != "parsing",
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = Color(0xFF141416),
            contentColor = Color(0xFFA3E635),
        ),
    ) { Text("Parse pasted text locally") }
    OutlinedButton(
        onClick = { vm.buildManually(); vm.goToStep(4) },
    ) { Text("Enter details manually") }
    Text(
        "Pasted text cannot reveal scanned pages or scrambled columns; use the self-checks in Structured Review.",
        style = MaterialTheme.typography.labelSmall,
        color = extras.muted,
    )
}

@Composable
private fun PersonaSuggestionStep(state: RadarUiState, draft: OnboardingDraft, vm: RadarViewModel) {
    val extras = LocalRadarColors.current
    StepTitle(
        "Suggested persona",
        "Inferred from confirmed roles, location and explicit currency clues. " +
            "Nothing is pre-filled from a hardcoded developer/city template.",
    )
    state.profile?.let { profile ->
        Text(
            "Based on ${profile.experiences.size} dated role(s), ${profile.bullets.size} bullet(s) " +
                "and ${profile.skills.size} confirmed skill(s).",
            style = MaterialTheme.typography.labelSmall,
            color = extras.muted,
        )
    }
    OutlinedTextField(
        value = draft.targetTitles,
        onValueChange = { value -> vm.updateOnboarding { it.copy(targetTitles = value) } },
        label = { Text("Target titles (comma separated)") },
        modifier = Modifier.fillMaxWidth(),
    )
    ChipRow("Seniority", listOf("Junior", "Mid", "Senior", "Staff", "Lead"), selectedValue = draft.seniority) { value ->
        vm.updateOnboarding { it.copy(seniority = value) }
    }
    OutlinedTextField(
        value = draft.location,
        onValueChange = { value -> vm.updateOnboarding { it.copy(location = value) } },
        label = { Text("Location") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    ChipRow("Work mode", listOf("Remote", "Hybrid", "On-site"), selectedValue = draft.workMode) { value ->
        vm.updateOnboarding { it.copy(workMode = value) }
    }
    ChipRow(
        "Employment type",
        listOf("Full-Time", "Fractional"),
        multi = true,
        selected = draft.employmentTypes,
    ) { value ->
        val next = if (value in draft.employmentTypes) draft.employmentTypes - value else draft.employmentTypes + value
        vm.updateOnboarding { it.copy(employmentTypes = next) }
    }
    OutlinedTextField(
        value = draft.salaryFloor,
        onValueChange = { value -> vm.updateOnboarding { it.copy(salaryFloor = value.filter { c -> c.isDigit() }) } },
        label = { Text("Salary floor (${draft.currency} / year)") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        if (draft.currencyAssumed) {
            "Currency is an assumption (${draft.currency}) because no currency symbol was found."
        } else {
            "Currency ${draft.currency} was inferred from a symbol in your CV."
        },
        style = MaterialTheme.typography.labelSmall,
        color = extras.muted,
    )
    OutlinedTextField(
        value = draft.exclusions,
        onValueChange = { value -> vm.updateOnboarding { it.copy(exclusions = value) } },
        label = { Text("Hard exclusions (employers, industries, keywords)") },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ReviewStep(draft: OnboardingDraft, vm: RadarViewModel) {
    val review = draft.review
    StepTitle(
        "Structured profile review",
        "Every value here is provenance=user-confirmed. Nothing is a raw header line, and no " +
            "skill or metric is added unless it came from your CV or your answer.",
    )
    draft.diagnostics.forEach { line ->
        Text("• $line", style = MaterialTheme.typography.labelSmall, color = LocalRadarColors.current.muted)
    }
    OutlinedTextField(
        value = review.fullName,
        onValueChange = { value -> vm.updateReview { it.copy(fullName = value) } },
        label = { Text("Full name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = review.contactEmail,
        onValueChange = { value -> vm.updateReview { it.copy(contactEmail = value) } },
        label = { Text("Contact email") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = review.phone,
        onValueChange = { value -> vm.updateReview { it.copy(phone = value) } },
        label = { Text("Phone") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = review.location,
        onValueChange = { value -> vm.updateReview { it.copy(location = value) } },
        label = { Text("Location") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = review.linkedinUrl,
        onValueChange = { value -> vm.updateReview { it.copy(linkedinUrl = value) } },
        label = { Text("LinkedIn URL") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = review.summary,
        onValueChange = { value -> vm.updateReview { it.copy(summary = value) } },
        label = { Text("Professional summary") },
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = review.skills,
        onValueChange = { value -> vm.updateReview { it.copy(skills = value) } },
        label = { Text("Normalised skills (comma separated)") },
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = review.languages,
        onValueChange = { value -> vm.updateReview { it.copy(languages = value) } },
        label = { Text("Languages (comma separated)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = review.extraSkills,
        onValueChange = { value -> vm.updateReview { it.copy(extraSkills = value) } },
        label = { Text("Skills to add (comma separated)") },
        supportingText = { Text("Add skills the parser cannot infer from your bullets.") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )

    Text("Experience", style = MaterialTheme.typography.titleMedium)
    Text(
        "Dated roles drive the Live Market Fit recency and the chronology check. Month format: YYYY-MM.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    review.experiences.forEachIndexed { index, entry ->
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = entry.employer,
                    onValueChange = { value ->
                        vm.updateReview { current ->
                            current.copy(
                                experiences = current.experiences.toMutableList().also { list ->
                                    list[index] = list[index].copy(employer = value)
                                },
                            )
                        }
                    },
                    label = { Text("Employer") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = entry.title,
                    onValueChange = { value ->
                        vm.updateReview { current ->
                            current.copy(
                                experiences = current.experiences.toMutableList().also { list ->
                                    list[index] = list[index].copy(title = value)
                                },
                            )
                        }
                    },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = entry.startYm,
                    onValueChange = { value ->
                        vm.updateReview { current ->
                            current.copy(
                                experiences = current.experiences.toMutableList().also { list ->
                                    list[index] = list[index].copy(startYm = value)
                                },
                            )
                        }
                    },
                    label = { Text("Start YYYY-MM") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = entry.endYm,
                    onValueChange = { value ->
                        vm.updateReview { current ->
                            current.copy(
                                experiences = current.experiences.toMutableList().also { list ->
                                    list[index] = list[index].copy(endYm = value)
                                },
                            )
                        }
                    },
                    label = { Text("End YYYY-MM") },
                    supportingText = { Text("Blank = current") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        vm.updateReview { current ->
                            current.copy(
                                experiences = current.experiences.toMutableList().also { it.removeAt(index) },
                            )
                        }
                    },
                ) { Text("Remove") }
            }
        }
    }
    TextButton(
        onClick = { vm.updateReview { it.copy(experiences = it.experiences + ExperienceEntry()) } },
    ) { Text("Add experience") }

    Text("Education", style = MaterialTheme.typography.titleMedium)
    review.education.forEachIndexed { index, entry ->
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = entry.institution,
                    onValueChange = { value ->
                        vm.updateReview { current ->
                            current.copy(
                                education = current.education.toMutableList().also { list ->
                                    list[index] = list[index].copy(institution = value)
                                },
                            )
                        }
                    },
                    label = { Text("Institution") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = entry.credential,
                    onValueChange = { value ->
                        vm.updateReview { current ->
                            current.copy(
                                education = current.education.toMutableList().also { list ->
                                    list[index] = list[index].copy(credential = value)
                                },
                            )
                        }
                    },
                    label = { Text("Credential") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = entry.startYm,
                    onValueChange = { value ->
                        vm.updateReview { current ->
                            current.copy(
                                education = current.education.toMutableList().also { list ->
                                    list[index] = list[index].copy(startYm = value)
                                },
                            )
                        }
                    },
                    label = { Text("Start YYYY-MM") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = entry.endYm,
                    onValueChange = { value ->
                        vm.updateReview { current ->
                            current.copy(
                                education = current.education.toMutableList().also { list ->
                                    list[index] = list[index].copy(endYm = value)
                                },
                            )
                        }
                    },
                    label = { Text("End YYYY-MM") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        vm.updateReview { current ->
                            current.copy(
                                education = current.education.toMutableList().also { it.removeAt(index) },
                            )
                        }
                    },
                ) { Text("Remove") }
            }
        }
    }
    TextButton(
        onClick = { vm.updateReview { it.copy(education = it.education + EducationEntry()) } },
    ) { Text("Add education") }

    OutlinedTextField(
        value = review.certifications,
        onValueChange = { value -> vm.updateReview { it.copy(certifications = value) } },
        label = { Text("Certifications (comma separated)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = review.projects,
        onValueChange = { value -> vm.updateReview { it.copy(projects = value) } },
        label = { Text("Projects (comma separated)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )

    Text("Bullets", style = MaterialTheme.typography.titleMedium)
    review.bullets.forEachIndexed { index, bullet ->
        OutlinedTextField(
            value = bullet,
            onValueChange = { value ->
                vm.updateReview { current ->
                    current.copy(bullets = current.bullets.toMutableList().also { it[index] = value })
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    var newBullet by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = newBullet,
            onValueChange = { newBullet = it },
            label = { Text("Add a bullet") },
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = {
                if (newBullet.isNotBlank()) {
                    val text = newBullet
                    vm.updateReview { it.copy(bullets = it.bullets + text) }
                    newBullet = ""
                }
            },
        ) { Text("Add") }
    }

    Text("Hard gates", style = MaterialTheme.typography.titleMedium)
    Toggle("I need visa sponsorship", review.needsSponsorship) { value ->
        vm.updateReview { it.copy(needsSponsorship = value) }
    }
    Toggle("I hold the licences my target roles require", review.holdsLicense) { value ->
        vm.updateReview { it.copy(holdsLicense = value) }
    }
    Toggle("I hold a current security clearance", review.holdsClearance) { value ->
        vm.updateReview { it.copy(holdsClearance = value) }
    }

    Text("ATS self-check", style = MaterialTheme.typography.titleMedium)
    Toggle("PDF is scanned / image-only", review.scannedPdf) { value ->
        vm.updateReview { it.copy(scannedPdf = value) }
    }
    Toggle("Multi-column layout may scramble", review.scrambledColumns) { value ->
        vm.updateReview { it.copy(scrambledColumns = value) }
    }
    Toggle("Contact info is missing from the CV", review.missingContact) { value ->
        vm.updateReview { it.copy(missingContact = value) }
    }
    Stepper("Non-standard section headers", review.nonStandardHeaders) { value ->
        vm.updateReview { it.copy(nonStandardHeaders = value) }
    }

    Text("Hygiene", style = MaterialTheme.typography.titleMedium)
    Stepper("Inconsistent date formats", review.inconsistentDates) { value ->
        vm.updateReview { it.copy(inconsistentDates = value) }
    }
    Stepper("Broken links", review.brokenLinks) { value ->
        vm.updateReview { it.copy(brokenLinks = value) }
    }
    Stepper("Duplicate entries", review.duplicates) { value ->
        vm.updateReview { it.copy(duplicates = value) }
    }
    Stepper("Spelling errors", review.spellingErrors) { value ->
        vm.updateReview { it.copy(spellingErrors = value) }
    }
    Text(
        "These counts are the ones a pasted-text parse cannot see, so you report them directly.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ConfirmStep(state: RadarUiState) {
    val profile = state.profile
    StepTitle("Confirm Master Profile v1", "Confirming freezes ProfileVersion v1. Tailored variants later are children of this version and never change it.")
    if (profile == null) {
        Text("Confirm your review first.", style = MaterialTheme.typography.bodyMedium)
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(profile.fullName, style = MaterialTheme.typography.titleLarge)
                Text(
                    profile.persona.targetTitles.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                "${profile.bullets.size} bullets",
                style = MaterialTheme.typography.labelLarge,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("Skills extracted", style = MaterialTheme.typography.labelLarge)
        Text(profile.skills.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        Text(
            "This profile is immutable once confirmed; the original CV text stays untouched on this device.",
            style = MaterialTheme.typography.labelSmall,
            color = LocalRadarColors.current.muted,
        )
    }
}

@Composable
private fun AuditStep(state: RadarUiState) {
    val audit = state.audit ?: return
    val extras = LocalRadarColors.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
            Text("${audit.displayedTotal}", style = MaterialTheme.typography.displayLarge)
            Text("of 100", style = MaterialTheme.typography.labelSmall, color = extras.muted)
        }
        Column(Modifier.weight(1f)) {
            Text(audit.band.label, style = MaterialTheme.typography.titleLarge)
            Text(
                "Product diagnostic only — not an employer ATS guarantee.",
                style = MaterialTheme.typography.labelSmall,
                color = extras.muted,
            )
        }
    }
    AuditRadarChart(audit.pillars)
    audit.pillars.forEach { pillar ->
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth()) {
                Text(pillar.pillar.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text("${pillar.rounded}/${pillar.max}", style = MaterialTheme.typography.labelLarge)
            }
            if (pillar.deductions.isEmpty()) {
                val clean = if (pillar.pillar == AuditPillar.ATS_PARSEABILITY) {
                    "No self-check deductions."
                } else {
                    "Full marks."
                }
                Text(
                    clean,
                    style = MaterialTheme.typography.labelSmall,
                    color = extras.success,
                )
            } else {
                pillar.deductions.forEach { deduction ->
                    Text(
                        "−${deduction.points.toInt()} · ${deduction.reason}",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                }
            }
        }
    }
    MatchDnaStrip(
        com.jobradar.core.match.MatchDna(
            skills = audit.pillar(AuditPillar.LIVE_MARKET_FIT).score / 20.0,
            experience = audit.pillar(AuditPillar.QUANTIFIABLE_IMPACT).score / 30.0,
            domain = audit.pillar(AuditPillar.LANGUAGE_AND_CLARITY).score / 15.0,
        ),
    )
}

@Composable
private fun PreferencesStep(draft: OnboardingDraft, vm: RadarViewModel) {
    StepTitle("Preferences", "Set alert threshold and quiet hours. Email/inbox intelligence stays off by default.")
    Text("First-Mover alert threshold: ${(draft.firstMoverThreshold * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
    Slider(
        value = draft.firstMoverThreshold,
        onValueChange = { value -> vm.updateOnboarding { it.copy(firstMoverThreshold = value.coerceIn(0.7f, 0.95f)) } },
        valueRange = 0.7f..0.95f,
    )
    Toggle("Quiet hours", draft.quietHours) { value -> vm.updateOnboarding { it.copy(quietHours = value) } }
    Toggle("Email intelligence is off", draft.emailIntelOff) { value -> vm.updateOnboarding { it.copy(emailIntelOff = value) } }
}

@Composable
private fun NotificationsStep(draft: OnboardingDraft, vm: RadarViewModel) {
    StepTitle("Notifications (Step 9)", "Opt in to alerts. POST_NOTIFICATIONS permission is requested when enabled.")
    Toggle("Enable notifications", draft.notifications) { value -> vm.setNotifications(value) }
    Text("Categories: First-Mover Alerts, Follow-Up Nudges, Interview Reminders, Sync Status.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("Quiet hours: ${if (draft.quietHours) "22:00–07:00" else "off"} (set in Preferences).", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun BillingStep(vm: RadarViewModel) {
    StepTitle("Billing (Step 10)", "Optional Google Play Billing verification hook.")
    Text("Premium unlock uses Play Billing; verification calls POST /api/v1/billing/verify-play.", style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = { vm.verifyPlayBilling("pending-purchase-token") }) { Text("Verify Play purchase (hook)") }
    Text("No purchase is made in this build; this wires the verification call.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun InitialFeedStep(state: RadarUiState) {
    StepTitle("Initial radar", "Ranked with hard gates first, then the calibrated blend. Demo listings are labelled as demo.")
    if (state.feed.isEmpty()) {
        Text(
            "No listings are visible yet. The radar stays empty rather than inventing jobs for you.",
            style = MaterialTheme.typography.bodyMedium,
        )
    } else {
        state.feed.take(3).forEach { ranked ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${ranked.percent}% · ${ranked.listing.title}", style = MaterialTheme.typography.titleMedium)
                Text(
                    "${ranked.listing.employer} · ${ranked.trust.status.label} · ${ranked.whyMatch}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    Text(
        DemoData.DEMO_NOTICE,
        style = MaterialTheme.typography.labelSmall,
        color = LocalRadarColors.current.muted,
    )
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Stepper(label: String, value: Int, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = { onChange((value - 1).coerceAtLeast(0)) }, enabled = value > 0) { Text("−") }
        Text("$value", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        TextButton(onClick = { onChange((value + 1).coerceAtMost(20)) }) { Text("+") }
    }
}
