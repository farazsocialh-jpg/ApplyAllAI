package com.jobradar.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.ThemeChoice
import com.jobradar.app.ui.cvlab.CvLabScreen
import com.jobradar.app.ui.feed.RadarFeedScreen
import com.jobradar.app.ui.job.JobDeepDiveScreen
import com.jobradar.app.ui.onboarding.OnboardingScreen
import com.jobradar.app.ui.settings.SettingsScreen
import com.jobradar.app.ui.sniper.SniperReviewSheet
import com.jobradar.app.ui.theme.JobRadarTheme

@Composable
fun RadarApp(state: RadarUiState, vm: RadarViewModel) {
    val darkTheme = when (state.theme) {
        ThemeChoice.SYSTEM -> false // placeholder; actual system resolution handled by activity
        ThemeChoice.SWISS_LIGHT -> false
        ThemeChoice.OLED_DARK -> true
    }
    JobRadarTheme(darkTheme = darkTheme, fontScale = state.fontScale) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            val navController = rememberNavController()
            var showSniper by remember { mutableStateOf(false) }
            NavHost(navController = navController, startDestination = "onboarding") {
                composable("onboarding") {
                    OnboardingScreen(state = state, vm = vm, onEnterRadar = { navController.navigate("radar") })
                }
                composable("radar") {
                    RadarFeedScreen(
                        state = state,
                        vm = vm,
                        listStates = listOf("all", "saved", "dismissed"),
                        dismissReasons = listOf("Not relevant", "Low fit", "Already applied"),
                        reportReasons = listOf("Spam", "Misleading", "Duplicate"),
                    )
                }
                composable("job/{id}") { backStackEntry ->
                    val id = backStackEntry.arguments?.getString("id")
                    JobDeepDiveScreen(state = state, vm = vm, jobId = id)
                }
                composable("cvlab") {
                    CvLabScreen(state = state, vm = vm)
                }
            }
            if (showSniper && state.sniper != null) {
                SniperReviewSheet(sniper = state.sniper!!, state = state, vm = vm)
            }
            // trigger sniper sheet when sniper state present
            if (state.sniper != null && !showSniper) {
                showSniper = true
            }
            if (state.sniper == null) {
                showSniper = false
            }
        }
    }
}
