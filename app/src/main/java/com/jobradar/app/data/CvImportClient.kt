package com.jobradar.app.data

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

sealed interface CvImportResult {
    data class Success(val profileJson: String) : CvImportResult
    data class Failure(val error: String) : CvImportResult
}

object CvImportClient {
    const val BASE_URL_PREFS_KEY = "api_base_url"
    const val TOKEN_PREFS_KEY = "api_auth_token"

    private const val ENDPOINT = "/api/v1/profiles/import"
    private const val BOUNDARY = "----ApplyAllAiCvBoundary"

    fun baseUrl(preferences: SharedPreferences): String =
        preferences.getString(BASE_URL_PREFS_KEY, null)?.trim()?.trimEnd('/').orEmpty()

    fun authToken(preferences: SharedPreferences): String =
        preferences.getString(TOKEN_PREFS_KEY, null)?.trim().orEmpty()

    fun isDebuggable(context: Context): Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    fun isAllowedUrl(url: URL, allowHttp: Boolean): Boolean {
        val allowedProtocols = if (allowHttp) setOf("http", "https") else setOf("https")
        return url.protocol in allowedProtocols && url.host.isNotBlank()
    }

    suspend fun import(
        preferences: SharedPreferences,
        fileName: String,
        contentType: String,
        bytes: ByteArray,
        allowHttp: Boolean = false,
    ): CvImportResult = withContext(Dispatchers.IO) {
        val base = baseUrl(preferences)
        val parsedUrl = runCatching { URL("$base$ENDPOINT") }.getOrNull()
        if (parsedUrl == null || !isAllowedUrl(parsedUrl, allowHttp)) {
            return@withContext CvImportResult.Failure(
                if (allowHttp) "Set a valid http(s) API base URL in Settings."
                else "Release builds require an https:// API base URL in Settings.",
            )
        }
        var connection: HttpURLConnection? = null
        try {
            val body = buildMultipart(fileName, contentType, bytes)
            connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 30_000
                doOutput = true
                doInput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$BOUNDARY")
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 cv-import")
                val token = authToken(preferences)
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            if (code !in 200..299) {
                return@withContext CvImportResult.Failure("Import failed (HTTP $code).")
            }
            CvImportResult.Success(text)
        } catch (_: Exception) {
            CvImportResult.Failure("Could not reach the import service.")
        } finally {
            connection?.disconnect()
        }
    }

    private fun buildMultipart(fileName: String, contentType: String, bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val safeName = fileName.replace("\"", "").ifBlank { "cv" }
        out.write(
            ("--$BOUNDARY\r\n" +
                "Content-Disposition: form-data; name=\"file\"; filename=\"$safeName\"\r\n" +
                "Content-Type: $contentType\r\n\r\n").toByteArray(Charsets.UTF_8),
        )
        out.write(bytes)
        out.write("\r\n--$BOUNDARY--\r\n".toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }
}
