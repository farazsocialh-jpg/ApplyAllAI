package com.jobradar.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build

/**
 * Notification channel for First-Mover radar alerts. The alert engine itself is a
 * later phase (it needs a live feed and a sync worker); this creates the channel
 * the runtime permission is requested for.
 */
object RadarNotifications {

    const val CHANNEL_ID = "radar_alerts"
    const val CHANNEL_FIRST_MOVER = "first_mover_alerts"
    const val CHANNEL_FOLLOW_UP = "follow_up_nudges"
    const val CHANNEL_INTERVIEW = "interview_reminders"
    const val CHANNEL_SYNC = "sync_status"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channels = listOf(
            NotificationChannel(CHANNEL_FIRST_MOVER, "First-Mover Alerts", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(CHANNEL_FOLLOW_UP, "Follow-Up Nudges", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(CHANNEL_INTERVIEW, "Interview Reminders", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(CHANNEL_SYNC, "Sync Status", NotificationManager.IMPORTANCE_LOW),
        )
        channels.forEach { channel ->
            if (manager.getNotificationChannel(channel.id) == null) manager.createNotificationChannel(channel)
        }
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Radar alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "First-Mover matches above your threshold, during your quiet hours."
                },
            )
        }
    }
}
