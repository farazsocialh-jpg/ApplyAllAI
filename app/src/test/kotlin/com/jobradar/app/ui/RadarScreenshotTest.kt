package com.jobradar.app.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.jobradar.core.action.AtsAuditEngine
import com.jobradar.core.action.AtsRecheckEngine
import com.jobradar.core.action.AtsRecheckState
import com.jobradar.core.action.AtsTarget
import com.github.takahirom.roborazzi.captureRoboImage
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.StartupGateState
import com.jobradar.app.StartupStepStatus
import com.jobradar.app.withLocationLoading
import com.jobradar.app.data.DemoData
import com.jobradar.app.data.FeedFilter
import com.jobradar.app.data.Profile
import com.jobradar.app.data.RadarRanker
import com.jobradar.app.data.RankedListing
import com.jobradar.app.data.ReviewDecision
import com.jobradar.app.data.SniperBulletState
import com.jobradar.app.data.SniperParagraphState
import com.jobradar.app.data.SniperReorderState
import com.jobradar.app.data.SniperState
import com.jobradar.app.ui.action.ActionHubScreen
import com.jobradar.app.ui.cvlab.CvLabScreen
import com.jobradar.app.ui.feed.JobsHubScreen
import com.jobradar.app.ui.intel.IntelScreen
import com.jobradar.app.ui.job.JobDeepDiveScreen
import com.jobradar.app.ui.sniper.SniperReviewSheet
import com.jobradar.app.ui.theme.ApplyAllAppTheme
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

    private val persona = DemoData.personas.first()

    private val profile = Profile(
        fullName = "Avery Quinn",
        contactEmail = "avery.quinn@example.com",
        bullets = DemoData.SAMPLE_CV.lines().filter { it.isNotBlank() },
        persona = persona,
        skills = listOf("kotlin", "postgresql", "kubernetes", "system design", "observability"),
        languages = listOf("English"),
        needsSponsorship = false,
        holdsLicense = true,
        holdsClearance = true,
    )

    private fun ranked(): RankedListing =
        RadarRanker.rank(
            listings = DemoData.listings,
            persona = persona,
            profile = profile,
            search = "",
            filter = FeedFilter.ALL,
            showPlausible = true,
        ).first()

    private fun sniperFor(ranked: RankedListing): SniperState = SniperState(
        jobId = ranked.listing.id,
        jobTitle = ranked.listing.title,
        jobVersion = ranked.listing.version,
        masterVersionId = "master-2026-12-01",
        applyUrl = ranked.listing.applyUrl,
        fitBefore = 74,
        fitAfter = 88,
        summaryProposed = "Backend engineer who rebuilt a billing platform and cut checkout latency 40%.",
        summaryDecision = ReviewDecision.KEEP,
        bullets = listOf(
            SniperBulletState(
                sourceIndex = 0,
                original = profile.bullets[0],
                proposed = "Led six engineers rebuilding billing, cutting checkout latency 40%.",
                decision = ReviewDecision.KEEP,
            ),
            SniperBulletState(
                sourceIndex = 1,
                original = profile.bullets[1],
                proposed = "Shipped the multi-tenant PostgreSQL migration for 3M monthly sessions.",
                decision = ReviewDecision.PROPOSED,
            ),
        ),
        reorders = listOf(SniperReorderState(sourceIndex = 1, fromPosition = 1, toPosition = 0)),
        emphasizedSkills = listOf("kotlin", "postgresql", "kubernetes"),
        coverParagraphs = listOf(
            SniperParagraphState(0, "Dear hiring team, I led the billing rebuild at my current company."),
            SniperParagraphState(1, "I would bring the same PostgreSQL and Kotlin depth to this role."),
        ),
        questions = listOf("How do you support the 3M monthly sessions claim?"),
        tone = com.jobradar.core.tailor.CoverTone.CONCISE,
    )

    private fun capture(name: String, dark: Boolean, content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            ApplyAllAppTheme(darkTheme = dark) { content() }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test
    fun jobsHubSwissLight() {
        val vm = vm()
        capture("JobsHubScreen_swiss", dark = false) { JobsHubScreen(vm.state, vm) }
    }

    @Test
    fun jobsHubPureOledDark() {
        val vm = vm()
        capture("JobsHubScreen_oled", dark = true) { JobsHubScreen(vm.state, vm) }
    }

    private fun jobsHubLoadingState(): RadarUiState {
        val vm = vm()
        return vm.state.copy(
            profile = profile,
            personas = listOf(persona),
            activePersonaId = persona.id,
            feed = emptyList(),
            liveListings = emptyList(),
            selectedCountry = "QA",
            selectedCountries = listOf("QA"),
            discoveryInFlight = true,
            startup = StartupGateState(
                isBootstrapping = true,
                progress = 0.40f,
                fetchStatus = StartupStepStatus.IN_PROGRESS,
                matchProcessed = 3,
                matchTotal = 10,
            ),
        )
    }

    @Test
    fun jobsHubLoadingSwissLight() {
        val vm = vm()
        val state = jobsHubLoadingState()
        capture("JobsHubScreen_loading_swiss", dark = false) { JobsHubScreen(state, vm) }
    }

    @Test
    fun jobsHubLoadingPureOledDark() {
        val vm = vm()
        val state = jobsHubLoadingState()
        capture("JobsHubScreen_loading_oled", dark = true) { JobsHubScreen(state, vm) }
    }

    private fun jobsHubEmptyState(): RadarUiState {
        val vm = vm()
        return vm.state.copy(
            profile = profile,
            personas = listOf(persona),
            activePersonaId = persona.id,
            feed = emptyList(),
            liveListings = emptyList(),
            selectedCountry = "QA",
            selectedCountries = listOf("QA"),
            startup = StartupGateState(isBootstrapping = false, progress = 1f),
        )
    }

    @Test
    fun jobsHubEmptySwissLight() {
        val vm = vm()
        val state = jobsHubEmptyState()
        capture("JobsHubScreen_empty_swiss", dark = false) { JobsHubScreen(state, vm) }
    }

    @Test
    fun jobsHubEmptyPureOledDark() {
        val vm = vm()
        val state = jobsHubEmptyState()
        capture("JobsHubScreen_empty_oled", dark = true) { JobsHubScreen(state, vm) }
    }

    private fun jobsHubLocationChangeState(): RadarUiState {
        val vm = vm()
        val ranked = ranked()
        val initial = vm.state.copy(
            profile = profile,
            personas = listOf(persona),
            activePersonaId = persona.id,
            feed = listOf(ranked),
            liveListings = listOf(ranked.listing),
            selectedCountry = "QA",
            selectedCountries = listOf("QA"),
            selectedCity = "",
            selectedCities = emptyList(),
            startup = StartupGateState(isBootstrapping = false, progress = 1f),
        )
        return initial.withLocationLoading(
            country = "QA",
            city = "Doha",
            statusMessage = "Doha, QA",
        )
    }

    @Test
    fun jobsHubLocationChangeSwissLight() {
        val vm = vm()
        val state = jobsHubLocationChangeState()
        capture("JobsHubScreen_location_swiss", dark = false) { JobsHubScreen(state, vm) }
    }

    @Test
    fun jobsHubLocationChangePureOledDark() {
        val vm = vm()
        val state = jobsHubLocationChangeState()
        capture("JobsHubScreen_location_oled", dark = true) { JobsHubScreen(state, vm) }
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

    @Test
    fun jobDeepDiveSwissLight() {
        val vm = vm()
        val ranked = ranked()
        val state = vm.state.copy(feed = listOf(ranked), openJobId = ranked.listing.id)
        capture("JobDeepDiveScreen_swiss", dark = false) { JobDeepDiveScreen(ranked, state, vm) }
    }

    @Test
    fun jobDeepDivePureOledDark() {
        val vm = vm()
        val ranked = ranked()
        val state = vm.state.copy(feed = listOf(ranked), openJobId = ranked.listing.id)
        capture("JobDeepDiveScreen_oled", dark = true) { JobDeepDiveScreen(ranked, state, vm) }
    }

    private fun sniperState(): RadarUiState {
        val ranked = ranked()
        val sniper = sniperFor(ranked)
        return RadarUiState(
            feed = listOf(ranked),
            profile = profile,
            sniper = sniper,
            selectedTemplate = sniper.templateId,
            masterVersionId = sniper.masterVersionId,
            currentVersionId = sniper.masterVersionId,
        )
    }

    @Test
    fun sniperReviewSwissLight() {
        val vm = vm()
        val state = sniperState()
        capture("SniperReviewSheet_swiss", dark = false) {
            SniperReviewSheet(state.sniper!!, state, vm)
        }
    }

    @Test
    fun sniperReviewPureOledDark() {
        val vm = vm()
        val state = sniperState()
        capture("SniperReviewSheet_oled", dark = true) {
            SniperReviewSheet(state.sniper!!, state, vm)
        }
    }

    private fun atsState(): RadarUiState {
        val vm = vm()
        val baselineText = """
            Avery Quinn
            avery.quinn@example.com · +974 5555 0000 · linkedin.com/in/averyquinn

            Summary
            Backend engineer building billing and payments APIs for high-traffic products.

            Experience
            - Led 6 engineers rebuilding billing on Kotlin and PostgreSQL, cutting checkout latency 40%.
            - Shipped the multi-tenant PostgreSQL migration for 3M monthly sessions.
            - Ran Kubernetes rollouts for 12 services, cutting deploy time by 65%.
            - Mentored 4 engineers on observability and incident response.

            Skills
            Kotlin, PostgreSQL, Kubernetes, system design, observability

            Education
            BSc Computer Science
        """.trimIndent()
        val editedText = baselineText.replace(
            "Kotlin, PostgreSQL, Kubernetes, system design, observability",
            "Kotlin, PostgreSQL, Kubernetes, Docker, system design, observability",
        )
        val jd = "Backend Engineer. Requirements: Kotlin, PostgreSQL, Kubernetes, Docker. 3+ years of experience."
        val target = AtsTarget(
            requiredSkills = listOf("Kotlin", "PostgreSQL", "Kubernetes", "Docker"),
            jobTitle = "Backend Engineer",
            jobDescription = jd,
        )
        val baselineAudit = AtsAuditEngine.audit(target, baselineText)
        val currentAudit = AtsAuditEngine.audit(target, editedText)
        val appliedFix = baselineAudit.criticalFixes.firstOrNull { it.skill == "Docker" }
            ?: baselineAudit.polishItems.firstOrNull { it.skill == "Docker" }
        return vm.state.copy(
            atsTargetKind = "pasted",
            atsTargetLabel = "Pasted job description",
            atsJdText = jd,
            atsBaselineText = baselineText,
            atsResumeText = editedText,
            atsAppliedFixIds = setOfNotNull(appliedFix?.id),
            atsRecheck = AtsRecheckState(
                baseline = AtsRecheckEngine.score(target, baselineText),
                current = AtsRecheckEngine.score(target, editedText),
                fixes = emptyList(),
                baselineAudit = baselineAudit,
                currentAudit = currentAudit,
            ),
            atsLastAppliedFix = appliedFix,
        )
    }

    private fun captureAtsCheck(name: String, dark: Boolean) {
        val state = atsState()
        val vm = vm()
        compose.setContent {
            ApplyAllAppTheme(darkTheme = dark) {
                Surface(color = MaterialTheme.colorScheme.background) { ActionHubScreen(state, vm) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("ATS Check").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test
    fun atsCheckSwissLight() {
        captureAtsCheck("ActionHub_AtsCheck_swiss", dark = false)
    }

    @Test
    fun atsCheckPureOledDark() {
        captureAtsCheck("ActionHub_AtsCheck_oled", dark = true)
    }
}
