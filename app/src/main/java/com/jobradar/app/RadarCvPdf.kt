package com.jobradar.app

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.jobradar.app.data.PdfExport
import com.jobradar.app.data.summary
import com.jobradar.core.templates.AtsTemplateStudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** CV preview rendering moved out of the god ViewModel (gap 10). */
fun RadarViewModel.renderCvPreview(templateId: String = state.selectedTemplate) {
    val profile = state.profile ?: return
    val audit = state.audit
    val context = getApplication<Application>()
    viewModelScope.launch {
        val file = withContext(Dispatchers.IO) {
            PdfExport.pendingCv(
                context = context,
                profile = profile,
                audit = audit,
                templateId = templateId,
                summary = profile.summary,
                bullets = profile.bullets,
                skills = profile.skills,
                fileName = "pending-$templateId.pdf",
            )
        }
        update { it.copy(previewPdfPath = file.absolutePath) }
    }
}

/** CV export moved out of the god ViewModel (gap 10). */
fun RadarViewModel.exportCv(templateId: String = state.selectedTemplate) {
    val profile = state.profile ?: return
    val audit = state.audit
    val template = AtsTemplateStudio.template(templateId)
    val context = getApplication<Application>()
    viewModelScope.launch {
        val outcome = runCatching {
            withContext(Dispatchers.IO) {
                PdfExport.exportCvServerFirst(
                    context = context,
                    preferences = preferences,
                    profile = profile,
                    audit = audit,
                    templateId = template.id,
                    summary = "",
                    bullets = profile.bullets,
                )
            }
        }
        val result = outcome.getOrElse { error ->
            update { it.copy(message = error.message ?: "Export blocked by preflight") }
            return@launch
        }
        val file = result.file
        val location = withContext(Dispatchers.IO) {
            PdfExport.publish(context, file, file.name)
        }
        val record = PdfExport.record(
            kind = PdfExport.KIND_CV,
            label = "Current CV",
            templateId = template.id,
            fileName = file.name,
        )
        withContext(Dispatchers.IO) { store.addExport(record) }
        update {
            it.copy(
                exports = listOf(record.summary()) + it.exports,
                lastExportedPdfPath = file.absolutePath,
                message = "CV saved · $location · ${result.badge}",
            )
        }
    }
}