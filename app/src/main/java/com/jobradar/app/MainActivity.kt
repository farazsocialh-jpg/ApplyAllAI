package com.jobradar.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import com.jobradar.app.ui.RadarApp
import com.jobradar.app.ui.splash.SplashScreen

class MainActivity : ComponentActivity() {

    private lateinit var radarViewModel: RadarViewModel

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RadarNotifications.ensureChannel(this)
        requestNotificationPermissionIfNeeded()
        radarViewModel = ViewModelProvider(this)[RadarViewModel::class.java]
        handleDeepLink(intent)
        setContent {
            val state = radarViewModel.state
            val isDark = when (state.theme) {
                ThemeChoice.SYSTEM -> isSystemInDarkTheme()
                ThemeChoice.SWISS_LIGHT -> false
                ThemeChoice.OLED_DARK -> true
            }
            enableEdgeToEdge(
                statusBarStyle = if (isDark) {
                    SystemBarStyle.dark(android.graphics.Color.parseColor("#0D1117"))
                } else {
                    SystemBarStyle.light(
                        android.graphics.Color.parseColor("#F6F8FA"),
                        android.graphics.Color.parseColor("#F6F8FA"),
                    )
                },
                navigationBarStyle = if (isDark) {
                    SystemBarStyle.dark(android.graphics.Color.parseColor("#0D1117"))
                } else {
                    SystemBarStyle.light(
                        android.graphics.Color.parseColor("#FFFFFF"),
                        android.graphics.Color.parseColor("#FFFFFF"),
                    )
                },
            )
            var showSplash by rememberSaveable { mutableStateOf(true) }

            Crossfade(
                targetState = showSplash,
                animationSpec = tween(durationMillis = 350),
                label = "splash_transition",
            ) { isSplash ->
                if (isSplash) {
                    SplashScreen(
                        onFinished = { showSplash = false },
                        muteAudio = false,
                    )
                } else {
                    RadarApp(radarViewModel)
                }
            }
        }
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
     *
     * `applyallai://prep/{entryId}` opens the Action Hub Prep Sheet for one
     * pipeline entry (daily follow-up reminder).
     */
    private fun handleDeepLink(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme == "applyallai" && uri.host == "prep") {
            val entryId = uri.pathSegments.firstOrNull().orEmpty()
            if (::radarViewModel.isInitialized && entryId.isNotBlank()) {
                radarViewModel.openActionPrep(entryId)
            }
            return
        }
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
