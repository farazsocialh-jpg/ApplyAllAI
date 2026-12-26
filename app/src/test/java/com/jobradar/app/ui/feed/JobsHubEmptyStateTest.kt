package com.jobradar.app.ui.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Empty hub copy names the real cause and offers the right action. */
class JobsHubEmptyStateTest {

    @Test
    fun `missing profile asks for the master profile first`() {
        val copy = jobsEmptyCopy(
            tab = JobsTab.MATCHED,
            hasProfile = false,
            hasError = false,
            activeFilterCount = 0,
            locationFiltered = false,
        )
        assertEquals("Nothing on the radar", copy.title)
        assertEquals("Confirm your Master Profile first.", copy.message)
        assertNull(copy.action)
    }

    @Test
    fun `explore error offers retry`() {
        val copy = jobsEmptyCopy(
            tab = JobsTab.EXPLORE,
            hasProfile = true,
            hasError = true,
            activeFilterCount = 0,
            locationFiltered = false,
        )
        assertEquals(EmptyAction.RETRY, copy.action)
        assertEquals("Retry", copy.actionLabel)
    }

    @Test
    fun `strict filters offer clear filters`() {
        val copy = jobsEmptyCopy(
            tab = JobsTab.MATCHED,
            hasProfile = true,
            hasError = false,
            activeFilterCount = 2,
            locationFiltered = true,
        )
        assertEquals("No jobs match these filters.", copy.message)
        assertEquals(EmptyAction.CLEAR_FILTERS, copy.action)
        assertEquals("Clear filters", copy.actionLabel)
    }

    @Test
    fun `empty location on explore offers clear location`() {
        val copy = jobsEmptyCopy(
            tab = JobsTab.EXPLORE,
            hasProfile = true,
            hasError = false,
            activeFilterCount = 0,
            locationFiltered = true,
        )
        assertEquals("No jobs in this location.", copy.message)
        assertEquals(EmptyAction.CLEAR_LOCATION, copy.action)
        assertEquals("Clear location", copy.actionLabel)
    }

    @Test
    fun `empty matched offers explore and empty explore has no action`() {
        val matched = jobsEmptyCopy(
            tab = JobsTab.MATCHED,
            hasProfile = true,
            hasError = false,
            activeFilterCount = 0,
            locationFiltered = false,
        )
        assertEquals("No strong matches yet", matched.title)
        assertEquals(EmptyAction.OPEN_EXPLORE, matched.action)
        assertEquals("Open Explore", matched.actionLabel)

        val explore = jobsEmptyCopy(
            tab = JobsTab.EXPLORE,
            hasProfile = true,
            hasError = false,
            activeFilterCount = 0,
            locationFiltered = false,
        )
        assertNull(explore.action)
    }
}
