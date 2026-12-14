package com.jobradar.app.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.jobradar.app.OnboardingDraft
import com.jobradar.app.data.CvParseMode
import com.jobradar.app.data.CvPipeline
import com.jobradar.app.data.ResumeNerParser
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.ui.theme.LocalRadarColors
import com.jobradar.app.ui.theme.SignalLime
import com.jobradar.app.ui.theme.MatteInk

private val stepTitles = listOf("Add your CV", "Quick Review", "Job Preferences")

@Composable
fun OnboardingScreen(state: RadarUiState, vm: RadarViewModel) {
    val draft = state.onboarding
    val extras = LocalRadarColors.current
    androidx.activity.compose.BackHandler(enabled = draft.step >= 4) { backVisual(vm, draft.step) }

    val visualStep = when (draft.step) {
        in 0..3 -> 0
        in 4..6 -> 1
        else -> 2
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text(
                "Step ${visualStep + 1} of 3 · ${stepTitles[visualStep]}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                repeat(3) { i ->
                    Box(
                        Modifier
                            .weight(1f)
                            .height(4.dp)
                            .background(
                                if (i <= visualStep) SignalLime else MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(999.dp),
                            ),
                    )
                }
            }
        }

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (visualStep) {
                0 -> AddCvStep(state, draft, vm)
                1 -> QuickReviewStep(draft, vm)
                else -> JobPreferencesStep(draft, vm)
            }
            Box(Modifier.height(4.dp))
        }

        if (visualStep == 2) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Button(
                    onClick = { vm.enterRadar() },
                    modifier = Modifier.fillMaxWidth(),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = SignalLime, contentColor = MatteInk),
                ) { Text("Start Finding Jobs") }
            }
        }
    }
}

private fun backVisual(vm: RadarViewModel, step: Int) {
    when {
        step in 4..6 -> vm.goToStep(2)
        step >= 7 -> vm.goToStep(4)
        else -> vm.backStep()
    }
}

@Composable
private fun AddCvStep(state: RadarUiState, draft: OnboardingDraft, vm: RadarViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var showPaste by remember { mutableStateOf(false) }
    val extras = LocalRadarColors.current

    StepTitle("Add your CV", "We'll auto-fill your profile in seconds.")

    val nerCapable = remember { ResumeNerParser.canRunOnDevice(context) }
    val nerReady = remember { ResumeNerParser.isModelReady(context) }
    val slmCapable = remember { CvPipeline.hasRamForSlm(context) }

    Text("Parsing mode", style = MaterialTheme.typography.labelLarge)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = draft.parseMode == CvParseMode.FAST,
            onClick = { vm.setCvParseMode(CvParseMode.FAST) },
            modifier = Modifier.weight(1f),
            label = {
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text("Fast (<0.3s)", style = MaterialTheme.typography.labelMedium)
                    Text("0 MB · All phones", style = MaterialTheme.typography.bodySmall)
                }
            },
        )
        FilterChip(
            selected = draft.parseMode == CvParseMode.ACCURATE,
            enabled = nerCapable,
            onClick = { vm.setCvParseMode(CvParseMode.ACCURATE) },
            modifier = Modifier.weight(1f),
            label = {
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text("Accurate", style = MaterialTheme.typography.labelMedium)
                    Text(
                        when {
                            !nerCapable -> "Needs 2 GB+ RAM"
                            nerReady -> "Ready · ~1s"
                            else -> "63 MB once"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
        )
        FilterChip(
            selected = draft.parseMode == CvParseMode.DEEP,
            enabled = slmCapable,
            onClick = { vm.setCvParseMode(CvParseMode.DEEP) },
            modifier = Modifier.weight(1f),
            label = {
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text("Deep", style = MaterialTheme.typography.labelMedium)
                    Text(
                        if (slmCapable) "Auto-repair" else "4 GB+ RAM",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
        )
    }

    // Dashed white card with upload button
    Box(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                val stroke = 1.5.dp.toPx()
                val corner = 16.dp.toPx()
                val path = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height), CornerRadius(corner))) }
                drawPath(path, color = Color(0xFFE2E2E7), style = Stroke(width = stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))))
            }
            .background(Color.White, RoundedCornerShape(16.dp))
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val resolver = context.contentResolver
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: "cv"
            val mime = resolver.getType(uri)?.lowercase().orEmpty()
            val allowed = mime in setOf(
                "application/pdf",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "text/plain", "text/markdown",
            ) || name.endsWith(".pdf", ignoreCase = true) || name.endsWith(".docx", ignoreCase = true) ||
                name.endsWith(".txt", ignoreCase = true) || name.endsWith(".md", ignoreCase = true)
            if (!allowed) {
                android.widget.Toast.makeText(context, "Use a PDF, DOCX, TXT or MD file.", android.widget.Toast.LENGTH_LONG).show()
                return@rememberLauncherForActivityResult
            }
            val bytes = runCatching { resolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            if (bytes == null) {
                android.widget.Toast.makeText(context, "Couldn't read file automatically — paste your CV text or enter details manually.", android.widget.Toast.LENGTH_LONG).show()
                return@rememberLauncherForActivityResult
            }
            vm.importCvFile(bytes, name, mime)
        }
        Button(
            onClick = { launcher.launch(arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "text/plain", "text/markdown")) },
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = SignalLime, contentColor = MatteInk),
            shape = RoundedCornerShape(999.dp),
        ) { Text(if (draft.selectedFileName != null) "Replace CV file" else "Upload PDF or Word CV") }
    }

    val fileName = draft.selectedFileName ?: draft.uploadedFileName.takeIf { it.isNotBlank() }
    val parsing = draft.isParsing || draft.parseStatus == "parsing"
    if (parsing) {
        Text(draft.parseStageLabel.ifBlank { "Reading ${fileName ?: "CV"} on device…" }, style = MaterialTheme.typography.bodyMedium, color = extras.muted)
        val p = draft.modelDownloadProgress
        if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
        else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    if (draft.parseStatus == "error") {
        Text(
            draft.parseError.ifBlank { "Couldn't read file automatically — paste your CV text or enter details manually." },
            style = MaterialTheme.typography.bodyMedium,
            color = extras.danger,
        )
    }
    if (!parsing && draft.parseStatus == "done" && fileName != null) {
        Text("✓ $fileName", style = MaterialTheme.typography.bodyMedium, color = extras.muted)
        val skillCount = draft.review.skills.split(",").count { it.isNotBlank() }
        Text(
            "Found: ${draft.review.fullName.ifBlank { "Profile" }} · " +
                "${draft.review.experiences.size} role(s) · $skillCount skill(s)",
            style = MaterialTheme.typography.bodySmall,
            color = extras.muted,
        )
    }
    if (draft.parseStatus == "done" && draft.step == 3) {
        Button(
            onClick = { vm.goToStep(4) },
            modifier = Modifier.fillMaxWidth(),
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = SignalLime, contentColor = MatteInk),
        ) { Text("Continue") }
    }

    // or divider
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f))
        Text("  or  ", style = MaterialTheme.typography.labelSmall, color = extras.muted)
        HorizontalDivider(Modifier.weight(1f))
    }

    OutlinedButton(
        onClick = { showPaste = !showPaste },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Paste CV text") }

    if (showPaste) {
        OutlinedTextField(
            value = draft.cvText,
            onValueChange = { value -> vm.updateOnboarding { it.copy(cvText = value, importSource = "pasted") } },
            label = { Text("Paste CV text") },
            modifier = Modifier.fillMaxWidth().height(180.dp),
        )
        Button(
            onClick = {
                if (draft.cvText.isBlank()) {
                    vm.update { it.copy(message = "Paste CV text first, or build the profile manually.") }
                } else {
                    vm.startParse()
                    vm.goToStep(4)
                }
            },
            modifier = Modifier.fillMaxWidth(),
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = SignalLime, contentColor = MatteInk),
        ) { Text("Parse text") }
    }

    TextButton(
        onClick = {
            vm.buildManually()
            vm.goToStep(4)
        },
    ) { Text("Enter details manually") }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun QuickReviewStep(draft: OnboardingDraft, vm: RadarViewModel) {
    val review = draft.review
    val extras = LocalRadarColors.current
    StepTitle("Quick Review", "Check the details we extracted.")

    val feedback = remember(draft.review) { vm.previewCvFeedback() }
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("CV Feedback", style = MaterialTheme.typography.titleSmall)
        Text("CV Score: ${feedback.score}/100", style = MaterialTheme.typography.headlineSmall)
        if (feedback.improvements.isEmpty()) {
            Text(
                "No blocking issues found in this pass.",
                style = MaterialTheme.typography.bodySmall,
                color = extras.muted,
            )
        } else {
            feedback.improvements.forEach { improvement ->
                Text("• $improvement", style = MaterialTheme.typography.bodySmall, color = extras.muted)
            }
        }
    }

    if (draft.ocrPages.isNotEmpty()) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(extras.warningBg, RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Some text came from OCR", style = MaterialTheme.typography.titleSmall, color = extras.warning)
            Text(
                "Page(s) ${draft.ocrPages.joinToString(", ")}. " +
                    "${draft.ocrLowConfidenceLines} line(s) are below 70% recognition confidence. " +
                    "Check the name, employer and date fields below.",
                style = MaterialTheme.typography.bodySmall,
                color = extras.muted,
            )
        }
    }

    if (draft.provenance.isNotEmpty()) {
        var showEvidence by remember(draft.provenance) { mutableStateOf(false) }
        TextButton(onClick = { showEvidence = !showEvidence }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Text(if (showEvidence) "Hide parse evidence" else "Show parse evidence")
        }
        if (showEvidence) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                draft.provenance.take(24).forEach { entry ->
                    val page = entry.page?.let { " · page $it" }.orEmpty()
                    val section = entry.section.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                    Text(
                        "${entry.field} · ${entry.pass} · ${entry.origin.name.lowercase()}$page$section",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                }
            }
        }
        if (draft.diagnostics.isNotEmpty()) {
            draft.diagnostics.take(3).forEach { line ->
                Text(line, style = MaterialTheme.typography.labelSmall, color = extras.muted)
            }
        }
    }

    OutlinedTextField(
        value = review.fullName,
        onValueChange = { value -> vm.updateReview { it.copy(fullName = value) } },
        label = { Text("Name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )

    OutlinedTextField(
        value = review.skills,
        onValueChange = { value -> vm.updateReview { it.copy(skills = value) } },
        label = { Text("Skills (comma separated)") },
        modifier = Modifier.fillMaxWidth(),
    )

    if (review.skills.isNotBlank()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            review.skills.split(",").map { it.trim() }.filter { it.isNotBlank() }.forEach { skill ->
                FilterChip(selected = true, onClick = {}, label = { Text(skill) })
            }
        }
    }

    // Current role (first experience)
    val currentRole = review.experiences.firstOrNull()?.title ?: ""
    OutlinedTextField(
        value = currentRole,
        onValueChange = { value ->
            vm.updateReview { current ->
                if (current.experiences.isEmpty()) {
                    current.copy(experiences = listOf(com.jobradar.app.data.ExperienceEntry(title = value)))
                } else {
                    current.copy(experiences = current.experiences.toMutableList().also { it[0] = it[0].copy(title = value) })
                }
            }
        },
        label = { Text("Current role") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )

    Text(
        "Experience: ${review.experiences.size} role(s)",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Button(
        onClick = {
            vm.prepareProfile()
            vm.confirmProfile()
            vm.goToStep(7)
        },
        modifier = Modifier.fillMaxWidth(),
        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = SignalLime, contentColor = MatteInk),
    ) { Text("Continue") }
}

@Composable
private fun JobPreferencesStep(draft: OnboardingDraft, vm: RadarViewModel) {
    StepTitle("Job Preferences", "Tell us what you're looking for.")

    OutlinedTextField(
        value = draft.targetTitles,
        onValueChange = { value -> vm.updateOnboarding { it.copy(targetTitles = value) } },
        label = { Text("Target role(s)") },
        modifier = Modifier.fillMaxWidth(),
    )

    ChipRow("Work mode", listOf("Remote", "Hybrid", "On-site"), selectedValue = draft.workMode) { value ->
        vm.updateOnboarding { it.copy(workMode = value) }
    }

    OutlinedTextField(
        value = draft.location,
        onValueChange = { value -> vm.updateOnboarding { it.copy(location = value) } },
        label = { Text("Location") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )

    OutlinedTextField(
        value = draft.salaryFloor,
        onValueChange = { value -> vm.updateOnboarding { it.copy(salaryFloor = value.filter { c -> c.isDigit() }) } },
        label = { Text("Minimum salary (${draft.currency} / year)") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun StepTitle(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.headlineLarge)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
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

private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}