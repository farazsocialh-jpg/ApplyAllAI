package com.jobradar.app.ui.feed

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import androidx.test.core.app.ApplicationProvider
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
import com.jobradar.app.ui.theme.ApplyAllAppTheme
import com.jobradar.core.match.MatchResult
import com.jobradar.core.match.MatchStatus
import com.jobradar.core.match.MatchTier
import com.jobradar.core.match.MatchedSkill
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Compose behavior tests for the Jobs hub: bootstrap loading, location change
 * keeps old cards with a progress bar, and Matched never leads with weak jobs.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class JobsHubUiTest {

    @get:Rule
    val compose = createComposeRule()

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

    private fun newVm(): RadarViewModel =
        RadarViewModel(ApplicationProvider.getApplicationContext<Application>()).also { vm ->
            // Skip the initial-location effect so the test never touches the network.
            vm.update { it.copy(selectedCountry = "QA", selectedCountries = listOf("QA")) }
        }

    private fun baseRanked(): RankedListing =
        RadarRanker.rank(
            listings = DemoData.listings,
            persona = persona,
            profile = profile,
            search = "",
            filter = FeedFilter.ALL,
            showPlausible = true,
        ).first()

    private fun job(
        id: String,
        title: String,
        tier: MatchTier,
        score: Int?,
        status: MatchStatus = MatchStatus.SCORED,
        skillHits: List<String> = listOf("kotlin"),
    ): RankedListing {
        val base = baseRanked()
        return base.copy(
            listing = base.listing.copy(
                id = id,
                title = title,
                employer = "Acme",
                location = "Doha, QA",
            ),
            skillHits = skillHits,
            matchResult = MatchResult(
                status = status,
                overallScore = score,
                tier = tier,
                skillsScore = score,
                experienceScore = score,
                domainScore = score,
                matchedSkills = if (status == MatchStatus.SCORED) {
                    listOf(MatchedSkill("kotlin"))
                } else {
                    emptyList()
                },
            ),
        )
    }

    private fun baseState(feed: List<RankedListing> = emptyList()) = RadarUiState(
        profile = profile,
        personas = listOf(persona),
        activePersonaId = persona.id,
        feed = feed,
        selectedCountry = "QA",
        selectedCity = "",
        selectedCities = emptyList(),
        search = "",
        allJobsMode = false,
        startup = StartupGateState(isBootstrapping = false, progress = 1f),
    )

    @Test
    fun bootstrapShowsLoadingInsteadOfEmptyState() {
        val vm = newVm()
        val state = baseState().copy(
            discoveryInFlight = true,
            startup = StartupGateState(
                isBootstrapping = true,
                progress = 0.40f,
                fetchStatus = StartupStepStatus.IN_PROGRESS,
                matchProcessed = 3,
                matchTotal = 10,
            ),
        )
        compose.setContent { ApplyAllAppTheme(darkTheme = false) { JobsHubScreen(state, vm) } }
        compose.waitForIdle()

        compose.onNodeWithText("Matching against your CV…").assertIsDisplayed()
        compose.onNodeWithText("Nothing on the radar").assertIsNotDisplayed()
        compose.onNodeWithText("No strong matches yet").assertDoesNotExist()
        compose.onNodeWithText("Confirm your Master Profile first.").assertDoesNotExist()
    }

    @Test
    fun locationChangeKeepsMatchingCardAndShowsProgress() {
        val vm = newVm()
        val strong = job("strong-1", "Senior Android Engineer", MatchTier.STRONG_FIT, 86)
        val initial = baseState(feed = listOf(strong))
        val holder = mutableStateOf(initial)
        compose.setContent { ApplyAllAppTheme(darkTheme = false) { JobsHubScreen(holder.value, vm) } }
        compose.waitForIdle()
        compose.onNodeWithText("Senior Android Engineer").assertIsDisplayed()

        compose.runOnIdle {
            holder.value = initial.withLocationLoading(
                country = "QA",
                city = "Doha",
                statusMessage = "Doha, QA",
            )
        }
        compose.waitForIdle()

        // The old card stays visible while the new slice loads, with a progress bar.
        compose.onNodeWithText("Senior Android Engineer").assertIsDisplayed()
        compose.onAllNodesWithText("Doha").onFirst().assertIsDisplayed()
        compose.onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
            .assertCountEquals(1)
        compose.onNodeWithText("Nothing on the radar").assertIsNotDisplayed()
    }

    @Test
    fun locationChangeThatFiltersOldJobsShowsLoadingNotEmptyState() {
        val vm = newVm()
        val strong = job("strong-1", "Senior Android Engineer", MatchTier.STRONG_FIT, 86)
        val initial = baseState(feed = listOf(strong))
        val holder = mutableStateOf(initial)
        compose.setContent { ApplyAllAppTheme(darkTheme = false) { JobsHubScreen(holder.value, vm) } }
        compose.waitForIdle()

        compose.runOnIdle {
            holder.value = initial.withLocationLoading(
                country = "AE",
                city = "Dubai",
                statusMessage = "Dubai, AE",
            )
        }
        compose.waitForIdle()

        // The Doha card is filtered out by the new location, but loading is shown
        // instead of an empty-state verdict.
        compose.onAllNodesWithText("Dubai").onFirst().assertIsDisplayed()
        compose.onNodeWithText("Matching against your CV…").assertIsDisplayed()
        compose.onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
            .assertCountEquals(1)
        compose.onNodeWithText("Nothing on the radar").assertIsNotDisplayed()
        compose.onNodeWithText("No strong matches yet").assertDoesNotExist()
    }

    @Test
    fun matchedHidesWeakAndTitleOnlyJobs() {
        val vm = newVm()
        val strong = job("strong-1", "Senior Android Engineer", MatchTier.STRONG_FIT, 86)
        val weak = job("weak-1", "Junior Data Entry", MatchTier.LOW_FIT, 22)
        val titleOnly = job(
            id = "unparsed-1",
            title = "Android Engineer Unparsed",
            tier = MatchTier.SCORE_UNAVAILABLE,
            score = null,
            status = MatchStatus.UNPARSED,
            skillHits = emptyList(),
        )
        val state = baseState(feed = listOf(strong, weak, titleOnly))
        compose.setContent { ApplyAllAppTheme(darkTheme = false) { JobsHubScreen(state, vm) } }
        compose.waitForIdle()

        compose.onNodeWithText("Senior Android Engineer").assertIsDisplayed()
        compose.onNodeWithText("Junior Data Entry").assertDoesNotExist()
        compose.onNodeWithText("Android Engineer Unparsed").assertDoesNotExist()
        compose.onNodeWithText("1 job").assertIsDisplayed()
    }

    @Test
    fun matchedWithOnlyWeakJobsShowsEmptyCopyAndExploreAction() {
        val vm = newVm()
        val weak = job("weak-1", "Junior Data Entry", MatchTier.LOW_FIT, 22)
        val state = baseState(feed = listOf(weak))
        compose.setContent { ApplyAllAppTheme(darkTheme = false) { JobsHubScreen(state, vm) } }
        compose.waitForIdle()

        compose.onNodeWithText("Junior Data Entry").assertDoesNotExist()
        compose.onNodeWithText("No strong matches yet").assertIsDisplayed()
        compose.onNodeWithText("Open Explore").assertIsDisplayed()
    }

    @Test
    fun exploreBrowsingDoesNotOverwriteMatchedLiveListings() {
        val vm = newVm()
        val strong = job("strong-1", "Senior Android Engineer", MatchTier.STRONG_FIT, 86)
        vm.update {
            it.copy(
                profile = profile,
                personas = listOf(persona),
                activePersonaId = persona.id,
                feed = listOf(strong),
                liveListings = listOf(strong.listing),
                selectedCountry = "QA",
                selectedCountries = listOf("QA"),
                search = "",
                allJobsMode = false,
                startup = StartupGateState(isBootstrapping = false, progress = 1f),
            )
        }
        val beforeLive = vm.state.liveListings

        // Simulate browsing Explore through the same entry point the hub uses.
        vm.setAllJobsMode(true)

        // Explore browsing must never replace the Matched liveListings.
        org.junit.Assert.assertEquals(beforeLive, vm.state.liveListings)

        val holder = mutableStateOf(vm.state)
        compose.setContent { ApplyAllAppTheme(darkTheme = false) { JobsHubScreen(holder.value, vm) } }
        compose.waitForIdle()
    }

    @Test
    fun exploreSearchDoesNotOverwriteMatchedFeed() {
        val vm = newVm()
        val strong = job("strong-1", "Senior Android Engineer", MatchTier.STRONG_FIT, 86)
        vm.update {
            it.copy(
                profile = profile,
                personas = listOf(persona),
                activePersonaId = persona.id,
                feed = listOf(strong),
                liveListings = listOf(strong.listing),
                selectedCountry = "QA",
                selectedCountries = listOf("QA"),
                search = "",
                allJobsMode = true,
                startup = StartupGateState(isBootstrapping = false, progress = 1f),
            )
        }
        val beforeLive = vm.state.liveListings

        // Simulate an Explore search through the same entry point the hub uses.
        vm.setSearch("nurse")

        // Explore search must never replace the Matched liveListings.
        org.junit.Assert.assertEquals(beforeLive, vm.state.liveListings)
        org.junit.Assert.assertEquals("nurse", vm.state.search)

        val holder = mutableStateOf(vm.state)
        compose.setContent { ApplyAllAppTheme(darkTheme = false) { JobsHubScreen(holder.value, vm) } }
        compose.waitForIdle()
    }
}
