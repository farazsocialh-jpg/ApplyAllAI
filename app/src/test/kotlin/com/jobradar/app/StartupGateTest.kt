package com.jobradar.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Startup gate: four steps tied to real work — cache (0→20%), fetch (20→60%),
 * matching ticks (60→85%), ranking + commit (85→100%). No timers, no backend.
 */
class StartupGateTest {

    private fun gate(
        saved: Int = 0,
        fetched: Int? = 100,
        scored: Int = 100,
        matches: Int = 12,
        scoreFails: Boolean = false,
        emitted: MutableList<StartupGateState> = mutableListOf(),
        order: MutableList<String> = mutableListOf(),
    ) = StartupGate(
        checkCache = { order += "cache"; saved },
        fetchJobs = { order += "fetch"; fetched },
        scoreJobs = { onProgress ->
            order += "score"
            if (scoreFails) error("score failed")
            onProgress(scored, scored)
        },
        rankJobs = { order += "rank"; matches },
        emit = { emitted += it },
    )

    @Test
    fun `online run follows cache fetch score rank in order`() = runBlocking {
        val emitted = mutableListOf<StartupGateState>()
        val order = mutableListOf<String>()
        val result = gate(saved = 120, emitted = emitted, order = order).run()

        assertEquals(listOf("cache", "fetch", "score", "rank"), order)
        assertEquals(StartupStepStatus.DONE, result.cacheStatus)
        assertEquals(StartupStepStatus.DONE, result.fetchStatus)
        assertEquals(StartupStepStatus.DONE, result.matchingStatus)
        assertEquals(StartupStepStatus.DONE, result.rankingStatus)
        assertEquals(120, result.savedCount)
        assertEquals(100, result.fetchedCount)
        assertEquals(12, result.matchCount ?: -1)
        assertEquals(1.0f, result.progress)
        assertNull(result.errorMessage)
        // The gate itself never closes the state; the ViewModel closes it on commit.
        assertTrue(result.isBootstrapping)
        // Progress is monotonic and starts at 0%.
        val progress = emitted.map { it.progress }
        assertEquals(progress.sorted(), progress)
        assertEquals(0f, emitted.first().progress)
        assertEquals(StartupStepStatus.IN_PROGRESS, emitted.first().cacheStatus)
        // Checkpoints match the table: 20% -> 60% -> 85% -> 100%.
        assertTrue(emitted.any { it.progress == StartupProgress.CACHE_DONE && it.cacheStatus == StartupStepStatus.DONE })
        assertTrue(emitted.any { it.progress == StartupProgress.FETCH_DONE })
        assertTrue(emitted.any { it.progress == StartupProgress.MATCHING_DONE })
        assertEquals(1.0f, emitted.last().progress)
    }

    @Test
    fun `fresh start shows zero saved and still fetches`() = runBlocking {
        val result = gate(saved = 0).run()
        assertEquals(0, result.savedCount)
        assertEquals(StartupStepStatus.DONE, result.cacheStatus)
        assertEquals(StartupStepStatus.DONE, result.fetchStatus)
    }

    @Test
    fun `offline with cache falls back to saved rows and continues`() = runBlocking {
        val emitted = mutableListOf<StartupGateState>()
        val order = mutableListOf<String>()
        val result = gate(saved = 120, fetched = null, emitted = emitted, order = order).run()

        assertEquals(StartupStepStatus.FAILED, result.fetchStatus)
        assertTrue(result.hasOfflineFallback)
        assertEquals(120, result.fetchedCount)
        assertEquals(StartupStepStatus.DONE, result.matchingStatus)
        assertEquals(StartupStepStatus.DONE, result.rankingStatus)
        assertEquals(1.0f, result.progress)
        assertTrue(order.contains("score"))
        assertTrue(order.contains("rank"))
        assertEquals("Offline — using cache", result.errorMessage)
    }

    @Test
    fun `offline without cache stops for an inline retry`() = runBlocking {
        val order = mutableListOf<String>()
        val result = gate(saved = 0, fetched = null, order = order).run()

        assertEquals(StartupStepStatus.FAILED, result.fetchStatus)
        assertFalse(result.hasOfflineFallback)
        assertEquals(StartupStepStatus.PENDING, result.matchingStatus)
        assertEquals(StartupStepStatus.PENDING, result.rankingStatus)
        assertEquals("Could not fetch jobs. Check your connection and retry.", result.errorMessage)
        assertFalse(order.contains("score"))
        assertFalse(order.contains("rank"))
        // The screen stays on the loading state with Retry.
        assertTrue(result.isBootstrapping)
    }

    @Test
    fun `matching progress uses the real processed over total tick`() = runBlocking {
        val emitted = mutableListOf<StartupGateState>()
        val result = gate(saved = 1, scored = 100, emitted = emitted).run()
        val ticks = emitted.filter {
            it.matchTotal > 0 && it.progress in StartupProgress.MATCHING_STARTED..StartupProgress.MATCHING_DONE
        }
        assertTrue(ticks.isNotEmpty())
        assertTrue(ticks.all { it.matchProcessed <= it.matchTotal })
        assertTrue(ticks.all { it.progress in StartupProgress.MATCHING_STARTED..StartupProgress.MATCHING_DONE })
        assertEquals(StartupStepStatus.DONE, result.matchingStatus)
    }

    @Test
    fun `matching failure keeps ranking pending`() = runBlocking {
        val order = mutableListOf<String>()
        val result = gate(scoreFails = true, order = order).run()
        assertEquals(StartupStepStatus.FAILED, result.matchingStatus)
        assertEquals(StartupStepStatus.PENDING, result.rankingStatus)
        assertFalse(order.contains("rank"))
    }

    @Test
    fun `startup gate state defaults to bootstrapping synchronously`() {
        assertTrue(StartupGateState().isBootstrapping)
        assertTrue(RadarUiState().startup.isBootstrapping)
        assertNull(StartupGateState().matchCount)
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
