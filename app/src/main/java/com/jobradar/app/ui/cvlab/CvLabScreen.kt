package com.jobradar.app.ui.cvlab

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.jobradar.app.RadarUiState
import com.jobradar.app.exportCv
import com.jobradar.app.renderCvPreview
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.FixCardState
import com.jobradar.app.data.IssueStatus
import com.jobradar.app.ui.audit.AuditRadarChart
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import com.jobradar.app.ui.theme.ApplyAllTheme
import com.jobradar.app.ui.pdf.PdfPagePreview
import com.jobradar.core.cvlab.FixIssue
import com.jobradar.core.cvlab.FixKind
import com.jobradar.core.cvlab.SkillProficiency
import com.jobradar.core.templates.AtsTemplateStudio
import com.jobradar.core.templates.FindingSeverity

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun CvLabScreen(state: RadarUiState, vm: RadarViewModel) {
    val audit = state.audit
    val profile = state.profile
    val extras = ApplyAllTheme.extras
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(profile, state.selectedTemplate) {
        if (state.previewPdfPath == null) vm.renderCvPreview(state.selectedTemplate)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val resolver = context.contentResolver
        val name = uri.lastPathSegment?.substringAfterLast('/') ?: "cv"
        val mime = resolver.getType(uri)?.lowercase().orEmpty()
        val bytes = runCatching { resolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        if (bytes == null) return@rememberLauncherForActivityResult
        vm.importCvFile(bytes, name, mime)
    }

    if (audit == null || profile == null) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("CV Lab", style = MaterialTheme.typography.displayMedium)
            Text(
                "Confirm your Master Profile first. The lab needs an immutable ProfileVersion to propose child edits.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            androidx.compose.material3.OutlinedButton(onClick = {
                launcher.launch(arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "text/plain", "text/markdown"))
            }) { Text("Upload / Replace CV") }
        }
        return
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Tailor CV", style = MaterialTheme.typography.displayMedium)
                val openJob = state.feed.firstOrNull { it.listing.id == state.openJobId }?.listing
                    ?: state.liveListings.firstOrNull { it.id == state.openJobId }
                if (openJob != null) {
                    Box(
                        Modifier
                            .padding(top = 4.dp)
                            .background(ApplyAllTheme.palette.chipSelectedBg, RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    ) { Text("${openJob.employer} · ${openJob.title}", style = MaterialTheme.typography.labelSmall, color = ApplyAllTheme.palette.chipSelectedText) }
                }
            }
            androidx.compose.material3.IconButton(onClick = { vm.openSettings() }) {
                androidx.compose.material3.Icon(
                    Icons.Filled.Settings,
                    contentDescription = "Profile & settings",
                )
            }
        }

        val onboarding = state.onboarding
        if (onboarding.ocrPages.isNotEmpty() || onboarding.provenance.isNotEmpty()) {
            Surface(
                color = com.jobradar.app.ui.theme.ApplyAllTheme.extras.warningBg,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (onboarding.ocrPages.isNotEmpty()) {
                        Text("Some text came from OCR", style = MaterialTheme.typography.titleSmall, color = com.jobradar.app.ui.theme.ApplyAllTheme.extras.warning)
                        Text(
                            "Page(s) ${onboarding.ocrPages.joinToString(", ")}. " +
                                "${onboarding.ocrLowConfidenceLines} line(s) below 70% recognition confidence.",
                            style = MaterialTheme.typography.bodySmall,
                            color = com.jobradar.app.ui.theme.ApplyAllTheme.extras.muted,
                        )
                    }
                    if (onboarding.provenance.isNotEmpty()) {
                        var showEvidence by remember(onboarding.provenance) { mutableStateOf(false) }
                        TextButton(onClick = { showEvidence = !showEvidence }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                            Text(if (showEvidence) "Hide parse evidence" else "Show parse evidence")
                        }
                        if (showEvidence) {
                            onboarding.provenance.take(16).forEach { entry ->
                                val page = entry.page?.let { " · p$it" }.orEmpty()
                                Text(
                                    "${entry.field}$page · ${entry.section.ifBlank { "unknown section" }} · ${entry.pass.ifBlank { "parser" }} · ${entry.origin.name.lowercase()}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = com.jobradar.app.ui.theme.ApplyAllTheme.extras.muted,
                                )
                            }
                        }
                    }
                    if (profile.careerDomain.isNotBlank()) {
                        Text(
                            "Career domain: ${profile.careerDomain}",
                            style = MaterialTheme.typography.labelSmall,
                            color = com.jobradar.app.ui.theme.ApplyAllTheme.extras.muted,
                        )
                    }
                    val fieldStatusCounts = profile.fieldEvidence.groupingBy { it.validationStatus.name }.eachCount()
                    if (fieldStatusCounts.isNotEmpty()) {
                        Text(
                            "Field status: " + fieldStatusCounts.entries.joinToString(", ") { "${it.key} ${it.value}" },
                            style = MaterialTheme.typography.labelSmall,
                            color = com.jobradar.app.ui.theme.ApplyAllTheme.extras.muted,
                        )
                    }
                }
            }
        }

        var tailorTab by remember { mutableStateOf(0) }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(selected = tailorTab == 0, onClick = { tailorTab = 0 }, shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3)) { Text("Tailor CV") }
            SegmentedButton(selected = tailorTab == 1, onClick = { tailorTab = 1 }, shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3)) { Text("Cover Letter") }
            SegmentedButton(selected = tailorTab == 2, onClick = { tailorTab = 2 }, shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3)) { Text("ATS Layouts") }
        }

        if (tailorTab == 1) CoverLetterSection(state, vm)
        if (tailorTab == 2) AtsLayoutsSection(state, vm)

        if (tailorTab == 0) {
        // Preview card
        val paperInk = Color(0xFF1F2328)
        val paperMuted = Color(0xFF57606A)
        var showAllSkills by remember { mutableStateOf(false) }

        Surface(
            color = Color.White,
            contentColor = paperInk,
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFD0D7DE)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Professional Summary",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = paperInk,
                )
                Text(
                    state.review.summary.ifBlank { profile.summary },
                    style = MaterialTheme.typography.bodySmall,
                    color = paperMuted,
                )
                Text(
                    "Matching skills",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = paperInk,
                )
                val visibleSkills = if (showAllSkills) profile.skills else profile.skills.take(12)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    visibleSkills.forEach { skill ->
                        Box(
                            Modifier
                                .background(Color(0xFFEDF2F7), RoundedCornerShape(999.dp))
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(skill, style = MaterialTheme.typography.labelSmall, color = paperInk)
                        }
                    }
                    if (profile.skills.size > 12) {
                        TextButton(
                            onClick = { showAllSkills = !showAllSkills },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        ) {
                            Text(
                                if (showAllSkills) "Show less" else "+${profile.skills.size - 12} more",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF0969DA),
                            )
                        }
                    }
                }
                Text(
                    "Tailored bullets",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = paperInk,
                )
                (state.review.bullets.ifEmpty { profile.bullets }).forEach { b ->
                    Text("• $b", style = MaterialTheme.typography.bodySmall, color = paperInk)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { vm.exportCv(state.selectedTemplate) },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = ApplyAllTheme.palette.accentPill,
                    contentColor = ApplyAllTheme.palette.onAccentPill,
                ),
            ) { Text("Export PDF") }
        }
        OutlinedButton(
            onClick = vm::shareCvLab,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Copy Text") }

        val findings = remember(audit) {
            audit.pillars.flatMap { pillar ->
                pillar.deductions.map { deduction -> pillar.pillar.title to deduction }
            }
        }
        Text("Findings first", style = MaterialTheme.typography.titleMedium)
        if (findings.isEmpty()) {
            Text(
                "No deductions were found in this check.",
                style = MaterialTheme.typography.bodySmall,
                color = extras.muted,
            )
        } else {
            findings.take(8).forEach { (pillar, deduction) ->
                Text(
                    "• $pillar · ${deduction.reason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (findings.size > 8) {
                Text(
                    "+ ${findings.size - 8} more finding(s) in the details",
                    style = MaterialTheme.typography.labelSmall,
                    color = extras.muted,
                )
            }
        }
        Text(
            "A diagnostic score is shown only as a summary. It is not an employer ATS result.",
            style = MaterialTheme.typography.labelSmall,
            color = extras.muted,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Bottom) {
            Column {
                Text("Diagnostic score", style = MaterialTheme.typography.labelSmall, color = extras.muted)
                Text("${audit.displayedTotal}", style = MaterialTheme.typography.displaySmall)
                Text("of 100", style = MaterialTheme.typography.labelSmall, color = extras.muted)
            }
            Column(Modifier.weight(1f)) {
                Text(audit.band.label, style = MaterialTheme.typography.titleLarge)
                val delta = state.scoreDelta
                Text(
                    when {
                        delta == null -> "Baseline captured when the Master Profile was confirmed."
                        delta > 0 -> "+$delta vs baseline ${state.baselineScore}"
                        delta < 0 -> "$delta vs baseline ${state.baselineScore}"
                        else -> "No change vs baseline ${state.baselineScore}"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = if ((delta ?: 0) > 0) extras.success else extras.muted,
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                launcher.launch(arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "text/plain", "text/markdown"))
            }) { Text("Upload / Replace CV") }
            OutlinedButton(onClick = { vm.openProfileEditor() }) { Text("Edit Master Profile") }
        }

        AuditRadarChart(audit.pillars)
        Text(
            "Product diagnostic · not an employer ATS guarantee. Every deduction below is stated.",
            style = MaterialTheme.typography.labelSmall,
            color = extras.muted,
        )

        var detailsExpanded by remember { mutableStateOf(false) }
        TextButton(onClick = { detailsExpanded = !detailsExpanded }) { Text(if (detailsExpanded) "Hide details" else "Details") }
        if (detailsExpanded) {
        SectionHeader("Guided fix queue", "${state.fixQueue.count { state.fixStates[it.id]?.status == IssueStatus.PENDING }} open")
        Text(
            "One actionable issue per card. A rewrite is proposed only after you answer the micro-question, " +
                "and a skill is never inserted without proficiency + role evidence.",
            style = MaterialTheme.typography.labelSmall,
            color = extras.muted,
        )

        state.fixQueue.forEach { issue ->
            val card = state.fixStates[issue.id] ?: FixCardState()
            FixCard(issue, card, state, vm)
        }
        if (state.fixQueue.isEmpty()) {
            Text("No fixes queued. Your bullets are carrying metrics and clear ownership.", style = MaterialTheme.typography.bodySmall)
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SectionHeader("ATS Template Studio", "7 single-column templates")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(AtsTemplateStudio.templates, key = { it.id }) { template ->
                FilterChip(
                    selected = state.selectedTemplate == template.id,
                    onClick = { vm.selectTemplate(template.id) },
                    label = { Text(template.label) },
                )
            }
        }
        val template = AtsTemplateStudio.template(state.selectedTemplate)
        Text(template.description, style = MaterialTheme.typography.bodySmall)
        val cvText = buildString {
            appendLine(profile.fullName)
            appendLine(profile.contactEmail)
            appendLine("Experience")
            profile.bullets.forEach { appendLine(it) }
            appendLine("Education")
            appendLine("Skills")
            appendLine(profile.skills.joinToString(", "))
        }
        val validation = AtsTemplateStudio.validate(
            template = template,
            text = cvText,
            contactEmailPresent = profile.contactEmail.isNotBlank(),
        )
        Text(
            validation.label,
            style = MaterialTheme.typography.labelLarge,
            color = if (validation.passes) extras.success else extras.warning,
        )
        Text(AtsTemplateStudio.DISCLAIMER, style = MaterialTheme.typography.labelSmall, color = extras.muted)
        validation.findings.forEach { finding ->
            Text(
                "· ${finding.message}" + if (finding.evidence.isNotBlank()) " (${finding.evidence})" else "",
                style = MaterialTheme.typography.labelSmall,
                color = if (finding.severity == FindingSeverity.CRITICAL) extras.danger else extras.muted,
            )
        }
        PdfPagePreview(path = state.previewPdfPath ?: state.lastExportedPdfPath)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.exportCv(template.id) }, modifier = Modifier.weight(1f)) {
                Text("Download PDF")
            }
            androidx.compose.material3.OutlinedButton(
                onClick = vm::shareCvLab,
                modifier = Modifier.weight(1f),
            ) { Text("Share") }
        }
        Text(
            "PDFs are rendered on the device with an internal ATS parse check. " +
                "The export message shows which pipeline ran.",
            style = MaterialTheme.typography.labelSmall,
            color = extras.muted,
        )

        if (state.exports.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SectionHeader("Export history", "${state.exports.size} file(s)")
            state.exports.take(8).forEach { export ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(export.label, style = MaterialTheme.typography.bodySmall)
                        Text(
                            "${AtsTemplateStudio.template(export.templateId).label} · ${export.fileName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.muted,
                        )
                    }
                    Text(
                        export.kind.replace('_', ' '),
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SectionHeader("Version history", "immutable child rows")
        state.versions.take(12).forEach { version ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(version.label, style = MaterialTheme.typography.bodySmall)
                    Text(
                        "${version.origin.replace('_', ' ')} · ${version.band}",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                }
                Text("${version.score}/100", style = MaterialTheme.typography.labelLarge)
            }
        }
        Text(
            "Accepted edits create a new row and move the current pointer; the Master Profile never changes.",
            style = MaterialTheme.typography.labelSmall,
            color = extras.muted,
        )
        }
        }
        Column(Modifier.height(8.dp)) {}
    }
}

@Composable
private fun AtsLayoutsSection(state: RadarUiState, vm: RadarViewModel) {
    val extras = ApplyAllTheme.extras
    val profile = state.profile ?: return
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(AtsTemplateStudio.templates, key = { it.id }) { template ->
            FilterChip(
                selected = state.selectedTemplate == template.id,
                onClick = { vm.selectTemplate(template.id) },
                label = { Text(template.label) },
            )
        }
    }
    val template = AtsTemplateStudio.template(state.selectedTemplate)
    Text(template.description, style = MaterialTheme.typography.bodySmall)
    val cvText = buildString {
        appendLine(profile.fullName)
        appendLine(profile.contactEmail)
        appendLine("Experience")
        profile.bullets.forEach { appendLine(it) }
        appendLine("Education")
        appendLine("Skills")
        appendLine(profile.skills.joinToString(", "))
    }
    val validation = AtsTemplateStudio.validate(
        template = template,
        text = cvText,
        contactEmailPresent = profile.contactEmail.isNotBlank(),
    )
    Text(
        validation.label,
        style = MaterialTheme.typography.labelLarge,
        color = if (validation.passes) extras.success else extras.warning,
    )
    validation.findings.forEach { finding ->
        Text(
            "· ${finding.message}" + if (finding.evidence.isNotBlank()) " (${finding.evidence})" else "",
            style = MaterialTheme.typography.labelSmall,
            color = if (finding.severity == FindingSeverity.CRITICAL) extras.danger else extras.muted,
        )
    }
    PdfPagePreview(path = state.previewPdfPath ?: state.lastExportedPdfPath)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { vm.exportCv(template.id) }, modifier = Modifier.weight(1f)) {
            Text("Download PDF")
        }
        OutlinedButton(onClick = vm::shareCvLab, modifier = Modifier.weight(1f)) { Text("Share") }
    }
    Text(
        "PDFs are rendered on the device with an internal ATS parse check.",
        style = MaterialTheme.typography.labelSmall,
        color = extras.muted,
    )
    Text(AtsTemplateStudio.DISCLAIMER, style = MaterialTheme.typography.labelSmall, color = extras.muted)
}

@Composable
private fun SectionHeader(title: String, detail: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        Text(detail, style = MaterialTheme.typography.labelSmall, color = ApplyAllTheme.extras.muted)
    }
}

@Composable
private fun FixCard(
    issue: FixIssue,
    card: FixCardState,
    state: RadarUiState,
    vm: RadarViewModel,
) {
    val extras = ApplyAllTheme.extras
    var editing by remember(issue.id) { mutableStateOf(false) }
    var editText by remember(issue.id, card.proposal) { mutableStateOf(card.edited ?: card.proposal.orEmpty()) }
    var answer by remember(issue.id) { mutableStateOf(card.answer) }
    val proposal = card.edited ?: card.proposal
    val confirmingSkill = state.skillConfirmIssueId == issue.id

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(issue.title, style = MaterialTheme.typography.titleMedium)
                    Text(issue.detail, style = MaterialTheme.typography.bodySmall, color = extras.muted)
                }
                StatusPill(card.status)
            }

            val question = issue.question
            if (question != null && card.status == IssueStatus.PENDING) {
                Text(question.prompt, style = MaterialTheme.typography.labelLarge, color = extras.muted)
                OutlinedTextField(
                    value = answer,
                    onValueChange = {
                        answer = it
                        vm.setFixAnswer(issue.id, it)
                    },
                    label = { Text("Your answer (the rewrite may only use this)") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (proposal != null && card.status == IssueStatus.PENDING) {
                val originalBullet = issue.bullet
                if (originalBullet != null && issue.kind != FixKind.UNVERIFIED_SKILL_GAP) {
                    Text(
                        originalBullet,
                        style = MaterialTheme.typography.bodySmall,
                        color = extras.muted,
                        textDecoration = TextDecoration.LineThrough,
                    )
                }
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Box(
                        Modifier
                            .padding(end = 8.dp)
                            .fillMaxHeight()
                            .width(3.dp)
                            .background(ApplyAllTheme.palette.accentPill, RoundedCornerShape(2.dp)),
                    )
                    Text(
                        proposal,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            if (confirmingSkill) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Skill Integrity Rule: confirm proficiency and role evidence. Nothing is auto-inserted.",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.warning,
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(SkillProficiency.entries.toList(), key = { it.name }) { proficiency ->
                            FilterChip(
                                selected = state.skillProficiency == proficiency,
                                onClick = { vm.setSkillProficiency(proficiency) },
                                label = { Text(proficiency.label) },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = state.skillEvidence,
                        onValueChange = vm::setSkillEvidence,
                        label = { Text("Role evidence that names the skill") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(onClick = { vm.confirmSkill(issue.id) }) { Text("Confirm skill") }
                        TextButton(onClick = vm::cancelSkillConfirm) { Text("Cancel") }
                    }
                }
            }

            if (editing) {
                OutlinedTextField(
                    value = editText,
                    onValueChange = { editText = it },
                    label = { Text("Edit the proposal") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(onClick = {
                        vm.editFix(issue.id, editText)
                        editing = false
                    }) { Text("Save edit") }
                    TextButton(onClick = { editing = false }) { Text("Cancel") }
                }
            }

            if (card.status == IssueStatus.PENDING) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (proposal == null && question == null) {
                        TextButton(onClick = { vm.proposeFix(issue.id) }) { Text("Suggest rewrite") }
                    }
                    TextButton(onClick = {
                        if (issue.kind == FixKind.UNVERIFIED_SKILL_GAP) {
                            vm.openSkillConfirm(issue.id)
                        } else {
                            vm.acceptFix(issue.id)
                        }
                    }) { Text("Accept") }
                    TextButton(onClick = {
                        editText = proposal.orEmpty()
                        editing = true
                    }) { Text("Edit") }
                    TextButton(onClick = { vm.skipFix(issue.id) }) { Text("Skip") }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(status: IssueStatus) {
    val extras = ApplyAllTheme.extras
    val (background, content) = when (status) {
        IssueStatus.PENDING -> MaterialTheme.colorScheme.surfaceVariant to
            MaterialTheme.colorScheme.onSurfaceVariant
        IssueStatus.ACCEPTED -> ApplyAllTheme.palette.accentPill to ApplyAllTheme.palette.onAccentPill
        IssueStatus.SKIPPED -> extras.warning.copy(alpha = 0.16f) to extras.warning
    }
    Box(
        Modifier
            .background(background, RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            status.name.lowercase().replaceFirstChar { it.titlecase() },
            style = MaterialTheme.typography.labelSmall,
            color = content,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
