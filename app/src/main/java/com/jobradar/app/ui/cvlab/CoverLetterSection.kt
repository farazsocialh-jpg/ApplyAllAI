package com.jobradar.app.ui.cvlab

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.PdfExport
import com.jobradar.app.ui.theme.LocalRadarColors
import com.jobradar.app.ui.theme.ApplyAllTheme
import com.jobradar.core.tailor.CoverLetterWriter
import com.jobradar.core.tailor.CoverTone
import com.jobradar.core.tailor.TailorTarget

/**
 * Offline cover-letter composer for the CV Lab.
 *
 * All four tones come from [CoverLetterWriter] on the device; every paragraph
 * is Fact-Diff gated against the user's own bullets.  Copy and Share work
 * without a network.  A signed-in user can also export the letter as a PDF.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CoverLetterSection(state: RadarUiState, vm: RadarViewModel) {
    val extras = LocalRadarColors.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val profile = state.profile ?: return
    val listing = state.feed.firstOrNull { it.listing.id == state.openJobId }?.listing
        ?: state.liveListings.firstOrNull { it.id == state.openJobId }
    var tone by remember { mutableStateOf(CoverTone.CONCISE) }

    val target = remember(listing, profile) {
        TailorTarget(
            jobTitle = listing?.title ?: state.activePersona.targetTitles.firstOrNull().orEmpty()
                .ifBlank { "Data Professional" },
            employer = listing?.employer ?: state.activePersona.targetTitles.firstOrNull().orEmpty()
                .ifBlank { "the company" },
            description = listing?.description.orEmpty(),
            skills = listing?.skills.orEmpty(),
            seniority = state.activePersona.seniority,
            personaTitles = state.activePersona.targetTitles,
        )
    }
    val letter = remember(tone, target, profile) {
        CoverLetterWriter.write(
            profileName = profile.fullName,
            bullets = state.review.bullets.ifEmpty { profile.bullets },
            skills = profile.skills,
            target = target,
            tone = tone,
        )
    }
    val body = letter.paragraphs.joinToString("\n\n") { it.text }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Tone", style = MaterialTheme.typography.titleMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(CoverTone.entries.toList(), key = { it.name }) { item ->
                FilterChip(
                    selected = tone == item,
                    onClick = { tone = item },
                    label = { Text(item.label) },
                )
            }
        }
        Text(
            "Written on the device from your confirmed bullets. Every sentence passes the Fact-Diff guard; unsupported claims become questions, not text.",
            style = MaterialTheme.typography.labelSmall,
            color = extras.muted,
        )
        if (letter.questions.isNotEmpty()) {
            Text(
                "Open questions before sending",
                style = MaterialTheme.typography.labelLarge,
                color = extras.warning,
            )
            letter.questions.forEach { question -> Text("· $question", style = MaterialTheme.typography.bodySmall) }
        }
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(letter.subject, style = MaterialTheme.typography.titleMedium)
                if (letter.paragraphs.isEmpty()) {
                    Text(
                        "No paragraph passed the guard. Add a metric or a role fact in the profile, then try again.",
                        style = MaterialTheme.typography.bodySmall,
                        color = extras.warning,
                    )
                }
                letter.paragraphs.forEach { paragraph ->
                    Text(paragraph.text, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { clipboard.setText(AnnotatedString(body)) },
                enabled = body.isNotBlank(),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = ApplyAllTheme.palette.accentPill,
                    contentColor = ApplyAllTheme.palette.onAccentPill,
                ),
            ) { Text("Copy") }
            OutlinedButton(
                onClick = {
                    if (body.isNotBlank()) {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, letter.subject)
                            putExtra(Intent.EXTRA_TEXT, body)
                        }
                        context.startActivity(Intent.createChooser(share, "Share cover letter"))
                    }
                },
                enabled = body.isNotBlank(),
            ) { Text("Share") }
            OutlinedButton(
                onClick = {
                    val outcome = runCatching {
                        PdfExport.exportCover(
                            context = context,
                            profile = profile,
                            subject = letter.subject,
                            paragraphs = letter.paragraphs.map { it.text },
                            templateId = state.selectedTemplate,
                            jobId = listing?.id,
                            extraEvidence = listOf(target.jobTitle, target.employer, target.description) + target.skills,
                            sourceBullets = state.review.bullets.ifEmpty { profile.bullets },
                        )
                    }
                    outcome.onSuccess { file ->
                        runCatching { context.startActivity(PdfExport.share(context, file)) }
                    }
                    outcome.onFailure { error ->
                        Toast.makeText(
                            context,
                            error.message ?: "Export blocked by preflight",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                },
                enabled = letter.paragraphs.isNotEmpty(),
            ) { Text("Download PDF") }
        }
        Text(
            "Copy and Share work offline. Download PDF uses the same local ATS layout as CV export.",
            style = MaterialTheme.typography.labelSmall,
            color = extras.muted,
        )
    }
}
