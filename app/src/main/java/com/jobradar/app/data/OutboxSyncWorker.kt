package com.jobradar.app.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL

/**
 * WorkManager worker that replays pending outbox events to the backend
 * `/api/v1/sync/outbox` endpoint and marks only the events the server
 * acknowledged as synced. Runs only when a network connection is available
 * (see the Constraints in RadarViewModel.scheduleOutboxSync).
 */
enum class OutboxSyncDecision { CONTINUE, RETRY, STOP }

/** Maximum WorkManager attempts before a failing outbox replay stops retrying. */
const val MAX_OUTBOX_RETRIES = 5

/**
 * Maps an HTTP status to the worker's next step. 401 pauses and retries after a
 * silent token refresh; 409 keeps events queued for conflict resolution; 5xx
 * retries with WorkManager backoff.
 */
internal fun outboxSyncDecision(code: Int, refreshed: Boolean = false): OutboxSyncDecision = when {
    code == 401 -> if (refreshed) OutboxSyncDecision.RETRY else OutboxSyncDecision.STOP
    code == 409 -> OutboxSyncDecision.STOP
    code in 500..599 -> OutboxSyncDecision.RETRY
    code in 200..299 -> OutboxSyncDecision.CONTINUE
    else -> OutboxSyncDecision.STOP
}

class OutboxSyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val prefs = applicationContext.getSharedPreferences("radar", Context.MODE_PRIVATE)
        val token = CvImportClient.authToken(prefs)
        if (token.isBlank()) {
            // Nothing to authenticate with; keep queued events and wait for sign-in.
            setSyncState(prefs, SyncState.PAUSED_AUTH)
            return@withContext Result.success()
        }
        // Cap retries so a permanently failing endpoint stops retrying forever;
        // queued events stay intact and can be retried after a fresh schedule.
        if (runAttemptCount >= MAX_OUTBOX_RETRIES) {
            setSyncState(prefs, SyncState.PAUSED_AUTH)
            return@withContext Result.failure()
        }
        // 401 pause: do not drop queued events; resume after re-auth.
        if (prefs.getBoolean("outbox_paused_auth", false)) {
            setSyncState(prefs, SyncState.PAUSED_AUTH)
            return@withContext Result.success()
        }
        setSyncState(prefs, SyncState.PENDING)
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
        if (pending.isEmpty()) {
            setSyncState(prefs, SyncState.DONE)
            return@withContext Result.success()
        }

        val allowHttp = CvImportClient.isDebuggable(applicationContext)
        val base = CvImportClient.baseUrl(prefs)
        val parsedUrl = runCatching { URL("$base/api/v1/sync/outbox") }.getOrNull()
        if (parsedUrl == null || !CvImportClient.isAllowedUrl(parsedUrl, allowHttp)) {
            return@withContext Result.failure()
        }

        val payload = replayPayload(pending)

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
                prefs.getString("outbox_etag", null)?.let { setRequestProperty("If-Match", it) }
                setRequestProperty("User-Agent", "APPLYALLAI/0.3 outbox-sync")
            }
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code == 401) {
                // Pause without dropping queued events, then try a silent refresh.
                prefs.edit().putBoolean("outbox_paused_auth", true).apply()
                setSyncState(prefs, SyncState.PAUSED_AUTH)
                val refreshed = com.jobradar.app.data.AuthClient.refresh(prefs, allowHttp)
                if (refreshed is com.jobradar.app.data.AuthResult.Success) {
                    prefs.edit().putBoolean("outbox_paused_auth", false).apply()
                    setSyncState(prefs, SyncState.RETRYING)
                    return@withContext Result.retry()
                }
                return@withContext Result.success()
            }
            if (code == 409) {
                // ETag conflict: keep events queued and flag for side-by-side resolver.
                prefs.edit().putBoolean("outbox_conflict", true).apply()
                setSyncState(prefs, SyncState.CONFLICT)
                return@withContext Result.success()
            }
            if (code !in 200..299) {
                setSyncState(prefs, if (code in 500..599) SyncState.RETRYING else SyncState.PAUSED_AUTH)
                return@withContext if (code in 500..599) Result.retry() else Result.failure()
            }
            val body = connection.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            // Only the acked ids are marked synced; anything else stays pending
            // so the next run replays it. An unreadable ack is retried rather
            // than silently dropping events.
            if (!applyAck(outbox, body)) {
                setSyncState(prefs, SyncState.RETRYING)
                return@withContext Result.retry()
            }
            connection.getHeaderField("ETag")?.let { prefs.edit().putString("outbox_etag", it).apply() }
            prefs.edit().putBoolean("outbox_paused_auth", false).putBoolean("outbox_conflict", false).apply()
            setSyncState(prefs, if (outbox.pendingCount() > 0) SyncState.PENDING else SyncState.DONE)
            Result.success()
        } catch (_: Exception) {
            setSyncState(prefs, SyncState.RETRYING)
            Result.retry()
        } finally {
            connection?.disconnect()
        }
    }
}

/** JSON body for `/api/v1/sync/outbox`. */
internal fun replayPayload(events: List<OutboxEventEntity>): String = buildJsonObject {
    put(
        "events",
        buildJsonArray {
            events.forEach { ev ->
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

/**
 * The event ids the server acknowledged, or null when the response does not
 * carry an `acked_ids` array (an older backend, an error page, malformed JSON).
 */
internal fun parseAckedIds(responseBody: String): Set<String>? {
    val root = runCatching { Json.parseToJsonElement(responseBody) as? JsonObject }.getOrNull() ?: return null
    val acked = root["acked_ids"] as? JsonArray ?: return null
    return acked.mapNotNull { element ->
        (element as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotBlank() }
    }.toSet()
}

/**
 * Mark only the server-acked events synced. Returns false when the ack could
 * not be read, in which case nothing is touched.
 */
internal suspend fun applyAck(outbox: OutboxRepository, responseBody: String): Boolean {
    val acked = parseAckedIds(responseBody) ?: return false
    outbox.markSynced(acked)
    return true
}

/** Persist the observable sync state to shared preferences without PII. */
internal fun setSyncState(prefs: android.content.SharedPreferences, state: SyncState) {
    prefs.edit().putString("outbox_sync_state", state.name).apply()
}

/** Read the persisted sync state, defaulting to IDLE. */
internal fun parseSyncState(value: String?): SyncState =
    runCatching { SyncState.valueOf(value.orEmpty()) }.getOrDefault(SyncState.IDLE)

/** Backwards-friendly aliases. */
internal fun syncStateFromPrefs(prefs: android.content.SharedPreferences): SyncState =
    parseSyncState(prefs.getString("outbox_sync_state", null))

// Pause helpers (backwards-friendly aliases).
internal fun isOutboxPaused(prefs: android.content.SharedPreferences): Boolean =
    prefs.getBoolean("outbox_paused_auth", false)

internal fun clearOutboxPause(prefs: android.content.SharedPreferences) {
    prefs.edit().putBoolean("outbox_paused_auth", false).apply()
}

internal fun setOutboxPaused(prefs: android.content.SharedPreferences, paused: Boolean) {
    prefs.edit().putBoolean("outbox_paused_auth", paused).apply()
}

internal fun outboxSyncState(prefs: android.content.SharedPreferences): SyncState =
    syncStateFromPrefs(prefs)

// Retry cap alias.
const val MAX_RETRIES: Int = MAX_OUTBOX_RETRIES

internal val SyncState.wire: String get() = name.lowercase().replace('_', '-')
