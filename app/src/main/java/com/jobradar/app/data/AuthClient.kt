package com.jobradar.app.data

import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL

/** Result of one backend authentication call. Tokens are never logged. */
sealed interface AuthResult {
    data class Success(
        val accessToken: String,
        val refreshToken: String = "",
        val userId: String = "",
    ) : AuthResult

    data class Failure(val error: String) : AuthResult
}

/**
 * Backend authentication client (register / login / refresh) using only platform
 * APIs, mirroring [CvImportClient]. Persists the access + refresh tokens to the
 * shared "radar" preferences so [CvImportClient.authToken] and the discovery
 * clients pick them up.
 */
object AuthClient {

    fun clearAuthPause(preferences: SharedPreferences) {
        preferences.edit().putBoolean("outbox_paused_auth", false).apply()
    }

    fun isAuthPaused(preferences: SharedPreferences): Boolean =
        preferences.getBoolean("outbox_paused_auth", false)

    const val REFRESH_TOKEN_PREFS_KEY = "api_refresh_token"

    private const val REGISTER_ENDPOINT = "/api/v1/auth/register"
    private const val LOGIN_ENDPOINT = "/api/v1/auth/login"
    private const val REFRESH_ENDPOINT = "/api/v1/auth/refresh"
    private const val GOOGLE_ENDPOINT = "/api/v1/auth/google"

    suspend fun authenticate(
        preferences: SharedPreferences,
        register: Boolean,
        email: String,
        password: String,
        fullName: String,
        allowHttp: Boolean = false,
    ): AuthResult = withContext(Dispatchers.IO) {
        val base = CvImportClient.baseUrl(preferences)
        val endpoint = if (register) REGISTER_ENDPOINT else LOGIN_ENDPOINT
        val parsedUrl = runCatching { URL(base + endpoint) }.getOrNull()
        if (parsedUrl == null || !CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) {
            return@withContext AuthResult.Failure(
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
                doOutput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 auth")
            }
            val body = if (register) {
                """{"email":${jsonStr(email)},"password":${jsonStr(password)},"full_name":${jsonStr(fullName)}}"""
            } else {
                """{"email":${jsonStr(email)},"password":${jsonStr(password)}}"""
            }
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val responseBody = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            val result = parseAuthResponse(code, responseBody)
            if (result is AuthResult.Success) {
                preferences.edit()
                    .putString(CvImportClient.TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt(result.accessToken))
                    .putString(REFRESH_TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt(result.refreshToken))
                    .putBoolean("outbox_paused_auth", false)
                    .apply()
            }
            result
        } catch (_: Exception) {
            AuthResult.Failure("Could not reach the authentication service.")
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
    /** Exchange a stored refresh token for a new access/refresh pair. */
    suspend fun refresh(preferences: SharedPreferences, allowHttp: Boolean = false): AuthResult =
        withContext(Dispatchers.IO) {
            val refreshToken = AuthTokenCrypto.decrypt(preferences.getString(REFRESH_TOKEN_PREFS_KEY, null))
            if (refreshToken.isBlank()) return@withContext AuthResult.Failure("No refresh token stored.")
            val base = CvImportClient.baseUrl(preferences)
            val parsedUrl = runCatching { URL(base + REFRESH_ENDPOINT) }.getOrNull()
            if (parsedUrl == null || !CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) {
                return@withContext AuthResult.Failure(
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
                    doOutput = true
                    useCaches = false
                    instanceFollowRedirects = false
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "APPLYALLAI/0.3 auth")
                }
                connection.outputStream.use {
                    it.write("""{"refresh_token":${jsonStr(refreshToken)}}""".toByteArray(Charsets.UTF_8))
                }
                val code = connection.responseCode
                val responseBody = (if (code in 200..299) connection.inputStream else connection.errorStream)
                    ?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
                if (code !in 200..299) {
                    return@withContext AuthResult.Failure("Token refresh failed (HTTP $code).")
                }
                val root = Json.parseToJsonElement(responseBody).jsonObject
                val accessToken = root["access_token"]?.jsonPrimitive?.content?.trim().orEmpty()
                val newRefresh = root["refresh_token"]?.jsonPrimitive?.content?.trim().orEmpty().ifBlank { refreshToken }
                if (accessToken.isBlank()) return@withContext AuthResult.Failure("Backend did not return an access token.")
                preferences.edit()
                    .putString(CvImportClient.TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt(accessToken))
                    .putString(REFRESH_TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt(newRefresh))
                    .putBoolean("outbox_paused_auth", false)
                    .apply()
                AuthResult.Success(accessToken, newRefresh)
            } catch (_: Exception) {
                AuthResult.Failure("Could not reach the authentication service.")
            } finally {
                connection?.disconnect()
            }
        }

    /**
     * Map a register/login HTTP response onto [AuthResult]. Pure so the status
     * and body handling is unit-testable without a device or a server.
     */
    internal fun parseAuthResponse(code: Int, body: String): AuthResult {
        if (code !in 200..299) {
            val msg = runCatching {
                Json.parseToJsonElement(body).jsonObject["detail"]?.jsonPrimitive?.content
            }.getOrNull()
            return AuthResult.Failure(msg ?: "Authentication failed (HTTP $code).")
        }
        val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return AuthResult.Failure("Backend returned an unreadable response.")
        val accessToken = root["access_token"]?.jsonPrimitive?.content?.trim().orEmpty()
        val refreshToken = root["refresh_token"]?.jsonPrimitive?.content?.trim().orEmpty()
        val userId = root["user_id"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (accessToken.isBlank()) {
            return AuthResult.Failure("Backend did not return an access token.")
        }
        return AuthResult.Success(accessToken, refreshToken, userId)
    }

    /** Exchange a Google ID token for backend access/refresh tokens. */
    suspend fun google(
        preferences: SharedPreferences,
        idToken: String,
        allowHttp: Boolean = false,
    ): AuthResult = authenticateWithToken(preferences, GOOGLE_ENDPOINT, idToken, allowHttp)

    suspend fun googleSignIn(
        preferences: SharedPreferences,
        idToken: String,
        allowHttp: Boolean = false,
    ): AuthResult = google(preferences, idToken, allowHttp)

    private suspend fun authenticateWithToken(
        preferences: SharedPreferences,
        endpoint: String,
        token: String,
        allowHttp: Boolean,
    ): AuthResult = withContext(Dispatchers.IO) {
        val base = CvImportClient.baseUrl(preferences)
        val parsedUrl = runCatching { URL(base + endpoint) }.getOrNull()
        if (parsedUrl == null || !CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) {
            return@withContext AuthResult.Failure(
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
                doOutput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 auth")
            }
            connection.outputStream.use {
                it.write("""{"id_token":${jsonStr(token)}}""".toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val responseBody = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            val result = parseAuthResponse(code, responseBody)
            if (result is AuthResult.Success) {
                preferences.edit()
                    .putString(CvImportClient.TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt(result.accessToken))
                    .putString(REFRESH_TOKEN_PREFS_KEY, AuthTokenCrypto.encrypt(result.refreshToken))
                    .putBoolean("outbox_paused_auth", false)
                    .apply()
            }
            result
        } catch (_: Exception) {
            AuthResult.Failure("Could not reach the authentication service.")
        } finally {
            connection?.disconnect()
        }
    }

    private fun jsonStr(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
