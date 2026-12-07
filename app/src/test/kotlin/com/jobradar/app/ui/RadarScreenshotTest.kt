package com.jobradar.app.ui

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.jobradar.app.RadarViewModel
import com.jobradar.app.ui.cvlab.CvLabScreen
import com.jobradar.app.ui.feed.RadarFeedScreen
import com.jobradar.app.ui.intel.IntelScreen
import com.jobradar.app.ui.theme.JobRadarTheme
import com.jobradar.app.ui.warroom.WarRoomScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Real Roborazzi screenshots of the main Radar screens in both shipped themes.
 * Record with `./gradlew :app:recordRoborazziDebug`; verify with
 * `./gradlew :app:verifyRoborazziDebug`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class RadarScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private fun vm(): RadarViewModel =
        RadarViewModel(ApplicationProvider.getApplicationContext<Application>())

    private fun capture(name: String, dark: Boolean, content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            JobRadarTheme(darkTheme = dark) { content() }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test
    fun radarFeedSwissLight() {
        val vm = vm()
        capture("RadarFeedScreen_swiss", dark = false) { RadarFeedScreen(vm.state, vm) }
    }

    @Test
    fun radarFeedPureOledDark() {
        val vm = vm()
        capture("RadarFeedScreen_oled", dark = true) { RadarFeedScreen(vm.state, vm) }
    }

    @Test
    fun cvLabSwissLight() {
        val vm = vm()
        capture("CvLabScreen_swiss", dark = false) { CvLabScreen(vm.state, vm) }
    }

    @Test
    fun cvLabPureOledDark() {
        val vm = vm()
        capture("CvLabScreen_oled", dark = true) { CvLabScreen(vm.state, vm) }
    }

    @Test
    fun warRoomSwissLight() {
        val vm = vm()
        capture("WarRoomScreen_swiss", dark = false) { WarRoomScreen(vm.state, vm) }
    }

    @Test
    fun warRoomPureOledDark() {
        val vm = vm()
        capture("WarRoomScreen_oled", dark = true) { WarRoomScreen(vm.state, vm) }
    }

    @Test
    fun intelSwissLight() {
        val vm = vm()
        capture("IntelScreen_swiss", dark = false) { IntelScreen(vm.state, vm) }
    }

    @Test
    fun intelPureOledDark() {
        val vm = vm()
        capture("IntelScreen_oled", dark = true) { IntelScreen(vm.state, vm) }
    }
}
