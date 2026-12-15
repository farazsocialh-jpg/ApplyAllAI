package com.jobradar.app.data

import com.jobradar.app.BuildConfig
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import java.net.URL

/**
 * Backend connection settings shared by the API clients.
 *
 * CV text never goes to the backend parser. Every upload and every pasted CV
 * runs through the same on-device sequential pipeline ([CvPipeline]), so the
 * backend semantic parser cannot bypass the Fast -> NER -> reconciliation
 * contract between debug and release builds.
 */
object CvImportClient {

    val DEFAULT_BASE_URL = BuildConfig.DEFAULT_API_BASE_URL
    const val PREFS_KEY = "api_base_url"
    const val TOKEN_PREFS_KEY = "api_auth_token"

    fun baseUrl(preferences: SharedPreferences): String =
        preferences.getString(PREFS_KEY, null)?.trim()?.takeIf { it.isNotBlank() }?.trimEnd('/')
            ?: DEFAULT_BASE_URL

    fun authToken(preferences: SharedPreferences): String =
        AuthTokenCrypto.readAndMigrate(preferences, TOKEN_PREFS_KEY)

    fun isDebuggable(context: Context): Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /** Release builds are https-only; debug builds may also talk to a local http backend. */
    fun isAllowedUrl(url: URL, allowHttp: Boolean): Boolean {
        val allowedProtocols = if (allowHttp) setOf("http", "https") else setOf("https")
        return url.protocol in allowedProtocols && url.host.isNotBlank()
    }
}
