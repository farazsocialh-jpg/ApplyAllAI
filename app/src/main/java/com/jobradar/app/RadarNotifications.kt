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

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Radar alerts",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "First-Mover matches above your threshold, during your quiet hours."
            },
        )
    }
}
