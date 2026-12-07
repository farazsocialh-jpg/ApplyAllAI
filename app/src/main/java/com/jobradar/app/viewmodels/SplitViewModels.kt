package com.jobradar.app.viewmodels

import androidx.lifecycle.ViewModel
import com.jobradar.app.FeedMode
import com.jobradar.app.RadarSharedState
import com.jobradar.app.RadarUiState
import com.jobradar.app.data.RadarTab
import kotlinx.coroutines.flow.StateFlow

/**
 * Real feature-scoped ViewModels introduced for v2.4. Behaviour still lives in
 * the app-scoped [com.jobradar.app.RadarViewModel] for now, but each screen owns
 * a lifecycle ViewModel that observes the shared state and exposes only the
 * intents its screen needs. That keeps the monolithic ViewModel from growing
 * new per-screen code while the split is completed.
 */
abstract class RadarScreenViewModel(protected val shared: RadarSharedState) : ViewModel() {
    val state: StateFlow<RadarUiState> = shared.state

    protected fun update(block: (RadarUiState) -> RadarUiState) = shared.update(block)
}

class RadarFeedViewModel(shared: RadarSharedState) : RadarScreenViewModel(shared) {
    fun openJob(id: String) = update { it.copy(openJobId = id, deepLinkJobId = null, sniper = null) }
    fun closeJob() = update { it.copy(openJobId = null, deepLinkJobId = null, sniper = null) }
    fun setMode(mode: FeedMode) = update { it.copy(mode = mode) }
}

class CvLabViewModel(shared: RadarSharedState) : RadarScreenViewModel(shared) {
    fun openTab() = update { it.copy(tab = RadarTab.CV_LAB) }
    fun selectTemplate(templateId: String) = update { it.copy(selectedTemplate = templateId) }
}

class WarRoomViewModel(shared: RadarSharedState) : RadarScreenViewModel(shared) {
    fun openTab() = update { it.copy(tab = RadarTab.WAR_ROOM) }
    fun selectApplication(id: String?) = update { it.copy(selectedAppId = id) }
}

class IntelViewModel(shared: RadarSharedState) : RadarScreenViewModel(shared) {
    fun openTab() = update { it.copy(tab = RadarTab.INTEL) }
    fun setContactRoleFilter(role: String) = update { it.copy(contactRoleFilter = role) }
}

class AuthSettingsViewModel(shared: RadarSharedState) : RadarScreenViewModel(shared) {
    fun openSettings() = update { it.copy(showSettings = true) }
    fun closeSettings() = update { it.copy(showSettings = false) }
    fun setApiBaseUrl(url: String) = update { it.copy(apiBaseUrl = url) }
}

class RadarViewModelGraph(val shared: RadarSharedState = RadarSharedState()) {
    val feed = RadarFeedViewModel(shared)
    val cvLab = CvLabViewModel(shared)
    val warRoom = WarRoomViewModel(shared)
    val intel = IntelViewModel(shared)
    val authSettings = AuthSettingsViewModel(shared)
}
