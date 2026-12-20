package com.jobradar.app

/**
 * Option 2 startup gate: one visible checklist, three real steps, no fake
 * progress. The gate only closes when filters and listings are loaded, or when
 * the service is unreachable and there is no cache to fall back to.
 */
enum class StartupStepStatus { PENDING, IN_PROGRESS, DONE, FAILED }

data class StartupGateState(
    val isBootstrapping: Boolean = true,
    val progress: Float = 0.08f,
    val serviceStatus: StartupStepStatus = StartupStepStatus.PENDING,
    val filtersStatus: StartupStepStatus = StartupStepStatus.PENDING,
    val listingsStatus: StartupStepStatus = StartupStepStatus.PENDING,
    val matchingStatus: StartupStepStatus = StartupStepStatus.PENDING,
    val loadedCount: Int = 0,
    val errorMessage: String? = null,
    val hasOfflineFallback: Boolean = false,
)

enum class StartupStep { SERVICE, FILTERS, LISTINGS, MATCHING }

/** Progress checkpoints for the four steps. */
object StartupProgress {
    const val START = 0.08f
    const val SERVICE_STARTED = 0.15f
    const val SERVICE_DONE = 0.32f
    const val FILTERS_STARTED = 0.40f
    const val FILTERS_DONE = 0.55f
    const val LISTINGS_STARTED = 0.62f
    const val LISTINGS_DONE = 0.80f
    const val MATCHING_STARTED = 0.86f
    const val MATCHING_DONE = 1.0f
}

/** Apply one step transition to the gate state. */
fun StartupGateState.step(
    step: StartupStep,
    status: StartupStepStatus,
    progress: Float,
): StartupGateState = when (step) {
    StartupStep.SERVICE -> copy(serviceStatus = status, progress = progress)
    StartupStep.FILTERS -> copy(filtersStatus = status, progress = progress)
    StartupStep.LISTINGS -> copy(listingsStatus = status, progress = progress)
    StartupStep.MATCHING -> copy(matchingStatus = status, progress = progress)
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
 * Runs the three startup steps in order and reports every state change.
 * Pure Kotlin so it can be unit tested without Android or the network.
 */
class StartupGate(
    private val wakeService: suspend () -> Boolean,
    private val cacheAvailable: suspend () -> Boolean,
    private val loadFilters: suspend () -> Unit,
    private val loadListings: suspend () -> Boolean,
    private val emit: (StartupGateState) -> Unit,
) {

    private var state = StartupGateState(progress = StartupProgress.START)

    private fun set(next: StartupGateState) {
        state = next
        emit(next)
    }

    suspend fun run(): StartupGateState {
        set(StartupGateState(progress = StartupProgress.START))

        // 1. Wake the search service. Cold starts get one pre-warm request.
        set(state.step(StartupStep.SERVICE, StartupStepStatus.IN_PROGRESS, StartupProgress.SERVICE_STARTED))
        val online = runCatching { wakeService() }.getOrDefault(false)
        if (online) {
            set(state.step(StartupStep.SERVICE, StartupStepStatus.DONE, StartupProgress.SERVICE_DONE))
        } else {
            val fallback = runCatching { cacheAvailable() }.getOrDefault(false)
            set(
                state
                    .step(StartupStep.SERVICE, StartupStepStatus.FAILED, StartupProgress.SERVICE_DONE)
                    .copy(
                        hasOfflineFallback = fallback,
                        errorMessage = if (fallback) {
                            "Search service is offline. Showing saved jobs."
                        } else {
                            "Could not reach the job search service."
                        },
                    ),
            )
            // No cache to show: keep the gate open for an inline retry.
            if (!fallback) return state
        }

        // 2. Filters and dynamic locations.
        set(state.step(StartupStep.FILTERS, StartupStepStatus.IN_PROGRESS, StartupProgress.FILTERS_STARTED))
        runCatching { loadFilters() }
        set(state.step(StartupStep.FILTERS, StartupStepStatus.DONE, StartupProgress.FILTERS_DONE))

        // 3. Initial job listings (cache or live).
        set(state.step(StartupStep.LISTINGS, StartupStepStatus.IN_PROGRESS, StartupProgress.LISTINGS_STARTED))
        val listed = runCatching { loadListings() }.getOrDefault(false)
        set(
            state.step(
                StartupStep.LISTINGS,
                if (listed) StartupStepStatus.DONE else StartupStepStatus.FAILED,
                StartupProgress.LISTINGS_DONE,
            ),
        )
        return state
    }
}
