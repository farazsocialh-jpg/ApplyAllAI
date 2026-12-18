package com.jobradar.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import java.time.Instant
import java.time.ZoneId

/**
 * Notification channels (v2.4). Categories: First-Mover Alerts, Follow-Up Nudges,
 * Interview Reminders, Sync Status.
 *
 * Quiet hours are evaluated in the user's chosen IANA zone, never the device
 * default, so a travel or DST change still alerts at 07:00 local time.
 */
object RadarNotifications {

    const val CHANNEL_FIRST_MOVER = "first_mover_alerts"
    const val CHANNEL_FOLLOW_UP = "follow_up_nudges"
    const val CHANNEL_INTERVIEW = "interview_reminders"
    const val CHANNEL_SYNC = "sync_status"
    // Legacy id kept for compatibility.
    const val CHANNEL_ID = CHANNEL_FIRST_MOVER

    const val QUIET_START_HOUR = 22
    const val QUIET_END_HOUR = 7

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        fun create(id: String, name: String, desc: String, importance: Int = NotificationManager.IMPORTANCE_DEFAULT) {
            if (manager.getNotificationChannel(id) != null) return
            manager.createNotificationChannel(NotificationChannel(id, name, importance).apply { description = desc })
        }
        create(CHANNEL_FIRST_MOVER, "First-Mover Alerts", "High-match new roles above your threshold.")
        create(CHANNEL_FOLLOW_UP, "Follow-Up Nudges", "Reminders to follow up on applications.")
        create(CHANNEL_INTERVIEW, "Interview Reminders", "Upcoming interview and assessment reminders.")
        create(CHANNEL_SYNC, "Sync Status", "Outbox sync and account status.", NotificationManager.IMPORTANCE_LOW)
    }

    /** Unknown or blank zone ids fall back to the device zone instead of throwing. */
    fun zoneOf(zoneId: String): ZoneId =
        runCatching { ZoneId.of(zoneId.trim()) }.getOrDefault(ZoneId.systemDefault())

    fun hourOfDay(zoneId: String, now: Instant = Instant.now()): Int =
        now.atZone(zoneOf(zoneId)).hour

    /** 22:00–07:00 in [zoneId], only when the user enabled quiet hours. */
    fun isQuietHours(
        quietHoursEnabled: Boolean,
        zoneId: String,
        now: Instant = Instant.now(),
    ): Boolean {
        if (!quietHoursEnabled) return false
        val hour = hourOfDay(zoneId, now)
        return hour >= QUIET_START_HOUR || hour < QUIET_END_HOUR
    }

    fun quietHoursLabel(zoneId: String): String =
        "${QUIET_START_HOUR.toString().padStart(2, '0')}:00–" +
            "${QUIET_END_HOUR.toString().padStart(2, '0')}:00 · ${zoneOf(zoneId).id}"

    /**
     * The instant quiet hours next end, or null when it is not quiet. Follow-up
     * nudges use this to report when the next alert is allowed.
     */
    fun quietHoursEndsAt(
        quietHoursEnabled: Boolean,
        zoneId: String,
        now: Instant = Instant.now(),
    ): Instant? {
        if (!isQuietHours(quietHoursEnabled, zoneId, now)) return null
        val zone = zoneOf(zoneId)
        val local = now.atZone(zone)
        val today = local.toLocalDate().atTime(QUIET_END_HOUR, 0).atZone(zone)
        val end = if (today.isAfter(local)) today else today.plusDays(1)
        return end.toInstant()
    }
}
