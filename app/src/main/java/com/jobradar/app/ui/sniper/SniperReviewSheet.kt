package com.jobradar.app.ui.sniper

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.ReviewDecision
import com.jobradar.app.data.SniperCard
import com.jobradar.app.data.SniperContent
import com.jobradar.app.data.SniperParagraphState
import com.jobradar.app.data.SniperState
import com.jobradar.app.data.SniperTab
import com.jobradar.app.ui.pdf.PdfPagePreview
import com.jobradar.app.ui.theme.LocalRadarColors
import com.jobradar.app.ui.theme.SignalLime
import com.jobradar.core.tailor.ChangeKind
import com.jobradar.core.tailor.CoverTone
import com.jobradar.core.templates.AtsTemplateStudio

private val sheetTabs = listOf("Changes (Diff)", "Cover Letter", "PDF Preview")

/**
 * Mandatory Inline Sniper Review sheet. It opens directly over Job Deep Dive, never
 * navigates to CV Lab, and every child change is linked to the exact
 * master_profile_version + job_version captured when it opened.
 */
@Composable
fun SniperReviewSheet(
    sniper: SniperState,
    state: RadarUiState,
    vm: RadarViewModel,
) {
    val extras = LocalRadarColors.current
    val signature = Triple(sniper.cvRevision, sniper.coverRevision, sniper.templateId)

    BackHandler { vm.closeSniper() }

    LaunchedEffect(signature) { vm.regenerateSniperPdf() }

    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.38f))) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.94f),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Fit Estimate", style = MaterialTheme.typography.labelSmall, color = extras.muted)
                        Text(
                            "${sniper.fitBefore} → ${sniper.fitAfter} Fit Estimate",
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        Text(
                            "Estimate · the employer's own assessment still decides.",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.muted,
                        )
                    }
                    Box(
                        Modifier
                            .background(SignalLime, RoundedCornerShape(999.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            "ESTIMATE",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF1B2B05),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                Text(
                    "Master ${sniper.masterVersionId.take(8)} · job v${sniper.jobVersion} · " +
                        "CV r${sniper.cvRevision} · cover r${sniper.coverRevision}",
                    style = MaterialTheme.typography.labelSmall,
                    color = extras.muted,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                )

                SingleChoiceSegmentedButtonRow(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    sheetTabs.forEachIndexed { index, label ->
                        SegmentedButton(
                            selected = sniper.tab.ordinal == index,
                            onClick = { vm.setSniperTab(index) },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = sheetTabs.size),
                        ) { Text(label, maxLines = 1) }
                    }
                }

                Column(
                    Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp)
                        .navigationBarsPadding(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (sniper.tab) {
                        SniperTab.CHANGES -> ChangesTab(sniper, extras.warning, vm)
                        SniperTab.COVER_LETTER -> CoverLetterTab(sniper, vm)
                        else -> PdfTab(sniper, vm, state)
                    }
                    Column(Modifier.height(8.dp)) {}
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = vm::downloadSniperCv) { Text("Download CV PDF") }
                        TextButton(onClick = vm::downloadSniperCover) { Text("Download Cover Letter") }
                    }
                    Button(
                        onClick = vm::approveAndApply,
                        enabled = !state.applyInFlight,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (state.applyInFlight) "Revalidating link…" else "Approve & Apply Direct")
                    }
                    Text(
                        "Approving revalidates the apply URL, freezes immutable CV + cover snapshots " +
                            "linked to this job and master version, then opens a Chrome Custom Tab.",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChangesTab(
    sniper: SniperState,
    warning: Color,
    vm: RadarViewModel,
) {
    val extras = LocalRadarColors.current
    Text(
        "The Master CV is never mutated. This is a child CVVariant of Master " +
            "${sniper.masterVersionId.take(8)} and job v${sniper.jobVersion}.",
        style = MaterialTheme.typography.labelSmall,
        color = extras.muted,
    )

    if (sniper.questions.isNotEmpty()) {
        Surface(
            color = warning.copy(alpha = 0.12f),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Fact-Diff questions", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Unsupported claims were converted into questions instead of output.",
                    style = MaterialTheme.typography.labelSmall,
                    color = extras.muted,
                )
                sniper.questions.forEach { question ->
                    Text("· $question", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    val cards = sniper.cards()
    if (cards.isEmpty()) {
        Text("No text changes are needed for this role.", style = MaterialTheme.typography.bodyMedium)
    }
    cards.forEach { card -> ChangeCard(card, vm) }
}

@Composable
private fun ChangeCard(card: SniperCard, vm: RadarViewModel) {
    val extras = LocalRadarColors.current
    var editing by remember(card.id) { mutableStateOf(false) }
    var editText by remember(card.id, card.proposed) { mutableStateOf(card.proposed) }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(card.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                DecisionPill(card.decision)
            }

            if (card.kind == ChangeKind.REORDER) {
                Text(
                    "${card.original} → ${card.proposed}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            } else {
                if (card.original.isNotBlank()) {
                    Text(
                        card.original,
                        style = MaterialTheme.typography.bodySmall,
                        color = extras.muted,
                        textDecoration = TextDecoration.LineThrough,
                    )
                }
                Row(Modifier.fillMaxWidth()) {
                    Box(
                        Modifier
                            .padding(end = 8.dp)
                            .height(24.dp)
                            .width(3.dp)
                            .background(SignalLime, RoundedCornerShape(2.dp)),
                    )
                    Text(
                        card.proposed,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            if (editing) {
                OutlinedTextField(
                    value = editText,
                    onValueChange = { editText = it },
                    label = { Text("Edit proposal") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(onClick = {
                        vm.editSniperChange(card.id, editText)
                        editing = false
                    }) { Text("Save") }
                    TextButton(onClick = { editing = false }) { Text("Cancel") }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { vm.keepSniperChange(card.id) }) { Text("Keep") }
                TextButton(onClick = { vm.revertSniperChange(card.id) }) { Text("Revert") }
                TextButton(onClick = {
                    editText = card.proposed
                    editing = true
                }) { Text("Edit") }
            }
        }
    }
}

@Composable
private fun CoverLetterTab(sniper: SniperState, vm: RadarViewModel) {
    val extras = LocalRadarColors.current
    Text("Tone", style = MaterialTheme.typography.labelLarge, color = extras.muted)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(CoverTone.entries.toList(), key = { it.name }) { tone ->
            FilterChip(
                selected = sniper.tone == tone,
                onClick = { vm.setTone(tone) },
                label = { Text(tone.label) },
            )
        }
    }
    Text(
        "Grounded in your bullets and Fact-Diff gated. Regenerating the tone resets paragraph decisions.",
        style = MaterialTheme.typography.labelSmall,
        color = extras.muted,
    )

    if (sniper.questions.isNotEmpty()) {
        Text(
            "· Unsupported claims became questions instead of letter text.",
            style = MaterialTheme.typography.labelSmall,
            color = extras.warning,
        )
    }

    sniper.coverParagraphs.forEach { paragraph ->
        CoverParagraphCard(paragraph, vm)
    }
}

@Composable
private fun CoverParagraphCard(paragraph: SniperParagraphState, vm: RadarViewModel) {
    val extras = LocalRadarColors.current
    var editing by remember(paragraph.index) { mutableStateOf(false) }
    var editText by remember(paragraph.index, paragraph.text) { mutableStateOf(paragraph.edited ?: paragraph.text) }
    val effective = paragraph.effectiveText

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Paragraph ${paragraph.index + 1}",
                    style = MaterialTheme.typography.labelLarge,
                    color = extras.muted,
                    modifier = Modifier.weight(1f),
                )
                DecisionPill(paragraph.decision)
            }
            Text(
                effective ?: "(removed by Skip / Revert)",
                style = MaterialTheme.typography.bodySmall,
                color = if (effective == null) extras.muted else MaterialTheme.colorScheme.onSurface,
                textDecoration = if (effective == null) TextDecoration.LineThrough else null,
            )
            if (editing) {
                OutlinedTextField(
                    value = editText,
                    onValueChange = { editText = it },
                    label = { Text("Edit paragraph") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(onClick = {
                        vm.editCoverParagraph(paragraph.index, editText)
                        editing = false
                    }) { Text("Save") }
                    TextButton(onClick = { editing = false }) { Text("Cancel") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { vm.keepCoverParagraph(paragraph.index) }) { Text("Accept") }
                TextButton(onClick = {
                    editText = paragraph.edited ?: paragraph.text
                    editing = true
                }) { Text("Edit") }
                TextButton(onClick = { vm.revertCoverParagraph(paragraph.index) }) { Text("Skip") }
            }
        }
    }
}

@Composable
private fun PdfTab(sniper: SniperState, vm: RadarViewModel, state: RadarUiState) {
    val extras = LocalRadarColors.current
    Text("Template", style = MaterialTheme.typography.labelLarge, color = extras.muted)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(AtsTemplateStudio.templates, key = { it.id }) { template ->
            FilterChip(
                selected = sniper.templateId == template.id,
                onClick = { vm.setSniperTemplate(template.id) },
                label = { Text(template.label) },
            )
        }
    }
    Text(
        "Single column · ${AtsTemplateStudio.DISCLAIMER}",
        style = MaterialTheme.typography.labelSmall,
        color = extras.muted,
    )

    PdfPagePreview(sniper.cvPdfPath)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = vm::downloadSniperCv) { Text("Download CV PDF") }
        TextButton(onClick = vm::shareSniperCv) { Text("Share CV PDF") }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text("Cover letter preview", style = MaterialTheme.typography.titleMedium)
    val paragraphs = SniperContent.coverLetter(sniper)
    if (paragraphs.isEmpty()) {
        Text("Every paragraph is skipped.", style = MaterialTheme.typography.bodySmall, color = extras.muted)
    } else {
        paragraphs.forEach { paragraph ->
            Text(paragraph, style = MaterialTheme.typography.bodySmall)
        }
    }

    if (state.sniper?.questions?.isNotEmpty() == true) {
        Text(
            "Fact-Diff questions are waiting in the Changes tab.",
            style = MaterialTheme.typography.labelSmall,
            color = extras.warning,
        )
    }
}

@Composable
private fun DecisionPill(decision: ReviewDecision) {
    val extras = LocalRadarColors.current
    val (background, content) = when (decision) {
        ReviewDecision.PROPOSED -> MaterialTheme.colorScheme.surfaceVariant to
            MaterialTheme.colorScheme.onSurfaceVariant
        ReviewDecision.KEEP -> SignalLime to Color(0xFF1B2B05)
        ReviewDecision.REVERTED, ReviewDecision.SKIPPED -> extras.warning.copy(alpha = 0.16f) to extras.warning
    }
    Box(
        Modifier
            .background(background, RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            decision.name.lowercase().replaceFirstChar { it.titlecase() },
            style = MaterialTheme.typography.labelSmall,
            color = content,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
