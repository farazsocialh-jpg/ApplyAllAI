package com.jobradar.app.ui.cvlab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.saveMasterProfile
import com.jobradar.app.data.EducationEntry
import com.jobradar.app.data.ExperienceEntry
import com.jobradar.app.data.Profile

/**
 * Full-screen Master Profile editor.
 *
 * Every field the parser can produce is editable here: identity and contact
 * details, headline/summary, target titles (which feed the "Matched" search),
 * skills chips, experience with individual bullets, education and
 * certifications.  Saving replaces the Master Profile row in Room and
 * recalculates the audit score; the jobs feed re-matches on the next refresh.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditMasterProfileSheet(state: RadarUiState, vm: RadarViewModel) {
    if (!state.showProfileEditor) return
    val profile = state.profile ?: return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var fullName by remember(profile) { mutableStateOf(profile.fullName) }
    var headline by remember(profile) { mutableStateOf(state.activePersona.targetTitles.firstOrNull().orEmpty()) }
    var contactEmail by remember(profile) { mutableStateOf(profile.contactEmail) }
    var phone by remember(profile) { mutableStateOf(profile.phone) }
    var location by remember(profile) { mutableStateOf(profile.location) }
    var linkedin by remember(profile) { mutableStateOf(profile.linkedinUrl) }
    var summary by remember(profile) { mutableStateOf(profile.summary) }

    val targets = remember(profile, state.activePersona.targetTitles) {
        mutableStateListOf<String>().apply { addAll(state.activePersona.targetTitles) }
    }
    val skills = remember(profile) {
        mutableStateListOf<String>().apply { addAll(profile.skills) }
    }
    val experiences = remember(profile) {
        mutableStateListOf<ExperienceEntry>().apply { addAll(profile.experiences) }
    }
    val education = remember(profile) {
        mutableStateListOf<EducationEntry>().apply { addAll(profile.education) }
    }
    val certifications = remember(profile) {
        mutableStateListOf<String>().apply { addAll(profile.certifications) }
    }
    var targetDraft by remember { mutableStateOf("") }
    var skillDraft by remember { mutableStateOf("") }
    var certDraft by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = { vm.closeProfileEditor() }, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Edit Master Profile",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { vm.closeProfileEditor() }) {
                    Icon(Icons.Filled.Close, contentDescription = "Close profile editor")
                }
            }

            Text("Identity & contact", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(fullName, { fullName = it }, label = { Text("Full name") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(headline, { headline = it }, label = { Text("Headline / target role") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(contactEmail, { contactEmail = it }, label = { Text("Email") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(phone, { phone = it }, label = { Text("Phone") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(location, { location = it }, label = { Text("Location") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(linkedin, { linkedin = it }, label = { Text("LinkedIn URL") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                summary,
                { summary = it },
                label = { Text("Professional summary") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 4,
            )

            HorizontalDivider()
            Text("Target roles (drive the Matched feed)", style = MaterialTheme.typography.titleMedium)
            ChipEditor(
                values = targets,
                onRemove = { targets.remove(it) },
                draft = targetDraft,
                onDraftChange = { targetDraft = it },
                label = "Add target role",
                onAdd = {
                    val value = targetDraft.trim()
                    if (value.isNotEmpty() && targets.none { it.equals(value, true) }) targets.add(value)
                    targetDraft = ""
                },
            )

            Text("Skills", style = MaterialTheme.typography.titleMedium)
            ChipEditor(
                values = skills,
                onRemove = { skills.remove(it) },
                draft = skillDraft,
                onDraftChange = { skillDraft = it },
                label = "Add skill",
                onAdd = {
                    val value = skillDraft.trim()
                    if (value.isNotEmpty() && skills.none { it.equals(value, true) }) skills.add(value)
                    skillDraft = ""
                },
            )

            HorizontalDivider()
            Text("Experience", style = MaterialTheme.typography.titleMedium)
            experiences.forEachIndexed { index, entry ->
                ExperienceEditor(
                    entry = entry,
                    onChange = { updated -> experiences[index] = updated },
                    onRemove = { experiences.removeAt(index) },
                )
            }
            OutlinedButton(
                onClick = { experiences.add(ExperienceEntry()) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Add role") }

            HorizontalDivider()
            Text("Education", style = MaterialTheme.typography.titleMedium)
            education.forEachIndexed { index, entry ->
                EducationEditor(
                    entry = entry,
                    onChange = { updated -> education[index] = updated },
                    onRemove = { education.removeAt(index) },
                )
            }
            OutlinedButton(
                onClick = { education.add(EducationEntry()) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Add education") }

            HorizontalDivider()
            Text("Certifications", style = MaterialTheme.typography.titleMedium)
            ChipEditor(
                values = certifications,
                onRemove = { certifications.remove(it) },
                draft = certDraft,
                onDraftChange = { certDraft = it },
                label = "Add certification",
                onAdd = {
                    val value = certDraft.trim()
                    if (value.isNotEmpty()) certifications.add(value)
                    certDraft = ""
                },
            )

            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { vm.closeProfileEditor() }) { Text("Cancel") }
                Button(onClick = {
                    val titles = targets.toList().ifEmpty { listOfNotNull(headline.trim().ifBlank { null }) }
                    val updated = profile.copy(
                        fullName = fullName.trim(),
                        contactEmail = contactEmail.trim(),
                        phone = phone.trim(),
                        location = location.trim(),
                        linkedinUrl = linkedin.trim(),
                        summary = summary.trim(),
                        skills = skills.toList(),
                        experiences = experiences.toList(),
                        education = education.toList(),
                        certifications = certifications.toList(),
                        bullets = experiences.flatMap { it.bullets }.ifEmpty { profile.bullets },
                    )
                    vm.saveMasterProfile(updated, titles)
                }) { Text("Save profile") }
            }
            Column(Modifier.padding(bottom = 12.dp)) {}
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipEditor(
    values: List<String>,
    onRemove: (String) -> Unit,
    draft: String,
    onDraftChange: (String) -> Unit,
    label: String,
    onAdd: () -> Unit,
) {
    if (values.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            values.forEach { value ->
                InputChip(
                    selected = false,
                    onClick = { onRemove(value) },
                    label = { Text(value) },
                    trailingIcon = {
                        Icon(Icons.Filled.Close, contentDescription = "Remove $value")
                    },
                )
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            draft,
            onDraftChange,
            label = { Text(label) },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onAdd, enabled = draft.isNotBlank()) { Text("Add") }
    }
}

@Composable
private fun ExperienceEditor(
    entry: ExperienceEntry,
    onChange: (ExperienceEntry) -> Unit,
    onRemove: () -> Unit,
) {
    var bulletDraft by remember(entry) { mutableStateOf("") }
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                entry.title.ifBlank { "New role" },
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRemove) { Text("Remove") }
        }
        OutlinedTextField(
            entry.title,
            { onChange(entry.copy(title = it)) },
            label = { Text("Role title") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            entry.employer,
            { onChange(entry.copy(employer = it)) },
            label = { Text("Employer") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                entry.startYm,
                { onChange(entry.copy(startYm = it)) },
                label = { Text("Start (YYYY-MM)") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                entry.endYm,
                { onChange(entry.copy(endYm = it)) },
                label = { Text("End (blank = current)") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        entry.bullets.forEachIndexed { bulletIndex, bullet ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    bullet,
                    { updated ->
                        val bullets = entry.bullets.toMutableList()
                        bullets[bulletIndex] = updated
                        onChange(entry.copy(bullets = bullets))
                    },
                    label = { Text("Bullet ${bulletIndex + 1}") },
                    modifier = Modifier.weight(1f),
                    minLines = 2,
                )
                IconButton(onClick = {
                    val bullets = entry.bullets.toMutableList()
                    bullets.removeAt(bulletIndex)
                    onChange(entry.copy(bullets = bullets))
                }) { Icon(Icons.Filled.Close, contentDescription = "Remove bullet") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                bulletDraft,
                { bulletDraft = it },
                label = { Text("Add bullet") },
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    val value = bulletDraft.trim()
                    if (value.isNotEmpty()) {
                        onChange(entry.copy(bullets = entry.bullets + value))
                        bulletDraft = ""
                    }
                },
                enabled = bulletDraft.isNotBlank(),
            ) { Text("Add") }
        }
        HorizontalDivider()
    }
}

@Composable
private fun EducationEditor(
    entry: EducationEntry,
    onChange: (EducationEntry) -> Unit,
    onRemove: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                entry.institution.ifBlank { "New education" },
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRemove) { Text("Remove") }
        }
        OutlinedTextField(
            entry.institution,
            { onChange(entry.copy(institution = it)) },
            label = { Text("Institution") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            entry.credential,
            { onChange(entry.copy(credential = it)) },
            label = { Text("Degree / credential") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                entry.startYm,
                { onChange(entry.copy(startYm = it)) },
                label = { Text("Start") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                entry.endYm,
                { onChange(entry.copy(endYm = it)) },
                label = { Text("End") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        HorizontalDivider()
    }
}
