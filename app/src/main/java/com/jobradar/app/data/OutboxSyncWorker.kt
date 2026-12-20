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
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * WorkManager worker for the local, encrypted outbox.
 *
 * The app has no backend, so replay is local-only: events stay queued in Room
 * until the user reconciles them on the device. The worker records the sync
 * state and never opens a network connection.
 */
enum class OutboxSyncDecision { CONTINUE, RETRY, STOP }

/** Maximum WorkManager attempts before a failing replay stops retrying. */
const val MAX_OUTBOX_RETRIES = 5

/**
 * Maps an HTTP status to the worker's next step. Kept for the local replay
 * contract/tests; no HTTP is performed by the worker anymore.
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
        // Local-only replay: the queue is drained by the on-device VM. This
        // worker only records the observable state and never sends events.
        setSyncState(prefs, if (pending.isEmpty()) SyncState.DONE else SyncState.PENDING)
        Result.success()
    }
}

/** JSON body for the local outbox replay contract. */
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
 * The event ids a replay acknowledged, or null when the response does not
 * carry an `acked_ids` array.
 */
internal fun parseAckedIds(responseBody: String): Set<String>? {
    val root = runCatching { Json.parseToJsonElement(responseBody) as? JsonObject }.getOrNull() ?: return null
    val acked = root["acked_ids"] as? JsonArray ?: return null
    return acked.mapNotNull { element ->
        (element as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotBlank() }
    }.toSet()
}

/**
 * Mark only the acknowledged events synced. Returns false when the ack could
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
