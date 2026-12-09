package com.jobradar.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Shared, Compose-observable UI state for the screen-scoped ViewModels.
 *
 * One instance is owned by [RadarViewModel]; each feature ViewModel mutates the
 * same snapshot instead of keeping a second copy, so the split never creates
 * competing sources of truth.
 */
class RadarSharedState(initial: RadarUiState = RadarUiState()) {

    var value: RadarUiState by mutableStateOf(initial)
        private set

    /** Read-only snapshot for screens and derived state. */
    val state: RadarUiState get() = value

    fun update(block: (RadarUiState) -> RadarUiState) {
        value = block(value)
    }

    fun set(next: RadarUiState) {
        value = next
    }
}
