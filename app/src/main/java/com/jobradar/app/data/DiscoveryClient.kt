package com.jobradar.app.data

import android.content.SharedPreferences
import com.jobradar.core.trust.EmployerLegitimacy
import com.jobradar.core.trust.ListingAuthenticity
import com.jobradar.core.trust.RecruitmentActivity
import com.jobradar.core.trust.TrustDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

sealed interface DiscoveryResult {
    data class Success(val listings: List<Listing>) : DiscoveryResult
    data class Failure(val error: String) : DiscoveryResult
}

object DiscoveryClient {
    private const val ENDPOINT = "/api/v1/discovery/scan"

    suspend fun scan(
        preferences: SharedPreferences,
        connector: String,
        board: String,
        allowHttp: Boolean,
    ): DiscoveryResult = withContext(Dispatchers.IO) {
        val base = CvImportClient.baseUrl(preferences)
        val encConnector = URLEncoder.encode(connector.trim(), "UTF-8")
        val encBoard = URLEncoder.encode(board.trim(), "UTF-8")
        val parsedUrl = runCatching { URL("$base$ENDPOINT?connector=$encConnector&board=$encBoard") }.getOrNull()
        if (parsedUrl == null || !CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) {
            return@withContext DiscoveryResult.Failure(
                if (allowHttp) "Invalid API base URL." else "Release builds require an https:// API base URL.",
            )
        }
        var connection: HttpURLConnection? = null
        try {
            connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 20_000
                doInput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 discovery")
                val token = CvImportClient.authToken(preferences)
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                return@withContext DiscoveryResult.Failure("Board scan failed (HTTP $code).")
            }
            val body = String(connection.inputStream.use { it.readBytes() }, Charsets.UTF_8)
            val root = Json.parseToJsonElement(body).jsonObject
            val items = (root["listings"] as? JsonArray).orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val extId = obj.str("external_id") ?: return@mapNotNull null
                val title = obj.str("title") ?: return@mapNotNull null
                val url = obj.str("url") ?: return@mapNotNull null
                val location = obj.str("location") ?: "Unspecified"
                Listing(
                    id = "live-$connector-$board-$extId",
                    title = title,
                    employer = board.replaceFirstChar { it.uppercase() },
                    location = location,
                    remote = location.contains("remote", ignoreCase = true),
                    employmentType = "Full-Time",
                    salaryMin = null,
                    salaryMax = null,
                    description = "$title at $board ($location)",
                    skills = emptyList(),
                    postedHoursAgo = 1.0,
                    sourceTier = 1,
                    sourceLabel = "$connector · $board",
                    applyUrl = url,
                    trust = TrustDraft(
                        employer = EmployerLegitimacy.PROBABLE,
                        listing = ListingAuthenticity.OFFICIAL_DIRECT,
                        activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
                        evidence = listOf("Scanned live from $connector ($board)"),
                    ),
                )
            }
            DiscoveryResult.Success(items)
        } catch (_: Exception) {
            DiscoveryResult.Failure("Could not reach discovery service.")
        } finally {
            connection?.disconnect()
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotBlank() }
}
