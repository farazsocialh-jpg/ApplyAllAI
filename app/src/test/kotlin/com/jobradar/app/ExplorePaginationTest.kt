package com.jobradar.app

import com.jobradar.app.data.Listing
import com.jobradar.app.data.Persona
import com.jobradar.app.data.Profile
import com.jobradar.app.data.RadarRanker
import com.jobradar.core.trust.EmployerLegitimacy
import com.jobradar.core.trust.ListingAuthenticity
import com.jobradar.core.trust.RecruitmentActivity
import com.jobradar.core.trust.TrustDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** On-demand Explore paging stays bounded, clamped, and replaces each page. */
class ExplorePaginationTest {

    private fun listing(id: String) = Listing(
        id = id,
        title = "Data analyst",
        employer = "Acme",
        location = "Remote",
        remote = true,
        employmentType = "Full-Time",
        salaryMin = null,
        salaryMax = null,
        description = "Role $id",
        skills = emptyList(),
        postedHoursAgo = 1.0,
        sourceTier = 2,
        sourceLabel = "hf_catalog",
        applyUrl = "https://example.com/$id",
        trust = TrustDraft(
            employer = EmployerLegitimacy.PROBABLE,
            listing = ListingAuthenticity.PLAUSIBLE,
            activity = RecruitmentActivity.PUBLISHED_ACTIVITY_UNKNOWN,
        ),
    )

    @Test
    fun `loadPage clamps lower and upper bounds`() {
        assertEquals(1, clampExplorePage(0, 200))
        assertEquals(1, clampExplorePage(-5, 200))
        assertEquals(10, clampExplorePage(15, 200))
        assertEquals(10, clampExplorePage(10, 200))
        assertEquals(5, clampExplorePage(5, 0))
    }

    @Test
    fun `search and country changes reset current page and total count`() {
        val paged = RadarUiState(currentPage = 7, totalJobsCount = 500)
        val searched = paged.copy(search = "nurse").resetExplorePaging()
        val located = paged.copy(selectedCountry = "QA").resetExplorePaging()
        assertEquals(1, searched.currentPage)
        assertEquals(0, searched.totalJobsCount)
        assertEquals(1, located.currentPage)
        assertEquals(0, located.totalJobsCount)
    }

    @Test
    fun `explore page replaces previous rows and never exceeds page size`() {
        val firstPage = RadarUiState(
            liveListings = (0 until EXPLORE_PAGE_SIZE).map { listing("first-$it") },
            currentPage = 1,
            totalJobsCount = 200,
        )
        val secondPage = firstPage.withExplorePageResult(
            page = 2,
            listings = (0 until EXPLORE_PAGE_SIZE).map { listing("second-$it") },
            totalCount = 200,
        )
        assertEquals(EXPLORE_PAGE_SIZE, secondPage.liveListings.size)
        assertTrue(secondPage.liveListings.all { it.id.startsWith("second-") })
        assertEquals(2, secondPage.currentPage)
        assertEquals(200, secondPage.totalJobsCount)

        val oversized = firstPage.withExplorePageResult(
            page = 3,
            listings = (0 until 25).map { listing("extra-$it") },
            totalCount = 200,
        )
        assertTrue(oversized.liveListings.size <= EXPLORE_PAGE_SIZE)
        assertTrue(oversized.liveListings.none { it.id.startsWith("first-") })
    }

    @Test
    fun `withExplorePageResult deduplicates before taking page size`() {
        val listings = mutableListOf<Listing>()
        // Duplicate id "dup-0" appears twice within the first entries.
        listings.add(listing("dup-0"))
        listings.add(listing("dup-0"))
        for (i in 1 until 25) listings.add(listing("unique-$i"))
        val state = RadarUiState().withExplorePageResult(
            page = 1,
            listings = listings,
            totalCount = listings.size,
        )
        assertEquals(EXPLORE_PAGE_SIZE, state.liveListings.size)
        assertEquals(EXPLORE_PAGE_SIZE, state.liveListings.map { it.id }.distinct().size)
    }

    @Test
    fun `explore keeps all twenty rows even with zero skill overlap`() {
        val persona = Persona(
            id = "p",
            name = "P",
            targetTitles = emptyList(),
            seniority = "",
            location = "",
            workMode = "Remote",
            employmentTypes = setOf("Full-Time"),
            salaryFloor = null,
            demandSkills = emptyList(),
        )
        val profile = Profile(
            fullName = "Test",
            contactEmail = "",
            bullets = emptyList(),
            persona = persona,
            skills = emptyList(),
            languages = emptyList(),
            needsSponsorship = false,
            holdsLicense = false,
            holdsClearance = false,
        )
        val listings = (0 until EXPLORE_PAGE_SIZE).map { listing("job-$it").copy(skills = listOf("Kotlin", "Java")) }
        val ranked = RadarRanker.scoreOnly(listings, persona, profile, "")
        assertEquals(EXPLORE_PAGE_SIZE, ranked.size)
    }
}
