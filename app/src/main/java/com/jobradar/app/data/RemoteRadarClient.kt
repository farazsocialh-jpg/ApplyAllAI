package com.jobradar.app.data

import android.content.SharedPreferences
import com.jobradar.core.contracts.ProcessingConsent
import kotlinx.serialization.json.JsonObject

/**
 * Result of one remote request. Failures are values, never exceptions.
 *
 * The former backend endpoints were removed for the zero-middleman
 * architecture. Local `:core` engines (tailoring, Fact-Diff, templates, PDF
 * export) already produce the on-screen result, so these methods keep their
 * signatures but report that remote processing is unavailable.
 */
sealed interface RemoteOutcome<out T> {
    data class Ok<T>(val value: T) : RemoteOutcome<T>
    data class Error(val message: String) : RemoteOutcome<Nothing>
}

/** Backend tailoring mapped onto the local review model. */
data class RemoteTailor(
    val bulletOrder: List<Int>,
    val matchedKeywords: List<String>,
    val questions: List<String>,
)

/** One Inside Track contact. */
data class RemoteContact(
    val contactId: String,
    val name: String,
    val roleTitle: String,
    val email: String,
    val verification: String,
    val catchAllDomain: Boolean,
    val sourceNote: String,
)

/** A server-compiled PDF with the ATS parse score taken from the headers. */
data class RemoteCvPdf(val bytes: ByteArray, val atsScore: Double?)

object RemoteRadarClient {

    private const val OFFLINE = "Remote processing is not available on-device."

    fun backendTemplate(templateId: String): String = when (templateId) {
        "swiss-classic" -> "classic"
        "technical" -> "technical"
        "compact" -> "compact"
        "executive" -> "executive"
        "academic" -> "academic"
        "analytical", "international" -> "modern"
        else -> "modern"
    }

    suspend fun tailor(
        preferences: SharedPreferences,
        jobId: String,
        jobDescription: String,
        masterFacts: List<String>,
        allowHttp: Boolean,
        consent: ProcessingConsent = ProcessingConsent.DENY_ALL,
    ): RemoteOutcome<RemoteTailor> = RemoteOutcome.Error(OFFLINE)

    suspend fun research(
        preferences: SharedPreferences,
        jobId: String,
        companyDomain: String,
        contactName: String,
        contactRole: String,
        allowHttp: Boolean,
        consent: ProcessingConsent = ProcessingConsent.DENY_ALL,
    ): RemoteOutcome<RemoteContact> = RemoteOutcome.Error(OFFLINE)

    suspend fun cvPdf(
        preferences: SharedPreferences,
        resume: JsonObject,
        templateId: String,
        allowHttp: Boolean,
        consent: ProcessingConsent = ProcessingConsent.DENY_ALL,
    ): RemoteOutcome<ByteArray> = RemoteOutcome.Error(OFFLINE)

    suspend fun cvExportPdf(
        preferences: SharedPreferences,
        resume: JsonObject,
        templateId: String,
        allowHttp: Boolean,
        consent: ProcessingConsent = ProcessingConsent.DENY_ALL,
    ): RemoteOutcome<RemoteCvPdf> = RemoteOutcome.Error(OFFLINE)

    suspend fun coverPdf(
        preferences: SharedPreferences,
        fullName: String,
        company: String,
        role: String,
        paragraphs: List<String>,
        allowHttp: Boolean,
        consent: ProcessingConsent = ProcessingConsent.DENY_ALL,
    ): RemoteOutcome<ByteArray> = RemoteOutcome.Error(OFFLINE)

    suspend fun patchPreferences(
        preferences: SharedPreferences,
        patch: JsonObject,
        allowHttp: Boolean,
        consent: ProcessingConsent = ProcessingConsent.DENY_ALL,
    ): RemoteOutcome<Boolean> = RemoteOutcome.Error(OFFLINE)
}
