package com.jobradar.app.data

import android.content.SharedPreferences
import com.jobradar.core.contracts.ProcessingConsent
import com.jobradar.core.contracts.ProcessingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Result of one live backend call. Failures are values, never exceptions. */
sealed interface RemoteOutcome<out T> {
    data class Ok<T>(val value: T) : RemoteOutcome<T>
    data class Error(val message: String) : RemoteOutcome<Nothing>
}

/**
 * Backend tailoring mapped onto the local review model: the order in which the
 * service ranked the verified profile facts, its keyword hits and the claims
 * that still need evidence.
 */
data class RemoteTailor(
    val bulletOrder: List<Int>,
    val matchedKeywords: List<String>,
    val questions: List<String>,
)

/** One Inside Track contact returned by `POST /api/v1/jobs/{id}/research`. */
data class RemoteContact(
    val contactId: String,
    val name: String,
    val roleTitle: String,
    val email: String,
    val verification: String,
    val catchAllDomain: Boolean,
    val sourceNote: String,
)

/**
 * Live v2.4 backend calls (tailor, Inside Track research, Typst exports and
 * preference sync) using only platform APIs, mirroring [CvImportClient].
 *
 * Every method returns [RemoteOutcome.Error] instead of throwing, so the
 * ViewModel can keep its local `:core` engines as an offline fallback.
 */
object RemoteRadarClient {

    private const val TAILOR = "/api/v1/jobs/%s/tailor"
    private const val RESEARCH = "/api/v1/jobs/%s/research"
    private const val CV_EXPORT_PDF = "/api/v1/cv/export-pdf"
    private const val COVER_EXPORTS = "/api/v1/cover-letter-exports"
    private const val PREFERENCES = "/api/v1/settings/preferences"

    /** The backend's seven Typst templates, keyed by the local template ids. */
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
    ): RemoteOutcome<RemoteTailor> = withContext(Dispatchers.IO) {
        if (!consent.allows(ProcessingMode.REMOTE_TAILORING)) {
            return@withContext consentDenied(ProcessingMode.REMOTE_TAILORING)
        }
        val payload = buildJsonObject {
            put("job_description", jobDescription)
            put("master_facts", JsonArray(masterFacts.map { JsonPrimitive(it) }))
        }
        val response = send(
            preferences = preferences,
            method = "POST",
            path = TAILOR.format(encode(jobId)),
            payload = payload,
            allowHttp = allowHttp,
        ) ?: return@withContext RemoteOutcome.Error("Could not reach the tailoring service.")
        if (response.code !in 200..299) {
            return@withContext RemoteOutcome.Error(problemDetail(response))
        }
        val root = runCatching { Json.parseToJsonElement(response.body).jsonObject }.getOrNull()
            ?: return@withContext RemoteOutcome.Error("Tailoring response was unreadable.")

        val order = mutableListOf<Int>()
        val keywords = mutableListOf<String>()
        (root["changes"] as? JsonArray)?.forEach { element ->
            val change = element as? JsonObject ?: return@forEach
            val text = change.text("text") ?: return@forEach
            val index = masterFacts.indexOfFirst { it.trim().equals(text.trim(), ignoreCase = true) }
            if (index >= 0 && index !in order) order += index
            (change["matched_keywords"] as? JsonArray)?.forEach { keyword ->
                keyword.text()?.takeIf { it.isNotBlank() && it !in keywords }?.let { keywords += it }
            }
        }

        val factDiff = root["fact_diff"] as? JsonObject
        val questions = buildList {
            (factDiff?.get("contradicted") as? JsonArray)?.forEach { claim ->
                claim.text()?.takeIf { it.isNotBlank() }?.let {
                    add("This claim contradicts your profile: \"$it\". What is the correct evidence?")
                }
            }
            (factDiff?.get("scope_violations") as? JsonArray)?.forEach { claim ->
                claim.text()?.takeIf { it.isNotBlank() }?.let {
                    add("This claim goes beyond the role's scope: \"$it\". Can you support it?")
                }
            }
        }
        RemoteOutcome.Ok(RemoteTailor(order, keywords.take(12), questions.distinct()))
    }

    suspend fun research(
        preferences: SharedPreferences,
        jobId: String,
        companyDomain: String,
        contactName: String,
        contactRole: String,
        allowHttp: Boolean,
        consent: ProcessingConsent = ProcessingConsent.DENY_ALL,
    ): RemoteOutcome<RemoteContact> = withContext(Dispatchers.IO) {
        if (!consent.allows(ProcessingMode.REMOTE_RESEARCH)) {
            return@withContext consentDenied(ProcessingMode.REMOTE_RESEARCH)
        }
        val payload = buildJsonObject {
            put("company_domain", companyDomain.trim())
            if (contactName.isNotBlank()) put("contact_name", contactName.trim())
            if (contactRole.isNotBlank()) put("contact_role", contactRole.trim())
        }
        val response = send(
            preferences = preferences,
            method = "POST",
            path = RESEARCH.format(encode(jobId)),
            payload = payload,
            allowHttp = allowHttp,
        ) ?: return@withContext RemoteOutcome.Error("Could not reach the Inside Track service.")
        if (response.code !in 200..299) {
            return@withContext RemoteOutcome.Error(problemDetail(response))
        }
        val root = runCatching { Json.parseToJsonElement(response.body).jsonObject }.getOrNull()
            ?: return@withContext RemoteOutcome.Error("Inside Track response was unreadable.")
        val contact = root["contact"] as? JsonObject
            ?: return@withContext RemoteOutcome.Error("The service returned no contact.")
        val email = contact.text("email").orEmpty()
        if (email.isBlank()) {
            return@withContext RemoteOutcome.Error("The service could not verify an email for that domain.")
        }
        RemoteOutcome.Ok(
            RemoteContact(
                contactId = contact.text("id") ?: jobId,
                name = contact.text("name").orEmpty(),
                roleTitle = contact.text("role_title").orEmpty(),
                email = email,
                verification = contact.text("verification").orEmpty(),
                catchAllDomain = contact.boolean("catch_all_domain"),
                sourceNote = contact.text("source_note") ?: "Backend Inside Track",
            ),
        )
    }

    /** A server-compiled PDF with the ATS parse score taken from the headers. */
    data class RemoteCvPdf(val bytes: ByteArray, val atsScore: Double?)

    /** Compile the CV with the server Typst pipeline and download the PDF bytes. */
    suspend fun cvPdf(
        preferences: SharedPreferences,
        resume: JsonObject,
        templateId: String,
        allowHttp: Boolean,
        consent: ProcessingConsent = ProcessingConsent.DENY_ALL,
    ): RemoteOutcome<ByteArray> = when (
        val result = cvExportPdf(preferences, resume, templateId, allowHttp, consent)
    ) {
        is RemoteOutcome.Ok -> RemoteOutcome.Ok(result.value.bytes)
        is RemoteOutcome.Error -> result
    }

    /**
     * POST the resume to `/api/v1/cv/export-pdf`.  A compiled export answers
     * with PDF bytes; anything else (Typst missing, invalid document) returns
     * an [RemoteOutcome.Error] so the caller keeps its local render.
     */
    suspend fun cvExportPdf(
        preferences: SharedPreferences,
        resume: JsonObject,
        templateId: String,
        allowHttp: Boolean,
        consent: ProcessingConsent = ProcessingConsent.DENY_ALL,
    ): RemoteOutcome<RemoteCvPdf> = withContext(Dispatchers.IO) {
        if (!consent.allows(ProcessingMode.REMOTE_CV_EXPORT)) {
            return@withContext consentDenied(ProcessingMode.REMOTE_CV_EXPORT)
        }
        val payload = buildJsonObject {
            put("resume", resume)
            put("template", backendTemplate(templateId))
            put("compile", true)
        }
        val response = sendBytes(preferences, "POST", CV_EXPORT_PDF, payload, allowHttp)
            ?: return@withContext RemoteOutcome.Error("Could not reach the Typst export service.")
        if (response.code !in 200..299) {
            return@withContext RemoteOutcome.Error(problemDetail(response.code, response.text))
        }
        if (!response.contentType.lowercase().contains("application/pdf")) {
            val reason = runCatching {
                Json.parseToJsonElement(response.text).jsonObject["reason"]?.jsonPrimitive?.content
            }.getOrNull() ?: "typst_unavailable"
            return@withContext RemoteOutcome.Error("Server Typst compile unavailable ($reason).")
        }
        val bytes = response.body
        val header = bytes.copyOfRange(0, minOf(5, bytes.size))
        if (String(header, Charsets.US_ASCII) != "%PDF-") {
            return@withContext RemoteOutcome.Error("The server returned a non-PDF export.")
        }
        RemoteOutcome.Ok(RemoteCvPdf(bytes, response.header("x-ats-score")?.toDoubleOrNull()))
    }

    /** Ask the server for the cover-letter export; PDF bytes only when compiled. */
    suspend fun coverPdf(
        preferences: SharedPreferences,
        fullName: String,
        company: String,
        role: String,
        paragraphs: List<String>,
        allowHttp: Boolean,
        consent: ProcessingConsent = ProcessingConsent.DENY_ALL,
    ): RemoteOutcome<ByteArray> = withContext(Dispatchers.IO) {
        if (!consent.allows(ProcessingMode.REMOTE_COVER_LETTER)) {
            return@withContext consentDenied(ProcessingMode.REMOTE_COVER_LETTER)
        }
        val payload = buildJsonObject {
            put("full_name", fullName)
            put("company", company)
            put("role", role)
            put("body", paragraphs.joinToString("\n\n"))
            put("template", "classic")
        }
        val response = send(preferences, "POST", COVER_EXPORTS, payload, allowHttp)
            ?: return@withContext RemoteOutcome.Error("Could not reach the cover-letter export service.")
        if (response.code !in 200..299) {
            return@withContext RemoteOutcome.Error(problemDetail(response))
        }
        val root = runCatching { Json.parseToJsonElement(response.body).jsonObject }.getOrNull()
            ?: return@withContext RemoteOutcome.Error("Export response was unreadable.")
        val presigned = (root["presigned"] as? JsonObject)?.text("url")
        if (presigned == null || !presigned.startsWith("http")) {
            return@withContext RemoteOutcome.Error("The cover letter was not compiled to a PDF.")
        }
        val bytes = download(presigned)
            ?: return@withContext RemoteOutcome.Error("Could not download the compiled cover letter.")
        RemoteOutcome.Ok(bytes)
    }

    /** Best-effort PATCH of the stored settings document. */
    suspend fun patchPreferences(
        preferences: SharedPreferences,
        patch: JsonObject,
        allowHttp: Boolean,
        consent: ProcessingConsent = ProcessingConsent.DENY_ALL,
    ): RemoteOutcome<Boolean> = withContext(Dispatchers.IO) {
        if (!consent.allows(ProcessingMode.REMOTE_PREFERENCES)) {
            return@withContext consentDenied(ProcessingMode.REMOTE_PREFERENCES)
        }
        val response = send(preferences, "PATCH", PREFERENCES, patch, allowHttp)
            ?: return@withContext RemoteOutcome.Error("Could not reach the settings service.")
        if (response.code !in 200..299) {
            return@withContext RemoteOutcome.Error(problemDetail(response))
        }
        RemoteOutcome.Ok(true)
    }

    private data class HttpResponse(val code: Int, val body: String)

    private data class ByteResponse(
        val code: Int,
        val body: ByteArray,
        val contentType: String,
        val headers: Map<String, String>,
    ) {
        val text: String get() = String(body, Charsets.UTF_8)
        fun header(name: String): String? = headers[name.lowercase()]
    }

    private fun sendBytes(
        preferences: SharedPreferences,
        method: String,
        path: String,
        payload: JsonObject,
        allowHttp: Boolean,
    ): ByteResponse? {
        val token = CvImportClient.authToken(preferences)
        if (token.isBlank()) return null
        val base = CvImportClient.baseUrl(preferences)
        val parsedUrl = runCatching { URL(base + path) }.getOrNull() ?: return null
        if (!CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) return null
        var connection: HttpURLConnection? = null
        return try {
            connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 10_000
                readTimeout = 60_000
                doInput = true
                doOutput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/pdf, application/json")
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 remote")
                setRequestProperty("Authorization", "Bearer $token")
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            val headers = (connection.headerFields ?: emptyMap())
                .mapKeys { (key, _) -> key?.lowercase().orEmpty() }
                .mapValues { (_, value) -> value?.firstOrNull().orEmpty() }
            ByteResponse(
                code = code,
                body = bytes,
                contentType = connection.contentType.orEmpty(),
                headers = headers,
            )
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun send(
        preferences: SharedPreferences,
        method: String,
        path: String,
        payload: JsonObject,
        allowHttp: Boolean,
    ): HttpResponse? {
        val token = CvImportClient.authToken(preferences)
        if (token.isBlank()) return null
        val base = CvImportClient.baseUrl(preferences)
        val parsedUrl = runCatching { URL(base + path) }.getOrNull() ?: return null
        if (!CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) return null
        var connection: HttpURLConnection? = null
        return try {
            connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 10_000
                readTimeout = 30_000
                doInput = true
                doOutput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 remote")
                setRequestProperty("Authorization", "Bearer $token")
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            HttpResponse(code, body)
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun download(url: String): ByteArray? = runCatching {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            useCaches = false
        }
        try {
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private fun consentDenied(mode: ProcessingMode): RemoteOutcome.Error =
        RemoteOutcome.Error(
            "Remote processing is off for ${mode.wire.lowercase().replace('_', ' ')}. " +
                "Grant consent for this purpose before sending data.",
        )

    private fun problemDetail(response: HttpResponse): String =
        problemDetail(response.code, response.body)

    private fun problemDetail(code: Int, body: String): String {
        val detail = runCatching {
            Json.parseToJsonElement(body).jsonObject["detail"]?.jsonPrimitive?.content
        }.getOrNull()
        return detail ?: "Request failed (HTTP $code)."
    }

    private fun encode(value: String): String = URLEncoder.encode(value.trim(), "UTF-8")

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()

    private fun JsonObject.boolean(key: String): Boolean =
        (this[key] as? JsonPrimitive)?.content?.equals("true", ignoreCase = true) == true

    private fun JsonElement.text(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
}
