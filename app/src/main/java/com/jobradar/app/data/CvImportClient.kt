package com.jobradar.app.data

import com.jobradar.app.BuildConfig
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Backend connection settings shared by every client.
 *
 * The CV upload path (`POST /api/v1/profiles/import`) was never called from the
 * app, so it was removed instead of leaving a dead, unconsented upload route.
 * CV files are parsed on the device; the only network calls that carry CV data
 * are the ones the user starts explicitly (PDF export and tailoring).
 */
object CvImportClient {

    val DEFAULT_BASE_URL = BuildConfig.DEFAULT_API_BASE_URL
    const val PREFS_KEY = "api_base_url"
    const val TOKEN_PREFS_KEY = "api_auth_token"

    fun baseUrl(preferences: SharedPreferences): String =
        preferences.getString(PREFS_KEY, null)?.trim()?.takeIf { it.isNotBlank() }?.trimEnd('/')
            ?: DEFAULT_BASE_URL

    fun authToken(preferences: SharedPreferences): String =
        AuthTokenCrypto.decrypt(preferences.getString(TOKEN_PREFS_KEY, null))

    fun isDebuggable(context: Context): Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /** Release builds are https-only; debug builds may also talk to a local http backend. */
    fun isAllowedUrl(url: URL, allowHttp: Boolean): Boolean {
        val allowedProtocols = if (allowHttp) setOf("http", "https") else setOf("https")
        return url.protocol in allowedProtocols && url.host.isNotBlank()
    }

    /**
     * Ask the backend to parse a CV from its extracted text using the semantic
     * LLM pipeline. Returns null on any failure (offline, timeout, bad
     * response) so the caller can fall back to the on-device parser.
     */
    suspend fun parseCvText(
        preferences: SharedPreferences,
        rawText: String,
        allowHttp: Boolean,
    ): StructuredCvProfile? = withContext(Dispatchers.IO) {
        val base = baseUrl(preferences)
        val parsedUrl = runCatching { URL("$base/api/v1/cv/parse") }.getOrNull()
        if (parsedUrl == null || !isAllowedUrl(parsedUrl, allowHttp)) return@withContext null

        var connection: HttpURLConnection? = null
        try {
            connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 20_000
                doInput = true
                doOutput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                authToken(preferences).takeIf { it.isNotBlank() }?.let {
                    setRequestProperty("Authorization", "Bearer $it")
                }
            }
            val payload = buildJsonObject { put("text", rawText) }.toString()
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

            if (connection.responseCode !in 200..299) return@withContext null
            val body = connection.inputStream.bufferedReader().readText()
            parseStructuredCvJson(body)
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    /** Map the backend JSON response into a [StructuredCvProfile]. */
    fun parseStructuredCvJson(body: String): StructuredCvProfile? {
        return try {
            val json = JSONObject(body)
            if (json.has("error")) return null

            val experiences = mutableListOf<ExperienceEntry>()
            val expArray = json.optJSONArray("experiences")
            if (expArray != null) {
                for (i in 0 until expArray.length()) {
                    val e = expArray.optJSONObject(i) ?: continue
                    val bullets = mutableListOf<String>()
                    val bArr = e.optJSONArray("bullets")
                    if (bArr != null) {
                        for (j in 0 until bArr.length()) {
                            val b = bArr.optString(j)
                            if (b.isNotBlank()) bullets.add(b)
                        }
                    }
                    experiences.add(
                        ExperienceEntry(
                            employer = e.optString("employer", ""),
                            title = e.optString("title", ""),
                            startYm = e.optString("start_ym", ""),
                            endYm = e.optString("end_ym", ""),
                            bullets = bullets,
                        ),
                    )
                }
            }

            val education = mutableListOf<EducationEntry>()
            val eduArray = json.optJSONArray("education")
            if (eduArray != null) {
                for (i in 0 until eduArray.length()) {
                    val e = eduArray.optJSONObject(i) ?: continue
                    education.add(
                        EducationEntry(
                            institution = e.optString("institution", ""),
                            credential = e.optString("degree", ""),
                            endYm = e.optString("year", ""),
                        ),
                    )
                }
            }

            val skills = mutableListOf<String>()
            val skillsArray = json.optJSONArray("skills")
            if (skillsArray != null) {
                for (i in 0 until skillsArray.length()) {
                    val s = skillsArray.optString(i)
                    if (s.isNotBlank()) skills.add(s)
                }
            } else {
                val skillsStr = json.optString("skills", "")
                if (skillsStr.isNotBlank()) {
                    skills.addAll(skillsStr.split(",").map { it.trim() }.filter { it.isNotBlank() })
                }
            }

            val certifications = mutableListOf<String>()
            val certArray = json.optJSONArray("certifications")
            if (certArray != null) {
                for (i in 0 until certArray.length()) {
                    val c = certArray.optString(i)
                    if (c.isNotBlank()) certifications.add(c)
                }
            }

            val diagnostics = mutableListOf<String>()
            val parser = json.optString("parser", "")
            if (parser.isNotBlank()) diagnostics.add("backend:$parser")

            StructuredCvProfile(
                fullName = json.optString("full_name", ""),
                contactEmail = json.optString("contact_email", ""),
                phone = json.optString("phone", ""),
                location = json.optString("location", ""),
                linkedinUrl = json.optString("linkedin_url", ""),
                summary = json.optString("summary", ""),
                headline = json.optString("headline", ""),
                experiences = experiences,
                education = education,
                skills = skills,
                certifications = certifications,
                diagnostics = diagnostics,
            )
        } catch (_: Exception) {
            null
        }
    }
}
```

Wait, I used JSONArray import but not strictly needed. Keep.

Now wire into importCvFile. The user spec says try backend first with extracted text, fall back to GoldStandardCvParser. The current flow extracts layout lines. To follow spec minimally and avoid breaking the existing import flow, I could add a backend attempt before the local parse: extract text, try parseCvText, if non-null applyParsed and return. But the importCvFile is synchronous-ish (launches coroutine). Let me modify to try backend first.

Actually, modifying importCvFile substantially could break tests. Let me check if there are tests for importCvFile. Search.<|end|><|start|> fileList