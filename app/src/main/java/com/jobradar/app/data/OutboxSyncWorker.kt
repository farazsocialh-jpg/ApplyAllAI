package com.jobradar.app.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL

class OutboxSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val prefs = applicationContext.getSharedPreferences("radar", Context.MODE_PRIVATE)
        val token = CvImportClient.authToken(prefs)
        if (token.isBlank()) return@withContext Result.success()
        // 401 pause: do not drop queued events; resume after re-auth.
        if (prefs.getBoolean("outbox_paused_auth", false)) return@withContext Result.success()

        val base = CvImportClient.baseUrl(prefs)
        val url = runCatching { URL("$base/api/v1/outbox/replay") }.getOrNull()
        val allowHttp = CvImportClient.isDebuggable(applicationContext)
        if (url == null || !CvImportClient.isAllowedUrl(url, allowHttp)) {
            return@withContext Result.failure()
        }

        val dao = RadarDatabase.build(applicationContext).outboxDao()
        val pending = dao.pending()
        if (pending.isEmpty()) return@withContext Result.success()

        val bodyJson = buildJsonObject {
            put(
                "events",
                buildJsonArray {
                    pending.forEach { ev ->
                        add(
                            buildJsonObject {
                                put("event_id", ev.eventId)
                                put("type", ev.type)
                                put("job_id", ev.jobId)
                                ev.reason?.let { put("reason", it) }
                                put("created_at", ev.createdAt)
                            },
                        )
                    }
                },
            )
        }.toString()

        var connection: HttpURLConnection? = null
        try {
            connection = (url.openConnection() as HttpURLConnection).apply {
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
                prefs.getString("outbox_etag", null)?.let { setRequestProperty("If-Match", it) }
            }
            connection.outputStream.use { it.write(bodyJson.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code == 401) {
                // Pause without dropping queued events.
                prefs.edit().putBoolean("outbox_paused_auth", true).apply()
                return@withContext Result.success()
            }
            if (code == 409) {
                // ETag conflict: keep events queued and flag for side-by-side resolver.
                prefs.edit().putBoolean("outbox_conflict", true).apply()
                return@withContext Result.success()
            }
            if (code in 200..299) {
                val resp = String(connection.inputStream.use { it.readBytes() }, Charsets.UTF_8)
                val acked = (Json.parseToJsonElement(resp).jsonObject["acked_ids"] as? JsonArray)
                    .orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { id -> id.isNotBlank() } }
                if (acked.isNotEmpty()) {
                    dao.markIdsSynced(acked, System.currentTimeMillis())
                }
                connection.getHeaderField("ETag")?.let { prefs.edit().putString("outbox_etag", it).apply() }
                prefs.edit().putBoolean("outbox_paused_auth", false).putBoolean("outbox_conflict", false).apply()
                return@withContext Result.success()
            }
            return@withContext Result.retry()
        } catch (_: Exception) {
            Result.retry()
        } finally {
            connection?.disconnect()
        }
    }
}
