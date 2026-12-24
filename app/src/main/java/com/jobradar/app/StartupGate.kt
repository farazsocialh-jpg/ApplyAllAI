package com.jobradar.app

/**
 * Startup gate: four visible steps tied strictly to the real work of opening
 * Radar. There are no timers and no backend middleman. Progress and hints come
 * from real events:
 * 1. Checking saved cache — Room/SQLCipher cached listings + saved profile.
 * 2. Fetching latest jobs — Hugging Face CDN shard fetch and gunzip.
 * 3. Matching roles & skills — MatchEngine / RadarRanker batches on Default.
 * 4. Ranking your best fits — dedupe, filter, sort and one atomic UI commit.
 */
enum class StartupStepStatus { PENDING, IN_PROGRESS, DONE, FAILED }

data class StartupGateState(
    val isBootstrapping: Boolean = true,
    val progress: Float = 0f,
    val cacheStatus: StartupStepStatus = StartupStepStatus.PENDING,
    val fetchStatus: StartupStepStatus = StartupStepStatus.PENDING,
    val matchingStatus: StartupStepStatus = StartupStepStatus.PENDING,
    val rankingStatus: StartupStepStatus = StartupStepStatus.PENDING,
    /** Saved Room rows found in step 1; 0 means a fresh start. */
    val savedCount: Int = 0,
    /** Listings parsed from the fetched shard, or restored cache size offline. */
    val fetchedCount: Int = 0,
    /** Real scoring tick from step 3. */
    val matchProcessed: Int = 0,
    val matchTotal: Int = 0,
    /** Final ranked feed size, set when step 4 commits. */
    val matchCount: Int? = null,
    val errorMessage: String? = null,
    val hasOfflineFallback: Boolean = false,
)

enum class StartupStep { CACHE, FETCH, MATCHING, RANKING }

/** Progress checkpoints for the four steps: 0 → 20 → 60 → 85 → 100%. */
object StartupProgress {
    const val START = 0f
    const val CACHE_STARTED = 0f
    const val CACHE_DONE = 0.20f
    const val FETCH_STARTED = 0.20f
    const val FETCH_DONE = 0.60f
    const val MATCHING_STARTED = 0.60f
    const val MATCHING_DONE = 0.85f
    const val RANKING_STARTED = 0.86f
    const val RANKING_DONE = 1.0f

    /** Progress inside step 3 from the real processed / total tick. */
    fun matching(processed: Int, total: Int): Float {
        if (total <= 0) return MATCHING_STARTED
        val fraction = (processed.toFloat() / total).coerceIn(0f, 1f)
        return MATCHING_STARTED + (MATCHING_DONE - MATCHING_STARTED) * fraction
    }
}

/** Apply one step transition to the gate state. */
fun StartupGateState.step(
    step: StartupStep,
    status: StartupStepStatus,
    progress: Float,
): StartupGateState = when (step) {
    StartupStep.CACHE -> copy(cacheStatus = status, progress = progress)
    StartupStep.FETCH -> copy(fetchStatus = status, progress = progress)
    StartupStep.MATCHING -> copy(matchingStatus = status, progress = progress)
    StartupStep.RANKING -> copy(rankingStatus = status, progress = progress)
}

/**
 * Toasts that stay quiet while the startup gate is open: the loading screen
 * already shows the same information, so a snackbar would double it.
 */
fun isStartupToast(message: String?): Boolean {
    val text = message?.trim() ?: return false
    return text.startsWith("Radar ready") ||
        text.startsWith("Job search ·") ||
        text.startsWith("Live feed ·") ||
        text.startsWith("No feed yet.") ||
        text.startsWith("No jobs match") ||
        text.startsWith("Could not reach the job search service.")
}

/**
 * Runs the four startup steps in order and reports every state change.
 * Pure Kotlin so it can be unit tested without Android or the network.
 *
 * @param checkCache returns the saved Room listing count (0 = fresh start)
 * @param fetchJobs returns the parsed shard count, or null when offline
 * @param scoreJobs runs the real matching work; calls [onProgress] per batch
 * @param rankJobs runs the final rank/commit and returns the match count
 */
class StartupGate(
    private val checkCache: suspend () -> Int,
    private val fetchJobs: suspend () -> Int?,
    private val scoreJobs: suspend (onProgress: (Int, Int) -> Unit) -> Unit,
    private val rankJobs: suspend () -> Int,
    private val emit: (StartupGateState) -> Unit,
) {

    private var state = StartupGateState()

    private fun set(next: StartupGateState) {
        state = next
        emit(next)
    }

    suspend fun run(): StartupGateState {
        // 1. Checking saved cache (0% -> 20%)
        set(
            StartupGateState(
                progress = StartupProgress.CACHE_STARTED,
                cacheStatus = StartupStepStatus.IN_PROGRESS,
            ),
        )
        val saved = runCatching { checkCache() }.getOrDefault(0)
        set(
            state.step(StartupStep.CACHE, StartupStepStatus.DONE, StartupProgress.CACHE_DONE)
                .copy(savedCount = saved)
                .step(StartupStep.FETCH, StartupStepStatus.IN_PROGRESS, StartupProgress.FETCH_STARTED),
        )

        // 2. Fetching latest jobs (20% -> 60%)
        val fetched = runCatching { fetchJobs() }.getOrNull()
        if (fetched == null) {
            if (saved <= 0) {
                set(
                    state.step(StartupStep.FETCH, StartupStepStatus.FAILED, StartupProgress.FETCH_DONE)
                        .copy(errorMessage = "Could not fetch jobs. Check your connection and retry."),
                )
                // No cache to show: keep the gate open for an inline retry.
                return state
            }
            set(
                state.step(StartupStep.FETCH, StartupStepStatus.FAILED, StartupProgress.FETCH_DONE)
                    .copy(
                        hasOfflineFallback = true,
                        fetchedCount = saved,
                        errorMessage = "Offline — using cache",
                    )
                    .step(StartupStep.MATCHING, StartupStepStatus.IN_PROGRESS, StartupProgress.MATCHING_STARTED),
            )
        } else {
            set(
                state.step(StartupStep.FETCH, StartupStepStatus.DONE, StartupProgress.FETCH_DONE)
                    .copy(fetchedCount = fetched)
                    .step(StartupStep.MATCHING, StartupStepStatus.IN_PROGRESS, StartupProgress.MATCHING_STARTED),
            )
        }

        // 3. Matching roles & skills (60% -> 85%)
        val scored = runCatching {
            scoreJobs { processed, total ->
                set(
                    state.copy(
                        matchProcessed = processed,
                        matchTotal = total,
                        progress = StartupProgress.matching(processed, total),
                    ),
                )
            }
        }.isSuccess
        set(
            if (scored) {
                state.step(StartupStep.MATCHING, StartupStepStatus.DONE, StartupProgress.MATCHING_DONE)
                    .step(StartupStep.RANKING, StartupStepStatus.IN_PROGRESS, StartupProgress.RANKING_STARTED)
            } else {
                state.step(StartupStep.MATCHING, StartupStepStatus.FAILED, StartupProgress.MATCHING_DONE)
            },
        )

        // 4. Ranking your best fits (85% -> 100%)
        if (scored) {
            val count = runCatching { rankJobs() }.getOrNull()
            set(
                if (count != null) {
                    state.step(StartupStep.RANKING, StartupStepStatus.DONE, StartupProgress.RANKING_DONE)
                        .copy(matchCount = count)
                } else {
                    state.step(StartupStep.RANKING, StartupStepStatus.FAILED, StartupProgress.RANKING_DONE)
                },
            )
        }
        return state
    }
}
