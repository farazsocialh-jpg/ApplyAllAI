package com.jobradar.app.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * WorkManager worker for the local, encrypted outbox.
 *
 * The app has no backend, so replay is local-only: events stay queued in Room
 * until the user reconciles them on the device. The worker records the sync
 * state and never opens a network connection.
 */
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

/** Persist the observable sync state to shared preferences without PII. */
internal fun setSyncState(prefs: android.content.SharedPreferences, state: SyncState) {
    prefs.edit().putString("outbox_sync_state", state.name).apply()
}

/** Read the persisted sync state, defaulting to IDLE. */
internal fun parseSyncState(value: String?): SyncState =
    runCatching { SyncState.valueOf(value.orEmpty()) }.getOrDefault(SyncState.IDLE)
