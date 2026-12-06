package com.jobradar.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build

/**
 * Notification channels (v2.4). Categories: First-Mover Alerts, Follow-Up Nudges,
 * Interview Reminders, Sync Status.
 */
object RadarNotifications {

    const val CHANNEL_FIRST_MOVER = "first_mover_alerts"
    const val CHANNEL_FOLLOW_UP = "follow_up_nudges"
    const val CHANNEL_INTERVIEW = "interview_reminders"
    const val CHANNEL_SYNC = "sync_status"
    // Legacy id kept for compatibility.
    const val CHANNEL_ID = CHANNEL_FIRST_MOVER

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
}
