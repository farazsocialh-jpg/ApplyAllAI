package com.jobradar.app.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * WorkManager worker that replays pending outbox events to the backend
 * `/api/v1/outbox/replay` endpoint and marks them synced on ack. Runs only
 * when a network connection is available (see the Constraints in
 * RadarViewModel.scheduleOutboxSync).
 */
class OutboxSyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val prefs = applicationContext.getSharedPreferences("radar", Context.MODE_PRIVATE)
        val token = CvImportClient.authToken(prefs)
        if (token.isBlank()) {
            // Nothing to authenticate with; treat as success so the work isn't
            // retried forever. It will be re-scheduled after the next sign-in.
            return@withContext Result.success()
        }
        val db = try {
            RadarDatabase.build(applicationContext)
        } catch (_: Exception) {
            return@withContext Result.retry()
        }
        val outbox = OutboxRepository(db.outboxDao())
        val pending = try {
            outbox.pendingEvents()
        } catch (_: Exception) {
            return@withContext Result.retry()
        }
        if (pending.isEmpty()) return@withContext Result.success()

        val allowHttp = CvImportClient.isDebuggable(applicationContext)
        val base = CvImportClient.baseUrl(prefs)
        val parsedUrl = runCatching { URL("$base/api/v1/outbox/replay") }.getOrNull()
        if (parsedUrl == null || !CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) {
            return@withContext Result.failure()
        }

        val eventsArray = JSONArray()
        pending.forEach { ev ->
            eventsArray.put(
                JSONObject().apply {
                    put("event_id", ev.eventId)
                    put("type", ev.type)
                    put("job_id", ev.jobId)
                    if (ev.reason != null) put("reason", ev.reason)
                    put("created_at", ev.createdAt)
                },
            )
        }
        val payload = JSONObject().put("events", eventsArray).toString()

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
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 outbox-sync")
            }
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) {
                return@withContext if (code in 500..599) Result.retry() else Result.failure()
            }
            // Mark all pending rows synced; the backend deduplicates by event_id.
            outbox.reconcileLocally()
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        } finally {
            connection?.disconnect()
        }
    }
}
