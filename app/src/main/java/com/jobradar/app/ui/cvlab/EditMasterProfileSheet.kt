package com.jobradar.app.ui.cvlab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.Profile

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditMasterProfileSheet(state: RadarUiState, vm: RadarViewModel) {
    if (!state.showProfileEditor) return
    val profile = state.profile ?: return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var fullName by remember { mutableStateOf(profile.fullName) }
    var contactEmail by remember { mutableStateOf(profile.contactEmail) }
    var phone by remember { mutableStateOf(profile?.phone ?: "") }
    var location by remember { mutableStateOf(profile?.location ?: "") }
    var summary by remember { mutableStateOf(profile?.summary ?: "") }
    var skillsText by remember { mutableStateOf(profile?.skills?.joinToString(", ") ?: "") }
    var targetsText by remember { mutableStateOf(state.activePersona.targetTitles.joinToString(", ")) }
    ModalBottomSheet(onDismissRequest = { vm.closeProfileEditor() }, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Edit Master Profile", style = androidx.compose.material3.MaterialTheme.typography.titleLarge)
            OutlinedTextField(fullName, { fullName = it }, label = { Text("Full name") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(contactEmail, { contactEmail = it }, label = { Text("Email") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(phone, { phone = it }, label = { Text("Phone") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(location, { location = it }, label = { Text("Location") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(summary, { summary = it }, label = { Text("Summary") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
            OutlinedTextField(skillsText, { skillsText = it }, label = { Text("Skills (comma separated)") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(targetsText, { targetsText = it }, label = { Text("Target roles (comma separated)") }, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { vm.closeProfileEditor() }) { Text("Cancel") }
                Button(onClick = {
                    val updated = profile.copy(
                        fullName = fullName,
                        contactEmail = contactEmail,
                        phone = phone,
                        location = location,
                        summary = summary,
                        skills = skillsText.split(",").map { it.trim() }.filter { it.isNotBlank() },
                    )
                    val titles = targetsText.split(",").map { it.trim() }.filter { it.isNotBlank() }
                    vm.saveMasterProfile(updated, titles)
                }) { Text("Save") }
            }
        }
    }
}
