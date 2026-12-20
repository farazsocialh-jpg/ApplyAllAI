package com.jobradar.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Option 2 startup gate: the three steps run in order, progress never moves
 * backwards, an offline service falls back to the cache, and startup toasts
 * stay quiet.
 */
class StartupGateTest {

    private fun gate(
        online: Boolean = true,
        cached: Boolean = false,
        listed: Boolean = true,
        emitted: MutableList<StartupGateState> = mutableListOf(),
        order: MutableList<String> = mutableListOf(),
    ) = StartupGate(
        wakeService = { order += "service"; online },
        cacheAvailable = { order += "cache"; cached },
        loadFilters = { order += "filters" },
        loadListings = { order += "listings"; listed },
        emit = { emitted += it },
    )

    @Test
    fun `online run marks every step done and never goes backwards`() = runBlocking {
        val emitted = mutableListOf<StartupGateState>()
        val order = mutableListOf<String>()
        val result = gate(emitted = emitted, order = order).run()

        assertEquals(listOf("service", "filters", "listings"), order)
        assertEquals(StartupStepStatus.DONE, result.serviceStatus)
        assertEquals(StartupStepStatus.DONE, result.filtersStatus)
        assertEquals(StartupStepStatus.DONE, result.listingsStatus)
        assertEquals(0.8f, result.progress)
        assertNull(result.errorMessage)
        // The gate itself never closes the state; the ViewModel does after a delay.
        assertTrue(result.isBootstrapping)
        // Progress is monotonic and starts at the low checkpoint.
        val progress = emitted.map { it.progress }
        assertEquals(progress.sorted(), progress)
        assertTrue(emitted.first().progress <= 0.10f)
        // The first emission is the gate reset.
        assertTrue(emitted.first().serviceStatus == StartupStepStatus.PENDING)
    }

    @Test
    fun `offline service with cache continues and reports the fallback`() = runBlocking {
        val emitted = mutableListOf<StartupGateState>()
        val order = mutableListOf<String>()
        val result = gate(online = false, cached = true, emitted = emitted, order = order).run()

        assertEquals(StartupStepStatus.FAILED, result.serviceStatus)
        assertTrue(result.hasOfflineFallback)
        assertEquals(StartupStepStatus.DONE, result.filtersStatus)
        assertEquals(StartupStepStatus.DONE, result.listingsStatus)
        assertEquals(0.8f, result.progress)
        assertTrue(order.contains("cache"))
        assertTrue(order.contains("listings"))
        assertEquals("Search service is offline. Showing saved jobs.", result.errorMessage)
    }

    @Test
    fun `offline service without cache stops for an inline retry`() = runBlocking {
        val emitted = mutableListOf<StartupGateState>()
        val order = mutableListOf<String>()
        val result = gate(online = false, cached = false, emitted = emitted, order = order).run()

        assertEquals(StartupStepStatus.FAILED, result.serviceStatus)
        assertFalse(result.hasOfflineFallback)
        assertEquals(StartupStepStatus.PENDING, result.filtersStatus)
        assertEquals(StartupStepStatus.PENDING, result.listingsStatus)
        assertEquals("Could not reach the job search service.", result.errorMessage)
        assertFalse(order.contains("filters"))
        assertFalse(order.contains("listings"))
        // The screen stays on the loading state with Retry and no Continue offline.
        assertTrue(result.isBootstrapping)
        assertTrue(emitted.all { it.isBootstrapping })
    }

    @Test
    fun `empty listings finish the gate with a failed listing step`() = runBlocking {
        val result = gate(listed = false).run()
        assertEquals(StartupStepStatus.FAILED, result.listingsStatus)
        assertEquals(0.8f, result.progress)
        assertNull(result.errorMessage)
    }

    @Test
    fun `startup gate state defaults to bootstrapping synchronously`() {
        assertTrue(StartupGateState().isBootstrapping)
        assertTrue(RadarUiState().startup.isBootstrapping)
    }

    @Test
    fun `offline fallback completes steps two and three without stalling`() = runBlocking {
        val emitted = mutableListOf<StartupGateState>()
        val result = gate(online = false, cached = true, emitted = emitted).run()

        assertEquals(StartupStepStatus.FAILED, result.serviceStatus)
        assertTrue(result.hasOfflineFallback)
        assertEquals(StartupStepStatus.DONE, result.filtersStatus)
        assertEquals(StartupStepStatus.DONE, result.listingsStatus)
        assertEquals(0.8f, result.progress)
        // Progress moves past the 15% service-started checkpoint to completion.
        assertTrue(emitted.map { it.progress }.maxOrNull() == 0.8f)
        assertTrue(emitted.none { it.progress == 0.15f && it === emitted.last() })
    }

    @Test
    fun `startup toasts are suppressed and real messages are kept`() {
        assertTrue(isStartupToast("Radar ready · no feed yet. Broaden radius/roles or paste a Tier 3 job URL."))
        assertTrue(isStartupToast("Job search · 12 listing(s)"))
        assertTrue(isStartupToast("Live feed · 4 listing(s)"))
        assertTrue(isStartupToast("No feed yet. Broaden radius/adjacent roles or paste a Tier 3 job URL."))
        assertTrue(isStartupToast("No jobs match your search."))
        assertTrue(isStartupToast("Could not reach the job search service."))
        assertFalse(isStartupToast(null))
        assertFalse(isStartupToast(""))
        assertFalse(isStartupToast("Saved to the War Room pipeline"))
        assertFalse(isStartupToast("Press back again to exit"))
    }
}
