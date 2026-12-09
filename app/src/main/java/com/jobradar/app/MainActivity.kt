package com.jobradar.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import com.jobradar.app.ui.RadarApp

class MainActivity : ComponentActivity() {

    private lateinit var radarViewModel: RadarViewModel

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        RadarNotifications.ensureChannel(this)
        requestNotificationPermissionIfNeeded()
        radarViewModel = ViewModelProvider(this)[RadarViewModel::class.java]
        handleDeepLink(intent)
        setContent { RadarApp(radarViewModel) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    /**
     * `applyallai://job/{id}`, `https://applyall.ai/job/{id}` and the equivalent
     * notification payload open the Job Deep Dive with a synthesized Radar parent
     * so predictive back returns to the feed rather than exiting.
     */
    private fun handleDeepLink(intent: Intent?) {
        val uri = intent?.data ?: return
        val segments = uri.pathSegments.orEmpty()
        val jobId = when {
            segments.size >= 2 && segments[segments.size - 2] == "job" -> segments.last()
            segments.size == 1 && !segments.first().isNullOrBlank() -> segments.first()
            else -> null
        } ?: return
        if (!::radarViewModel.isInitialized || jobId.isBlank()) return
        radarViewModel.openDeepLink(jobId)
    }

    /** Spec preference step: notifications are opt-in, so ask for the runtime grant (Step 9). */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        val optedIn = getSharedPreferences("radar", MODE_PRIVATE)
            .getBoolean("notifications", false)
        if (!granted && optedIn) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** Call from onboarding Step 9 to request POST_NOTIFICATIONS inline. */
    fun requestNotificationsPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
