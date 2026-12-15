package com.jobradar.app.data

import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL

/** Typed result of a phase-intelligence call. Failures are values, never exceptions. */
sealed interface PhaseOutcome<out T> {
    data class Ok<T>(val value: T) : PhaseOutcome<T>
    data class Error(val message: String) : PhaseOutcome<Nothing>
}

/** Evidence-aware match result returned by POST /api/v1/match/score. */
data class PhaseMatchResult(
    val overallScore: Double,
    val mandatoryCoverage: Double,
    val preferredCoverage: Double,
    val matchedMandatory: List<String>,
    val missingMandatory: List<String>,
    val matchedPreferred: List<String>,
    val experienceCompatible: Boolean?,
    val seniorityCompatible: Boolean?,
    val locationCompatible: Boolean?,
    val authorizationCompatible: Boolean?,
    val reasons: List<String>,
    val missingSkills: List<String>,
)

/** Sponsorship classification returned by POST /api/v1/jobs/sponsorship. */
data class PhaseSponsorshipResult(
    val state: String,
    val evidence: List<String>,
    val requiresExistingAuthorisation: Boolean,
)

/** Remote eligibility returned by POST /api/v1/jobs/remote. */
data class PhaseRemoteResult(
    val arrangement: String?,
    val allowedCountries: List<String>,
    val restricted: Boolean,
    val timeZoneRestrictions: List<String>,
    val residencyRequired: Boolean,
    val relocationRequired: Boolean,
    val worldwide: Boolean,
    val evidence: List<String>,
)

/** Skills-gap analysis returned by POST /api/v1/career/skills-gap. */
data class PhaseSkillsGapResult(
    val targetSkills: List<String>,
    val matched: List<String>,
    val missing: List<String>,
    val extra: List<String>,
    val coverage: Double,
    val learningPriorities: List<String>,
)

/**
 * Live Phase 1-6 intelligence calls, mirroring [RemoteRadarClient]: platform
 * APIs only, no second networking stack, failures become [PhaseOutcome.Error].
 */
object PhaseIntelligenceClient {

    private const val MATCH = "/api/v1/match/score"
    private const val SPONSORSHIP = "/api/v1/jobs/sponsorship"
    private const val REMOTE = "/api/v1/jobs/remote"
    private const val SKILLS_GAP = "/api/v1/career/skills-gap"
    private const val TRANSFERABLE = "/api/v1/career/transferable"
    private const val FAMILY = "/api/v1/career/family"
    private const val COVER_LETTER = "/api/v1/cover-letter/generate"
    private const val SOURCES = "/api/v1/sources/registry"

    suspend fun sourceRegistry(
        preferences: SharedPreferences,
        allowHttp: Boolean,
    ): PhaseOutcome<Int> = withContext(Dispatchers.IO) {
        val token = CvImportClient.authToken(preferences)
        if (token.isBlank()) return@withContext PhaseOutcome.Error("Not signed in.")
        val base = CvImportClient.baseUrl(preferences)
        val url = runCatching { URL(base + SOURCES) }.getOrNull() ?: return@withContext PhaseOutcome.Error("Invalid backend URL.")
        if (!CvImportClient.isAllowedUrl(url, allowHttp)) return@withContext PhaseOutcome.Error("Backend URL not allowed.")
        var connection: HttpURLConnection? = null
        return@withContext try {
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 30_000
                doInput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 phase")
                setRequestProperty("Authorization", "Bearer $token")
            }
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            if (code !in 200..299) PhaseOutcome.Error("Request failed (HTTP $code).")
            else {
                val o = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
                val count = o?.get("sources")?.jsonArray?.size
                    ?: o?.get("count")?.jsonPrimitive?.content?.toIntOrNull()
                    ?: 0
                PhaseOutcome.Ok(count)
            }
        } catch (e: Exception) {
            PhaseOutcome.Error(e.message ?: "Network error.")
        } finally {
            connection?.disconnect()
        }
    }

    suspend fun matchScore(
        preferences: SharedPreferences,
        profileSkills: Map<String, String>,
        jobRequired: List<String>,
        jobPreferred: List<String> = emptyList(),
        allowHttp: Boolean,
    ): PhaseOutcome<PhaseMatchResult> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("profile_skills", buildJsonObject { profileSkills.forEach { (k, v) -> put(k, v) } })
            put("job_required", kotlinx.serialization.json.JsonArray(jobRequired.map { kotlinx.serialization.json.JsonPrimitive(it) }))
            put("job_preferred", kotlinx.serialization.json.JsonArray(jobPreferred.map { kotlinx.serialization.json.JsonPrimitive(it) }))
        }
        post(preferences, MATCH, payload, allowHttp) { body ->
            val o = Json.parseToJsonElement(body).jsonObject
            PhaseMatchResult(
                overallScore = o["overall_score"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
                mandatoryCoverage = o["mandatory_coverage"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
                preferredCoverage = o["preferred_coverage"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
                matchedMandatory = o["matched_mandatory"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull() } ?: emptyList(),
                missingMandatory = o["missing_mandatory"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull() } ?: emptyList(),
                matchedPreferred = o["matched_preferred"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull() } ?: emptyList(),
                experienceCompatible = o["experience_compatible"]?.jsonPrimitive?.content?.toBooleanOrNull(),
                seniorityCompatible = o["seniority_compatible"]?.jsonPrimitive?.content?.toBooleanOrNull(),
                locationCompatible = o["location_compatible"]?.jsonPrimitive?.content?.toBooleanOrNull(),
                authorizationCompatible = o["authorization_compatible"]?.jsonPrimitive?.content?.toBooleanOrNull(),
                reasons = o["reasons"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull() } ?: emptyList(),
                missingSkills = o["missing_skills"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull() } ?: emptyList(),
            )
        }
    }

    suspend fun sponsorship(
        preferences: SharedPreferences,
        title: String?,
        description: String?,
        allowHttp: Boolean,
    ): PhaseOutcome<PhaseSponsorshipResult> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            if (title != null) put("title", title)
            if (description != null) put("description", description)
        }
        post(preferences, SPONSORSHIP, payload, allowHttp) { body ->
            val o = Json.parseToJsonElement(body).jsonObject
            PhaseSponsorshipResult(
                state = o["sponsorship"]?.jsonPrimitive?.contentOrNull() ?: "UNKNOWN",
                evidence = o["sponsorship_evidence"]?.jsonArray?.mapNotNull { el ->
                    val obj = el as? JsonObject
                    obj?.get("quote")?.jsonPrimitive?.contentOrNull()
                        ?: el.jsonPrimitive.contentOrNull()
                } ?: emptyList(),
                requiresExistingAuthorisation = o["requires_existing_authorisation"]?.jsonPrimitive?.content?.toBooleanOrNull() ?: false,
            )
        }
    }

    suspend fun remote(
        preferences: SharedPreferences,
        text: String?,
        workModeHint: String? = null,
        allowHttp: Boolean,
    ): PhaseOutcome<PhaseRemoteResult> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            if (text != null) put("text", text)
            if (workModeHint != null) put("work_mode_hint", workModeHint)
        }
        post(preferences, REMOTE, payload, allowHttp) { body ->
            val o = Json.parseToJsonElement(body).jsonObject
            PhaseRemoteResult(
                arrangement = o["arrangement"]?.jsonPrimitive?.contentOrNull(),
                allowedCountries = o["allowed_countries"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull() } ?: emptyList(),
                restricted = o["restricted"]?.jsonPrimitive?.content?.toBooleanOrNull() ?: false,
                timeZoneRestrictions = o["time_zone_restrictions"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull() } ?: emptyList(),
                residencyRequired = o["residency_required"]?.jsonPrimitive?.content?.toBooleanOrNull() ?: false,
                relocationRequired = o["relocation_required"]?.jsonPrimitive?.content?.toBooleanOrNull() ?: false,
                worldwide = o["worldwide"]?.jsonPrimitive?.content?.toBooleanOrNull() ?: false,
                evidence = o["evidence"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull() } ?: emptyList(),
            )
        }
    }

    suspend fun skillsGap(
        preferences: SharedPreferences,
        profileSkills: List<String>,
        targetSkills: List<String>,
        allowHttp: Boolean,
    ): PhaseOutcome<PhaseSkillsGapResult> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("profile_skills", JsonArray(profileSkills.map { JsonPrimitive(it) }))
            put("target_skills", JsonArray(targetSkills.map { JsonPrimitive(it) }))
        }
        post(preferences, SKILLS_GAP, payload, allowHttp) { body ->
            val o = Json.parseToJsonElement(body).jsonObject["result"]?.jsonObject ?: JsonObject(emptyMap())
            PhaseSkillsGapResult(
                targetSkills = o["target_skills"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull() } ?: emptyList(),
                matched = o["matched"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull() } ?: emptyList(),
                missing = o["missing"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull() } ?: emptyList(),
                extra = o["extra"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull() } ?: emptyList(),
                coverage = o["coverage"]?.jsonPrimitive?.contentOrNull()?.toDoubleOrNull() ?: 0.0,
                learningPriorities = o["learning_priorities"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull() } ?: emptyList(),
            )
        }
    }

    suspend fun coverLetter(
        preferences: SharedPreferences,
        candidateName: String,
        jobTitle: String,
        company: String,
        verifiedSkills: List<String>,
        verifiedExperience: List<String> = emptyList(),
        tone: String = "professional",
        allowHttp: Boolean,
    ): PhaseOutcome<String> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("candidate_name", candidateName)
            put("job_title", jobTitle)
            put("company", company)
            put("verified_skills", JsonArray(verifiedSkills.map { JsonPrimitive(it) }))
            put("verified_experience", JsonArray(verifiedExperience.map { JsonPrimitive(it) }))
            put("tone", tone)
        }
        post(preferences, COVER_LETTER, payload, allowHttp) { body ->
            Json.parseToJsonElement(body).jsonObject["cover_letter"]?.jsonPrimitive?.contentOrNull() ?: ""
        }
    }

    private fun JsonPrimitive.contentOrNull(): String? = if (isString) content else null
    private fun String.toBooleanOrNull(): Boolean? = when (lowercase()) {
        "true" -> true
        "false" -> false
        else -> null
    }

    private fun <T> post(
        preferences: SharedPreferences,
        path: String,
        payload: JsonObject,
        allowHttp: Boolean,
        parse: (String) -> T,
    ): PhaseOutcome<T> {
        val token = CvImportClient.authToken(preferences)
        if (token.isBlank()) return PhaseOutcome.Error("Not signed in.")
        val base = CvImportClient.baseUrl(preferences)
        val url = runCatching { URL(base + path) }.getOrNull() ?: return PhaseOutcome.Error("Invalid backend URL.")
        if (!CvImportClient.isAllowedUrl(url, allowHttp)) return PhaseOutcome.Error("Backend URL not allowed.")
        var connection: HttpURLConnection? = null
        return try {
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 30_000
                doInput = true
                doOutput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 phase")
                setRequestProperty("Authorization", "Bearer $token")
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            if (code !in 200..299) return PhaseOutcome.Error("Request failed (HTTP $code).")
            PhaseOutcome.Ok(parse(body))
        } catch (e: Exception) {
            PhaseOutcome.Error(e.message ?: "Network error.")
        } finally {
            connection?.disconnect()
        }
    }
}
