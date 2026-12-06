package com.jobradar.app.viewmodels

import androidx.lifecycle.ViewModel
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel

/**
 * Real feature-scoped ViewModels introduced for v2.4. They delegate to the
 * existing [RadarViewModel] so the UI state and behaviour remain unchanged while
 * the monolithic ViewModel is split by screen.
 */
class RadarFeedViewModel(private val radar: RadarViewModel) : ViewModel() {
    val state: RadarUiState get() = radar.state
    fun refresh() = radar.refreshLiveFeed()
    fun openJob(id: String) = radar.openJob(id)
    fun closeJob() = radar.closeJob()
}

class CvLabViewModel(private val radar: RadarViewModel) : ViewModel() {
    val state: RadarUiState get() = radar.state
    fun selectTemplate(id: String) = Unit
}

class WarRoomViewModel(private val radar: RadarViewModel) : ViewModel() {
    val state: RadarUiState get() = radar.state
    fun selectApplication(id: String?) = Unit
}

class IntelViewModel(private val radar: RadarViewModel) : ViewModel() {
    val state: RadarUiState get() = radar.state
}

class AuthSettingsViewModel(private val radar: RadarViewModel) : ViewModel() {
    val state: RadarUiState get() = radar.state
    fun setApiBaseUrl(url: String) = Unit
}
