package com.jobradar.app.data

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.net.HttpURLConnection
import java.net.URL

/** Result of one backend CV import call. No CV text or PII is ever logged. */
sealed interface CvImportResult {
    data class Success(
        val cv: StructuredCvProfile,
        /** Real status reported by the service, e.g. "completed" or "processing". */
        val status: String,
        /** Real stage reported by the service, e.g. "layout_analysis". */
        val stage: String,
        val diagnostics: List<String>,
    ) : CvImportResult

    data class Failure(val error: String) : CvImportResult
}

/**
 * Multipart CV import against the configured backend. Uses only platform APIs
 * (HttpURLConnection) and the already-present kotlinx.serialization dependency.
 * The base URL is read from SharedPreferences "api_base_url"; when it is unset
 * the Android emulator host default is used.
 */
object CvImportClient {

    const val DEFAULT_BASE_URL = "http://10.0.2.2:8000"
    const val ENDPOINT = "/api/v1/profiles/import"
    const val PREFS_KEY = "api_base_url"
    const val TOKEN_PREFS_KEY = "api_auth_token"

    fun authToken(preferences: SharedPreferences): String =
        preferences.getString(TOKEN_PREFS_KEY, null)?.trim().orEmpty()

    fun isDebuggable(context: android.content.Context): Boolean =
        (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    fun isAllowedUrl(url: URL, allowHttp: Boolean): Boolean {
        val allowedProtocols = if (allowHttp) setOf("http", "https") else setOf("https")
        return url.protocol in allowedProtocols && url.host.isNotBlank()
    }

    fun baseUrl(preferences: SharedPreferences): String =
        preferences.getString(PREFS_KEY, null)?.trim()?.takeIf { it.isNotBlank() }?.trimEnd('/')
            ?: DEFAULT_BASE_URL

    fun authToken(preferences: SharedPreferences): String =
        preferences.getString(TOKEN_PREFS_KEY, null)?.trim().orEmpty()

    fun isDebuggable(context: Context): Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /** Release builds are https-only; debug builds may also talk to a local http backend. */
    fun isAllowedUrl(url: URL, allowHttp: Boolean): Boolean {
        val allowedProtocols = if (allowHttp) setOf("http", "https") else setOf("https")
        return url.protocol in allowedProtocols && url.host.isNotBlank()
    }

    suspend fun import(
        preferences: SharedPreferences,
        fileName: String,
        bytes: ByteArray,
        mimeType: String,
        allowHttp: Boolean = false,
    ): CvImportResult = withContext(Dispatchers.IO) {
        val base = baseUrl(preferences)
        val parsedUrl = runCatching { URL(base + ENDPOINT) }.getOrNull()
        if (parsedUrl == null || !isAllowedUrl(parsedUrl, allowHttp)) {
            return@withContext CvImportResult.Failure(
                if (allowHttp) "Set a valid http(s) API base URL in Settings."
                if (allowHttp) "Set a valid API base URL in Settings (for example $DEFAULT_BASE_URL)."
                else "Release builds require an https:// API base URL in Settings.",
            )
        }

        var connection: HttpURLConnection? = null
        try {
            connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 30_000
                doInput = true
                doOutput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "APPLYALLAI/0.2 cv-import")
                val token = authToken(preferences)
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            val boundary = "----ApplyAllAiBoundary${System.currentTimeMillis().toString(16)}"
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            val safeName = fileName.replace(Regex("""[\r\n"]"""), "_").take(180)
            val safeMime = mimeType.replace(Regex("""[\r\n"]"""), "").take(120)
                .ifBlank { "application/octet-stream" }
            connection.outputStream.use { output ->
                output.write(
                    (
                        "--$boundary\r\n" +
                            "Content-Disposition: form-data; name=\"file\"; filename=\"$safeName\"\r\n" +
                            "Content-Type: $safeMime\r\n\r\n"
                        ).toByteArray(Charsets.UTF_8),
                )
                output.write(bytes)
                output.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
                output.flush()
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                return@withContext CvImportResult.Failure(
                    "Import failed (HTTP $code). Paste CV text or enter details manually.",
                )
            }
            val body = connection.inputStream.use { it.readBytes() }
            parseResponse(String(body, Charsets.UTF_8))
        } catch (_: Exception) {
            CvImportResult.Failure(
                "Could not reach the import service. Paste CV text or enter details manually.",
            )
        } finally {
            connection?.disconnect()
        }
    }

    private fun parseResponse(body: String): CvImportResult {
        val root = runCatching { Json.parseToJsonElement(body).jsonObject }
            .getOrElse {
                return CvImportResult.Failure(
                    "The import service returned an unreadable response. Paste CV text or enter details manually.",
                )
            }
        val status = root.firstStr("status", "state", "import_status") ?: "completed"
        val stage = root.firstStr("stage", "current_stage", "phase", "step")
        val diagnostics = collectDiagnostics(root)
        if (status.equals("failed", true) || status.equals("error", true) ||
            status.equals("rejected", true)
        ) {
            val message = root.firstStr("error", "message", "detail")
                ?.takeIf { safeToShow(it) }
            return CvImportResult.Failure(
                message ?: "The import service could not parse this file. Paste text or enter details manually.",
            )
        }
        val profileObj = root.obj("profile") ?: root.obj("data") ?: root.obj("cv") ?: root
        val experiences = parseExperiences(profileObj)
        val bullets = sanitise(profileObj.strings("bullets")).ifEmpty {
            experiences.flatMap { it.bullets }
        }
        val cv = StructuredCvProfile(
            fullName = profileObj.firstStr("fullName", "full_name", "name").orEmpty(),
            contactEmail = profileObj.firstStr("contactEmail", "email", "contact_email").orEmpty(),
            phone = profileObj.firstStr("phone", "mobile", "phone_number").orEmpty(),
            location = profileObj.firstStr("location", "city", "address").orEmpty(),
            linkedinUrl = profileObj.firstStr("linkedinUrl", "linkedin_url", "linkedin").orEmpty(),
            summary = profileObj.firstStr("summary", "professional_summary", "objective").orEmpty(),
            experiences = experiences,
            education = parseEducation(profileObj),
            certifications = sanitise(profileObj.strings("certifications", "certificates")),
            projects = sanitise(profileObj.strings("projects")),
            skills = sanitise(profileObj.strings("skills"))
                .map { it.lowercase() }
                .distinct(),
            bullets = bullets,
            diagnostics = diagnostics,
        )
        return CvImportResult.Success(cv, status, stage.orEmpty(), diagnostics)
    }

    private fun parseExperiences(obj: JsonObject): List<ExperienceEntry> {
        val array = obj.array("experiences") ?: obj.array("work_experience")
        ?: obj.array("employment") ?: obj.array("work_history") ?: return emptyList()
        return array.mapNotNull { element ->
            val entry = element as? JsonObject ?: return@mapNotNull null
            ExperienceEntry(
                employer = entry.firstStr("employer", "company", "organization", "organisation").orEmpty(),
                title = entry.firstStr("title", "role", "position", "job_title").orEmpty(),
                startYm = normaliseYm(entry.firstStr("startYm", "start_ym", "start_date", "from", "start")),
                endYm = normaliseYm(entry.firstStr("endYm", "end_ym", "end_date", "to", "end")),
                bullets = sanitise(
                    entry.strings("bullets").ifEmpty { entry.strings("achievements") },
                ),
            )
        }.filter { it.employer.isNotBlank() || it.title.isNotBlank() || it.bullets.isNotEmpty() }
    }

    private fun parseEducation(obj: JsonObject): List<EducationEntry> {
        val array = obj.array("education") ?: obj.array("education_history") ?: return emptyList()
        return array.mapNotNull { element ->
            val entry = element as? JsonObject ?: return@mapNotNull null
            EducationEntry(
                institution = entry.firstStr("institution", "school", "university", "name").orEmpty(),
                credential = entry.firstStr("credential", "degree", "qualification", "field", "title").orEmpty(),
                startYm = normaliseYm(entry.firstStr("startYm", "start_ym", "start_date", "from")),
                endYm = normaliseYm(entry.firstStr("endYm", "end_ym", "end_date", "to")),
            )
        }.filter { it.institution.isNotBlank() || it.credential.isNotBlank() }
    }

    private fun collectDiagnostics(root: JsonObject): List<String> {
        val result = mutableListOf<String>()
        root.strings("diagnostics", "warnings", "notes", "errors").forEach { result.add(it) }
        root.obj("diagnostics")?.let { obj ->
            listOf("warnings", "errors", "notes", "messages").forEach { key ->
                result.addAll(obj.strings(key))
            }
        }
        root.strings("stage_history", "stages").forEach { result.add("Stage: $it") }
        root.firstStr("stage", "current_stage", "phase")?.let { result.add("Backend stage: $it") }
        return result.distinct().take(40)
    }

    private fun normaliseYm(value: String?): String {
        if (value.isNullOrBlank() || value.contains("present", true) || value.contains("current", true)) {
            return ""
        }
        val match = Regex("""(19|20)\d{2}[/\-]\d{1,2}""").find(value) ?: return ""
        val parts = Regex("""[/\-]""").split(match.value)
        val month = parts.getOrNull(1)?.toIntOrNull() ?: return ""
        if (month !in 1..12) return ""
        return "${parts[0]}-${"%02d".format(month)}"
    }

    /** Never turn a header, email or LinkedIn URL into a bullet. */
    private fun sanitise(values: List<String>): List<String> = values
        .map { it.trim().trimStart('-', '•', '*').trim() }
        .filter {
            it.isNotBlank() && it.length <= 600 && !it.contains('@') &&
                !it.contains("linkedin.com", true)
        }
        .distinct()

    private fun safeToShow(message: String): Boolean =
        message.length <= 240 && !message.contains('@') && !message.contains("linkedin.com", true)

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotBlank() }

    private fun JsonObject.firstStr(vararg keys: String): String? {
        keys.forEach { key -> str(key)?.let { return it } }
        return null
    }

    private fun JsonObject.strings(vararg keys: String): List<String> {
        keys.forEach { key ->
            val element: JsonElement? = this[key]
            if (element is JsonArray) {
                return element.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf { value -> value.isNotBlank() } }
            }
            if (element is JsonPrimitive && element.isString) {
                return element.content.split(Regex("""[,\n;]""")).map { it.trim() }
                    .filter { it.isNotBlank() }
            }
        }
        return emptyList()
    }
}
