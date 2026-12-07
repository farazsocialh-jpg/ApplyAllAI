package com.jobradar.app.viewmodels

import androidx.lifecycle.ViewModel
import com.jobradar.app.FeedMode
import com.jobradar.app.RadarSharedState
import com.jobradar.app.RadarUiState
import com.jobradar.app.data.RadarTab
import com.jobradar.app.data.WarRoomDetailTab
import com.jobradar.app.deepLinkTo

/**
 * Base for the screen-scoped ViewModels introduced in v2.4.
 *
 * Every screen VM shares one [RadarSharedState] (owned by
 * [com.jobradar.app.RadarViewModel]) and only exposes the intents its screen
 * needs. Data-heavy work (repositories, outbox, scheduling) stays in the
 * app-scoped owner; navigation, selection and filter state live here.
 */
abstract class RadarScreenViewModel(protected val shared: RadarSharedState) : ViewModel() {
    val state: RadarUiState get() = shared.state

    protected fun update(block: (RadarUiState) -> RadarUiState) = shared.update(block)
}

class RadarFeedViewModel(
    shared: RadarSharedState,
    private val refresh: (RadarUiState) -> RadarUiState = { it },
) : RadarScreenViewModel(shared) {

    fun selectPersona(id: String) = update { refresh(it.copy(activePersonaId = id)) }
    fun setFilter(filter: com.jobradar.app.data.FeedFilter) =
        update { refresh(it.copy(filter = filter)) }

    fun setSearch(query: String) = update { refresh(it.copy(search = query)) }

    fun setMode(mode: FeedMode) = update { it.copy(mode = mode, focusIndex = 0) }

    fun setPlausibleOptIn(show: Boolean) = update { refresh(it.copy(plausibleOptIn = show)) }

    fun focusNext() = update {
        if (it.feed.isEmpty()) it else it.copy(focusIndex = (it.focusIndex + 1) % it.feed.size)
    }

    fun focusPrevious() = update {
        if (it.feed.isEmpty()) it else it.copy(focusIndex = (it.focusIndex - 1 + it.feed.size) % it.feed.size)
    }

    fun openJob(id: String) = update {
        it.copy(openJobId = id, deepLinkJobId = null, urlCheck = null, sniper = null)
    }

    /** Notification/deep-link entry: synthesizes the parent Radar -> Job stack. */
    fun openDeepLink(id: String) = update { it.deepLinkTo(id) }

    fun closeJob() = update {
        it.copy(openJobId = null, deepLinkJobId = null, urlCheck = null, applyInFlight = false, sniper = null)
    }
}

class CvLabViewModel(shared: RadarSharedState) : RadarScreenViewModel(shared) {
    fun selectTemplate(templateId: String) = update { it.copy(selectedTemplate = templateId) }
}

class WarRoomViewModel(shared: RadarSharedState) : RadarScreenViewModel(shared) {
    fun selectApplication(
        applicationId: String,
        tab: WarRoomDetailTab = WarRoomDetailTab.STAGE,
    ) = update { it.copy(selectedAppId = applicationId, warRoomDetailTab = tab) }

    fun clearSelectedApplication() = update {
        it.copy(selectedAppId = null, warRoomDetailTab = WarRoomDetailTab.STAGE)
    }

    fun setDetailTab(tab: WarRoomDetailTab) = update { it.copy(warRoomDetailTab = tab) }

    fun setContactRoleFilter(filter: String) =
        update { it.copy(contactRoleFilter = filter.ifBlank { "All" }) }
}

class IntelViewModel(shared: RadarSharedState) : RadarScreenViewModel(shared) {
    fun openTab() = update { it.copy(tab = RadarTab.INTEL) }
}

class AuthSettingsViewModel(shared: RadarSharedState) : RadarScreenViewModel(shared) {
    fun openSettings() = update { it.copy(showSettings = true) }

    fun closeSettings() = update { it.copy(showSettings = false) }
}

/** Manual DI graph: one shared state, one VM per screen, no extra framework. */
class RadarViewModelGraph(
    val shared: RadarSharedState,
    refresh: (RadarUiState) -> RadarUiState = { it },
) {
    val feed = RadarFeedViewModel(shared, refresh)
    val cvLab = CvLabViewModel(shared)
    val warRoom = WarRoomViewModel(shared)
    val intel = IntelViewModel(shared)
    val authSettings = AuthSettingsViewModel(shared)
}
