package com.jobradar.app.data

import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL

sealed interface AuthResult {
    data class Success(val userId: String, val accessToken: String) : AuthResult
    data class Failure(val error: String) : AuthResult
}

object AuthClient {
    const val REFRESH_TOKEN_KEY = "api_refresh_token"

    suspend fun authenticate(
        preferences: SharedPreferences,
        register: Boolean,
        email: String,
        password: String,
        fullName: String,
        allowHttp: Boolean,
    ): AuthResult = withContext(Dispatchers.IO) {
        val base = CvImportClient.baseUrl(preferences)
        val endpoint = if (register) "/api/v1/auth/register" else "/api/v1/auth/login"
        val parsedUrl = runCatching { URL("$base$endpoint") }.getOrNull()
        if (parsedUrl == null || !CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) {
            return@withContext AuthResult.Failure(
                if (allowHttp) "Invalid API base URL." else "Release builds require an https:// API base URL.",
            )
        }
        val payload = buildJsonObject {
            put("email", email.trim())
            put("password", password)
            if (register) put("full_name", fullName.trim())
        }.toString()

        var connection: HttpURLConnection? = null
        try {
            connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 15_000
                doInput = true
                doOutput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) {
                return@withContext AuthResult.Failure("Authentication failed (HTTP $code).")
            }
            val body = String(connection.inputStream.use { it.readBytes() }, Charsets.UTF_8)
            val obj = Json.parseToJsonElement(body).jsonObject
            val access = (obj["access_token"] as? JsonPrimitive)?.content?.trim().orEmpty()
            val refresh = (obj["refresh_token"] as? JsonPrimitive)?.content?.trim().orEmpty()
            val userId = (obj["user_id"] as? JsonPrimitive)?.content?.trim().orEmpty()
            if (access.isBlank()) return@withContext AuthResult.Failure("Missing access token in response.")
            preferences.edit()
                .putString(CvImportClient.TOKEN_PREFS_KEY, access)
                .putString(REFRESH_TOKEN_KEY, refresh)
                .apply()
            AuthResult.Success(userId, access)
        } catch (_: Exception) {
            AuthResult.Failure("Could not reach auth service.")
        } finally {
            connection?.disconnect()
        }
    }

    suspend fun verifyPlayPurchase(
        preferences: SharedPreferences,
        purchaseToken: String,
        allowHttp: Boolean,
    ): String = withContext(Dispatchers.IO) {
        val base = CvImportClient.baseUrl(preferences)
        val parsedUrl = runCatching { URL("$base/api/v1/billing/verify-play") }.getOrNull()
        if (parsedUrl == null || !CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) {
            return@withContext "Billing verify unavailable: invalid API base URL."
        }
        val token = CvImportClient.authToken(preferences)
        if (token.isBlank()) return@withContext "Sign in before verifying billing."
        val payload = buildJsonObject { put("purchase_token", purchaseToken) }.toString()
        var connection: HttpURLConnection? = null
        try {
            connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 15_000
                doInput = true
                doOutput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer $token")
            }
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code in 200..299) "Play purchase verification requested." else "Billing verify failed (HTTP $code)."
        } catch (_: Exception) {
            "Could not reach billing service."
        } finally {
            connection?.disconnect()
        }
    }
}
