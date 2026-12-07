package com.jobradar.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Shared UI state across split domain ViewModels (manual DI; no extra deps). */
class RadarSharedState {
    private val _state = MutableStateFlow(RadarUiState())
    val state: StateFlow<RadarUiState> = _state.asStateFlow()
    val value: RadarUiState get() = _state.value
    fun update(block: (RadarUiState) -> RadarUiState) = _state.update(block)
    fun set(v: RadarUiState) { _state.value = v }
}
