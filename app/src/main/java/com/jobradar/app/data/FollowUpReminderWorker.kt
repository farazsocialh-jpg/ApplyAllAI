package com.jobradar.app.data

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.jobradar.app.MainActivity
import com.jobradar.app.RadarNotifications
import com.jobradar.core.action.PipelinePolicy
import com.jobradar.core.action.PipelineStage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Daily local follow-up reminder. It reads the encrypted database, finds open
 * pipeline entries whose follow-up date is due by the end of today, and posts
 * a notification that deep-links to that entry's Prep Sheet. It never uses a
 * server and never sends anything.
 */
class FollowUpReminderWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val prefs = applicationContext.getSharedPreferences("radar", Context.MODE_PRIVATE)
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (!prefs.getBoolean("notifications", false)) {
            manager?.cancel(NOTIFICATION_ID)
            return@withContext Result.success()
        }
        val zoneId = prefs.getString("timezone", null)?.takeIf { it.isNotBlank() }
            ?: ZoneId.systemDefault().id
        val now = Instant.now()
        val endOfToday = endOfTodayMillis(zoneId, now)
        val db = try {
            RadarDatabase.build(applicationContext)
        } catch (_: Exception) {
            return@withContext Result.retry()
        }
        val entries = try {
            db.pipelineEntryDao().dueForReminder(endOfToday)
        } catch (_: Exception) {
            return@withContext Result.retry()
        }
        // Re-check in memory so an unknown stored stage can never remind.
        val due = entries.filter { entry ->
            val stage = PipelineStage.fromStorage(entry.stage) ?: return@filter false
            PipelinePolicy.isReminderDue(stage, entry.nextFollowUpAt, endOfToday)
        }
        if (due.isEmpty()) {
            manager?.cancel(NOTIFICATION_ID)
            return@withContext Result.success()
        }
        if (RadarNotifications.isQuietHours(quietHoursEnabled(prefs), zoneId, now)) {
            return@withContext Result.success()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return@withContext Result.success()
        }
        postNotification(applicationContext, due)
        Result.success()
    }

    private fun postNotification(context: Context, due: List<PipelineEntryEntity>) {
        RadarNotifications.ensureChannel(context)
        val first = due.first()
        val count = due.size
        val text = if (count == 1) {
            "Follow up on ${first.title} at ${first.company}"
        } else {
            "$count follow-ups are due · ${first.title} at ${first.company}"
        }
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(prepUri(first.id))
            .putExtra(EXTRA_ENTRY_ID, first.id)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, RadarNotifications.CHANNEL_FOLLOW_UP)
            .setSmallIcon(com.jobradar.app.R.drawable.ic_notification)
            .setContentTitle("Follow-up due")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        context.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
    }

    companion object {
        const val UNIQUE_WORK_NAME = "follow_up_reminder"
        const val NOTIFICATION_ID = 4105
        const val EXTRA_ENTRY_ID = "pipeline_entry_id"

        /** Deep link to one entry's Prep Sheet. */
        fun prepUri(entryId: String): Uri = Uri.parse("applyallai://prep/$entryId")

        /** Last millisecond of today in [zoneId]. */
        fun endOfTodayMillis(zoneId: String, now: Instant = Instant.now()): Long {
            val zone = runCatching { ZoneId.of(zoneId) }.getOrDefault(ZoneId.systemDefault())
            return now.atZone(zone).toLocalDate()
                .atTime(23, 59, 59, 999_999_999)
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
        }

        /** Enqueue one daily unique periodic job; repeated calls keep the existing job. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<FollowUpReminderWorker>(
                24,
                TimeUnit.HOURS,
                1,
                TimeUnit.HOURS,
            ).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        private fun quietHoursEnabled(prefs: SharedPreferences): Boolean = runCatching {
            val raw = prefs.getString("onboarding_draft", null) ?: return true
            Json.parseToJsonElement(raw).jsonObject["quietHours"]?.jsonPrimitive?.booleanOrNull ?: true
        }.getOrDefault(true)
    }
}
