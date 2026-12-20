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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.jobradar.app.OnboardingDraft
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.ui.theme.ApplyAllTheme

@Composable
fun OnboardingScreen(state: RadarUiState, vm: RadarViewModel) {
    val draft = state.onboarding
    val extras = ApplyAllTheme.extras
    androidx.activity.compose.BackHandler(enabled = draft.step >= 4) { backVisual(vm, draft.step) }

    val visualStep = if (draft.step < 4) 0 else 1

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "Step ${visualStep + 1} of 3 · ${if (visualStep == 0) "Upload your CV" else "Job Preferences"}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                repeat(3) { i ->
                    Box(
                        Modifier
                            .weight(1f)
                            .height(4.dp)
                            .background(
                                if (i <= visualStep) ApplyAllTheme.palette.accentPill else MaterialTheme.colorScheme.surfaceVariant,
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
                0 -> UploadCvStep(state, draft, vm)
                else -> JobPreferencesStep(draft, vm)
            }
            Box(Modifier.height(8.dp))
        }

        // Pinned bottom button
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            if (visualStep == 0 && draft.parseStatus == "done") {
                Button(
                    onClick = {
                        vm.prepareProfile()
                        vm.confirmProfile()
                        vm.goToStep(7)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ApplyAllTheme.palette.accentPill,
                        contentColor = ApplyAllTheme.palette.onAccentPill,
                    ),
                    shape = RoundedCornerShape(999.dp),
                ) { Text("Looks Good, Continue") }
            }
            if (visualStep == 1) {
                Button(
                    onClick = { vm.enterRadar() },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ApplyAllTheme.palette.accentPill,
                        contentColor = ApplyAllTheme.palette.onAccentPill,
                    ),
                    shape = RoundedCornerShape(999.dp),
                ) { Text("Start Matching Jobs") }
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
@OptIn(ExperimentalLayoutApi::class)
private fun UploadCvStep(state: RadarUiState, draft: OnboardingDraft, vm: RadarViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var showPaste by remember { mutableStateOf(false) }
    val extras = ApplyAllTheme.extras
    val borderColor = ApplyAllTheme.palette.border

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Upload your CV", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Text(
            "We extract your roles and skills to rank matches locally.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // Upload card
    Box(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                val stroke = 1.5.dp.toPx()
                val corner = 16.dp.toPx()
                val path = Path().apply {
                    addRoundRect(androidx.compose.ui.geometry.RoundRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height), androidx.compose.ui.geometry.CornerRadius(corner)))
                }
                drawPath(path, color = borderColor, style = Stroke(width = stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))))
            }
            .background(ApplyAllTheme.palette.surfaceCard, RoundedCornerShape(16.dp))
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
            colors = ButtonDefaults.buttonColors(
                containerColor = ApplyAllTheme.palette.accentPill,
                contentColor = ApplyAllTheme.palette.onAccentPill,
            ),
            shape = RoundedCornerShape(999.dp),
        ) { Text(if (draft.selectedFileName != null || draft.uploadedFileName.isNotBlank()) "Replace" else "Upload PDF or Word CV") }
    }

    val fileName = draft.selectedFileName ?: draft.uploadedFileName.takeIf { it.isNotBlank() }
    val parsing = draft.isParsing || draft.parseStatus == "parsing"
    if (parsing) {
        Text(draft.parseStageLabel.ifBlank { "Reading ${fileName ?: "CV"} on device…" }, style = MaterialTheme.typography.bodyMedium, color = extras.muted)
        val p = draft.parseProgress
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

    // Uploaded filename with green checkmark
    if (!parsing && draft.parseStatus == "done" && fileName != null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("✓", color = Color(0xFF238636), fontWeight = FontWeight.Bold)
            Text(fileName, style = MaterialTheme.typography.bodyMedium, color = extras.muted)
            TextButton(onClick = { /* replace via upload button above */ }) { Text("Replace") }
        }
    }

    // Inline Quick Check
    if (!parsing && draft.parseStatus == "done") {
        val review = draft.review
        val firstExp = review.experiences.firstOrNull()
        val roleTitle = firstExp?.title?.ifBlank { review.fullName } ?: review.fullName
        val company = firstExp?.employer ?: ""
        val location = firstExp?.let { "" } ?: ""
        val dates = firstExp?.dateRange ?: ""
        val subtitle = listOf(company, location, dates).filter { it.isNotBlank() }.joinToString(" · ")

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Quick Check", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Color(0xFFFFFFFF))
            // Role card
            QuickCheckCard(
                title = roleTitle.ifBlank { "Role" },
                subtitle = subtitle.ifBlank { "Company · Location · Dates" },
                onTitleChange = { v ->
                    vm.updateReview { cur ->
                        if (cur.experiences.isEmpty()) cur.copy(experiences = listOf(com.jobradar.app.data.ExperienceEntry(title = v)))
                        else cur.copy(experiences = cur.experiences.toMutableList().also { it[0] = it[0].copy(title = v) })
                    }
                },
            )
            // Company card
            QuickCheckCard(
                title = company.ifBlank { "Company" },
                subtitle = "Company · Location · Dates",
                onTitleChange = { v ->
                    vm.updateReview { cur ->
                        if (cur.experiences.isEmpty()) cur.copy(experiences = listOf(com.jobradar.app.data.ExperienceEntry(employer = v)))
                        else cur.copy(experiences = cur.experiences.toMutableList().also { it[0] = it[0].copy(employer = v) })
                    }
                },
            )

            // Top Skills Detected
            val skills = review.skills.split(",").map { it.trim() }.filter { it.isNotBlank() }
            var showAllSkills by remember { mutableStateOf(false) }
            Text("Top Skills Detected", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Color(0xFFFFFFFF))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val visible = if (showAllSkills) skills else skills.take(4)
                visible.forEach { skill ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xFF262C36),
                        border = androidx.compose.foundation.BorderStroke(1.5.dp, Color(0xFF58A6FF)),
                    ) {
                        Text(skill, color = Color(0xFFFFFFFF), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                }
                if (skills.size > 4) {
                    TextButton(onClick = { showAllSkills = !showAllSkills }) {
                        Text(if (showAllSkills) "Show less" else "+${skills.size - 4} more", color = Color(0xFF58A6FF), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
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
            colors = ButtonDefaults.buttonColors(
                containerColor = ApplyAllTheme.palette.accentPill,
                contentColor = ApplyAllTheme.palette.onAccentPill,
            ),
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
private fun QuickCheckCard(title: String, subtitle: String, onTitleChange: (String) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = ApplyAllTheme.palette.surfaceCard,
        border = androidx.compose.foundation.BorderStroke(1.dp, ApplyAllTheme.palette.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (editing) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = onTitleChange,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text(title, fontWeight = FontWeight.Bold, color = Color(0xFFFFFFFF))
                }
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color(0xFFD1D9E0))
            }
            TextButton(onClick = { editing = !editing }) { Text("✎", color = Color(0xFF58A6FF)) }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun JobPreferencesStep(draft: OnboardingDraft, vm: RadarViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Job Preferences", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Text(
            "Tailor your Matched feed. You can tweak these anytime in Filters.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // Target Roles chips
    val parsedTitles = remember(draft.review) {
        draft.review.experiences.map { it.title }.filter { it.isNotBlank() }.distinct()
    }
    val selectedTitles = remember(draft.targetTitles) {
        draft.targetTitles.split(",").map { it.trim() }.filter { it.isNotBlank() }.toMutableSet()
    }
    if (selectedTitles.isEmpty() && parsedTitles.isNotEmpty()) {
        selectedTitles.addAll(parsedTitles)
    }
    Text("Target Roles", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        (selectedTitles + parsedTitles).distinct().forEach { role ->
            val isSelected = role in selectedTitles
            FilterChip(
                selected = isSelected,
                onClick = {
                    if (isSelected) selectedTitles.remove(role) else selectedTitles.add(role)
                    vm.updateOnboarding { it.copy(targetTitles = selectedTitles.joinToString(", ")) }
                },
                label = { Text(role) },
                colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                    containerColor = ApplyAllTheme.palette.chipUnselectedBg,
                    labelColor = ApplyAllTheme.palette.chipUnselectedText,
                    selectedContainerColor = ApplyAllTheme.palette.chipSelectedBg,
                    selectedLabelColor = ApplyAllTheme.palette.chipSelectedText,
                ),
                border = androidx.compose.material3.FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = isSelected,
                    borderColor = ApplyAllTheme.palette.chipUnselectedBorder,
                    selectedBorderColor = ApplyAllTheme.palette.chipSelectedBorder,
                    borderWidth = 1.dp,
                    selectedBorderWidth = 1.5.dp,
                ),
            )
        }
        // + Add chip
        var showAdd by remember { mutableStateOf(false) }
        var newRole by remember { mutableStateOf("") }
        FilterChip(
            selected = false,
            onClick = { showAdd = true },
            label = { Text("+ Add") },
        )
        if (showAdd) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = newRole,
                    onValueChange = { newRole = it },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = {
                    if (newRole.isNotBlank()) {
                        selectedTitles.add(newRole.trim())
                        vm.updateOnboarding { it.copy(targetTitles = selectedTitles.joinToString(", ")) }
                        newRole = ""
                        showAdd = false
                    }
                }) { Text("Add") }
            }
        }
    }

    // Work mode
    Text("Work Mode (Select any)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        listOf("All", "Remote", "Hybrid", "On-site").forEach { mode ->
            val selectedModes = draft.workMode.split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet()
            val isSelected = if (mode == "All") selectedModes.isEmpty() || "All" in selectedModes else mode in selectedModes
            FilterChip(
                selected = isSelected,
                onClick = {
                    val next = com.jobradar.app.data.toggleWorkMode(selectedModes, mode)
                    vm.updateOnboarding { it.copy(workMode = if (next.isEmpty()) "All" else next.joinToString(", ")) }
                },
                label = { Text(mode) },
                colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                    containerColor = ApplyAllTheme.palette.chipUnselectedBg,
                    labelColor = ApplyAllTheme.palette.chipUnselectedText,
                    selectedContainerColor = ApplyAllTheme.palette.chipSelectedBg,
                    selectedLabelColor = ApplyAllTheme.palette.chipSelectedText,
                ),
                border = androidx.compose.material3.FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = isSelected,
                    borderColor = ApplyAllTheme.palette.chipUnselectedBorder,
                    selectedBorderColor = ApplyAllTheme.palette.chipSelectedBorder,
                    borderWidth = 1.dp,
                    selectedBorderWidth = 1.5.dp,
                ),
            )
        }
    }

    // Canonical location selection: type to open; empty query keeps dropdown closed.
    var locationQuery by remember(draft.location) { mutableStateOf("") }
    OutlinedTextField(
        value = locationQuery,
        onValueChange = { value ->
            locationQuery = value
            vm.updateOnboarding { it.copy(location = value) }
        },
        label = { Text("Location") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    if (locationQuery.trim().isNotEmpty()) {
        val suggestions = com.jobradar.app.data.DiscoveryClient.searchLocations(locationQuery)
        Column(Modifier.fillMaxWidth()) {
            suggestions.forEach { suggestion ->
                TextButton(
                    onClick = {
                        val (countries, cities) = if (suggestion.type == "city") {
                            com.jobradar.app.data.addLocationCity(
                                draft.selectedCountries,
                                draft.selectedCities,
                                suggestion.name,
                                suggestion.countryCode,
                            )
                        } else {
                            val nextCountries = (draft.selectedCountries + suggestion.code).distinct()
                            nextCountries to draft.selectedCities
                        }
                        val display = (cities + countries).joinToString(", ")
                        vm.updateOnboarding {
                            it.copy(
                                selectedCountries = countries,
                                selectedCities = cities,
                                location = display,
                            )
                        }
                        locationQuery = ""
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("${suggestion.name} (${suggestion.countryName})")
                }
            }
        }
    }

    // Selected location chips
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        draft.selectedCities.forEach { city ->
            val country = draft.selectedCountries.firstOrNull { c ->
                com.jobradar.app.data.DiscoveryClient.MAJOR_CITIES[c]?.contains(city) == true
            }.orEmpty()
            Surface(shape = RoundedCornerShape(999.dp), color = ApplyAllTheme.palette.chipSelectedBg) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(city, modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.labelSmall)
                    TextButton(onClick = {
                        val nextCities = draft.selectedCities - city
                        vm.updateOnboarding { it.copy(selectedCities = nextCities, location = (nextCities + draft.selectedCountries).joinToString(", ")) }
                    }) { Text("×") }
                }
            }
        }
        draft.selectedCountries.forEach { code ->
            val (nextCountries, nextCities) = com.jobradar.app.data.removeLocationCountry(draft.selectedCountries, draft.selectedCities, code)
            Surface(shape = RoundedCornerShape(999.dp), color = ApplyAllTheme.palette.chipUnselectedBg) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(code, modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.labelSmall)
                    TextButton(onClick = {
                        vm.updateOnboarding { it.copy(selectedCountries = nextCountries, selectedCities = nextCities, location = (nextCities + nextCountries).joinToString(", ")) }
                    }) { Text("×") }
                }
            }
        }
    }

    // Also include global remote roles toggle
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Also include global remote roles", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(
            checked = draft.includeGlobalRemote,
            onCheckedChange = { checked -> vm.updateOnboarding { it.copy(includeGlobalRemote = checked) } },
        )
    }

    // Salary
    val isQatar = draft.location.contains("Qatar", ignoreCase = true) ||
        draft.location.contains("Doha", ignoreCase = true)
    val currencyLabel = if (isQatar) "QAR / month" else "${draft.currency} / year"
    OutlinedTextField(
        value = draft.salaryFloor,
        onValueChange = { value -> vm.updateOnboarding { it.copy(salaryFloor = value.filter { c -> c.isDigit() }) } },
        label = { Text("Minimum salary ($currencyLabel)") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}
