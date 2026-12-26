package com.jobradar.app

import com.jobradar.app.data.ORIGIN_MASTER
import androidx.lifecycle.viewModelScope
import com.jobradar.app.data.Profile
import com.jobradar.app.data.VersionSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Master profile save moved out of the god ViewModel (gap 10). */
fun RadarViewModel.saveMasterProfile(updatedProfile: Profile, updatedTargetTitles: List<String>) {
    val versionId = java.util.UUID.randomUUID().toString()
    val now = System.currentTimeMillis()
    val persona = state.activePersona.copy(targetTitles = updatedTargetTitles)
    val personas = state.personas.map { if (it.id == persona.id) persona else it }
    val review = state.review
    val audit = buildAudit(review, persona)
    update {
        it.copy(
            profile = updatedProfile,
            audit = audit,
            personas = personas,
            masterVersionId = versionId,
            currentVersionId = versionId,
            baselineScore = audit.displayedTotal,
            versions = listOf(
                VersionSummary(
                    versionId = versionId,
                    label = "Master Profile · edited",
                    origin = ORIGIN_MASTER,
                    score = audit.displayedTotal,
                    band = audit.band.label,
                    createdAt = now,
                ),
            ) + it.versions,
            showProfileEditor = false,
            message = "Master profile saved",
        )
    }
    viewModelScope.launch {
        withContext(Dispatchers.IO) {
            store.saveMaster(
                versionId = versionId,
                profile = updatedProfile,
                audit = audit,
                review = review,
                label = "Master Profile · edited",
                summary = "Edited via profile editor",
            )
        }
        if (updatedTargetTitles != state.activePersona.targetTitles || updatedProfile.skills != (state.profile?.skills ?: emptyList<String>())) {
            refreshLiveFeed(false)
        }
    }
}