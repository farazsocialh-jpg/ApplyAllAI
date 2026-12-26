package com.jobradar.app

import com.jobradar.app.data.JobBrowseMode
import com.jobradar.app.data.Listing
import com.jobradar.core.trust.EmployerLegitimacy
import com.jobradar.core.trust.ListingAuthenticity
import com.jobradar.core.trust.RecruitmentActivity
import com.jobradar.core.trust.TrustDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A location change keeps the old listings visible and shows loading. */
class LocationChangeLoadingTest {

    private fun listing(id: String) = Listing(
        id = id,
        title = "Data Analyst",
        employer = "Acme",
        location = "Doha",
        remote = false,
        employmentType = "Full-Time",
        salaryMin = null,
        salaryMax = null,
        description = "",
        skills = emptyList(),
        postedHoursAgo = 1.0,
        sourceTier = 1,
        sourceLabel = "Greenhouse",
        applyUrl = "https://example.com/$id",
        trust = TrustDraft(
            employer = EmployerLegitimacy.PROBABLE,
            listing = ListingAuthenticity.PLAUSIBLE,
            activity = RecruitmentActivity.PUBLISHED_ACTIVITY_UNKNOWN,
        ),
    )

    @Test
    fun `location change keeps listings and sets loading state`() {
        val listings = listOf(listing("one"), listing("two"))
        val before = RadarUiState(
            liveListings = listings,
            selectedCountry = "QA",
            selectedCity = "Doha",
            currentPage = 3,
            totalJobsCount = 120,
            jobOffset = 40,
            hasMoreJobs = true,
            discoveryInFlight = false,
            exploreInFlight = false,
        )

        val after = before.withLocationLoading(
            country = "AE",
            city = "Dubai",
            statusMessage = "Dubai, AE",
        )

        assertEquals(listings, after.liveListings)
        assertEquals("AE", after.selectedCountry)
        assertEquals("Dubai", after.selectedCity)
        assertTrue(after.discoveryInFlight)
        assertFalse(after.exploreInFlight)
        assertEquals(1, after.currentPage)
        assertEquals(0, after.totalJobsCount)
        assertEquals(0, after.jobOffset)
        assertFalse(after.hasMoreJobs)
        assertEquals("Dubai, AE", after.message)
    }

    @Test
    fun `multi country location selection keeps canonical fields together`() {
        val before = RadarUiState(
            liveListings = listOf(listing("one")),
            selectedCountry = "QA",
            selectedCity = "Doha",
        )

        val after = before.withLocationLoading(
            country = "QA",
            city = "Doha",
            workModes = setOf("remote"),
            countries = listOf("QA", "AE"),
            cities = listOf("Doha"),
            globalRemote = true,
        )

        assertEquals(listOf("QA", "AE"), after.selectedCountries)
        assertEquals(listOf("Doha"), after.selectedCities)
        assertTrue(after.includeGlobalRemote)
        assertEquals(setOf("remote"), after.workModeFilter)
        assertEquals(before.liveListings, after.liveListings)
        assertTrue(after.discoveryInFlight)
    }

    @Test
    fun `location change in explore mode shows explore loading too`() {
        val listings = listOf(listing("one"))
        val before = RadarUiState(
            liveListings = listings,
            allJobsMode = true,
            jobBrowseMode = JobBrowseMode.ALL_JOBS,
        )

        val after = before.withLocationLoading(country = "AE", city = "Dubai")

        assertEquals(listings, after.liveListings)
        assertTrue(after.exploreInFlight)
        assertTrue(after.discoveryInFlight)
    }
}
