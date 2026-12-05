package com.jobradar.app.ui.intel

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
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.RankedListing
import com.jobradar.app.ui.theme.LocalRadarColors
import com.jobradar.app.ui.theme.MonoTextStyle
import com.jobradar.core.intel.FunnelCounts
import com.jobradar.core.intel.IntelEngine
import com.jobradar.core.intel.SalaryQuantiles
import com.jobradar.core.intel.SkillRoiResult
import com.jobradar.core.warroom.ApplicationStage

@Composable
fun IntelScreen(state: RadarUiState, vm: RadarViewModel) {
    val salaries = state.feed.mapNotNull { it.listing.salaryMax ?: it.listing.salaryMin }
    val quantiles = IntelEngine.quantiles(salaries)
    val funnel = funnelCounts(state)
    var candidateSkill by remember { mutableStateOf("") }
    var roi by remember { mutableStateOf<SkillRoiResult?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Intel", style = MaterialTheme.typography.headlineSmall)
            IconButton(onClick = { vm.openSettings() }) {
                Icon(Icons.Filled.Settings, contentDescription = "Settings")
            }
        }

        SalaryIntelCard(quantiles)

        CompanyIntelCard(state.feed)

        ConversionFunnelCard(funnel)

        SkillRoiCard(
            candidateSkill = candidateSkill,
            onCandidateSkillChange = {
                candidateSkill = it
                roi = null
            },
            roi = roi,
            onSimulate = {
                roi = IntelEngine.skillRoi(
                    ownedSkills = state.profile?.skills?.toSet().orEmpty(),
                    jobSkillsAndSalaries = state.feed.map { ranked ->
                        ranked.listing.skills.toSet() to
                            (ranked.listing.salaryMax ?: ranked.listing.salaryMin)
                    },
                    candidateSkill = candidateSkill,
                )
            },
        )
    }
}

@Composable
private fun SalaryIntelCard(quantiles: SalaryQuantiles) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Salary Intelligence", style = MaterialTheme.typography.titleMedium)
            if (quantiles.sampleSize == 0) {
                Text(
                    "No salary data in the current feed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text("n = ${quantiles.sampleSize}", style = MonoTextStyle)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    QuantileCell("p25", quantiles.p25)
                    QuantileCell("p50", quantiles.p50)
                    QuantileCell("p75", quantiles.p75)
                }
            }
        }
    }
}

@Composable
private fun QuantileCell(label: String, value: Int) {
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("$value", style = MonoTextStyle)
    }
}

@Composable
private fun CompanyIntelCard(feed: List<RankedListing>) {
    val counts = feed.groupingBy { it.listing.employer }.eachCount()
    val top = counts.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .take(5)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Company Intelligence", style = MaterialTheme.typography.titleMedium)
            if (top.isEmpty()) {
                Text(
                    "No employers in the current feed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                top.forEach { entry ->
                    Text("${entry.key}: ${entry.value} open role(s)", style = MonoTextStyle)
                }
                val smallSample = if (feed.size < 15) {
                    " Small sample - counts are directional."
                } else {
                    ""
                }
                Text(
                    "Sample: n = ${feed.size} listing(s) across ${counts.size} employer(s).$smallSample",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ConversionFunnelCard(counts: FunnelCounts) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Conversion Funnel", style = MaterialTheme.typography.titleMedium)
            FunnelRow("Applied", counts.applied)
            FunnelRow("Screening+", counts.screening)
            FunnelRow("Interview+", counts.interview)
            FunnelRow("Offer+", counts.offer)
            if (counts.applied < 15) {
                Text(
                    "Small sample (n = ${counts.applied}) — treat rates as directional.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FunnelRow(label: String, value: Int) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text("$value", style = MonoTextStyle)
    }
}

@Composable
private fun SkillRoiCard(
    candidateSkill: String,
    onCandidateSkillChange: (String) -> Unit,
    roi: SkillRoiResult?,
    onSimulate: () -> Unit,
) {
    val extras = LocalRadarColors.current
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Skill ROI Simulator", style = MaterialTheme.typography.titleMedium)
            Text(
                "Estimate the jobs and median salary one skill would unlock.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = candidateSkill,
                onValueChange = onCandidateSkillChange,
                label = { Text("Candidate skill") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = onSimulate, enabled = candidateSkill.isNotBlank()) {
                Text("Simulate")
            }
            if (roi != null) {
                Text("+${roi.unlockedJobs} unlocked jobs", style = MonoTextStyle)
                Text(
                    "Δ median salary: ${roi.deltaMedianSalary}",
                    style = MonoTextStyle,
                    color = if (roi.deltaMedianSalary < 0) {
                        extras.warning
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
            }
        }
    }
}

private fun funnelCounts(state: RadarUiState): FunnelCounts {
    val stages = state.applications.mapNotNull { app ->
        runCatching { ApplicationStage.valueOf(app.stage) }.getOrNull()
    }
    fun reached(targets: Set<ApplicationStage>): Int = stages.count { it in targets }
    val screening = setOf(
        ApplicationStage.SCREENING,
        ApplicationStage.INTERVIEW,
        ApplicationStage.ASSESSMENT,
        ApplicationStage.FINAL_INTERVIEW,
        ApplicationStage.OFFER,
        ApplicationStage.NEGOTIATION,
        ApplicationStage.ACCEPTED,
    )
    val interview = setOf(
        ApplicationStage.INTERVIEW,
        ApplicationStage.ASSESSMENT,
        ApplicationStage.FINAL_INTERVIEW,
        ApplicationStage.OFFER,
        ApplicationStage.NEGOTIATION,
        ApplicationStage.ACCEPTED,
    )
    val offer = setOf(
        ApplicationStage.OFFER,
        ApplicationStage.NEGOTIATION,
        ApplicationStage.ACCEPTED,
    )
    return FunnelCounts(
        applied = state.applications.size,
        screening = reached(screening),
        interview = reached(interview),
        offer = reached(offer),
    )
}
