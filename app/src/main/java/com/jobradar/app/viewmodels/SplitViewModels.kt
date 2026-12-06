package com.jobradar.app.viewmodels

import com.jobradar.app.RadarSharedState
import com.jobradar.app.RadarUiState

/**
 * Domain-focused ViewModel facades. Logic remains in RadarViewModel for now to avoid
 * risky wide refactors; these expose shared state boundaries (feed/cv/warroom/intel/auth).
 * Shared state is provided via RadarSharedState (app-scoped).
 */
class RadarFeedViewModel(val shared: RadarSharedState)
class CvLabViewModel(val shared: RadarSharedState)
class WarRoomViewModel(val shared: RadarSharedState)
class IntelViewModel(val shared: RadarSharedState)
class AuthSettingsViewModel(val shared: RadarSharedState)

class RadarViewModelGraph(val shared: RadarSharedState = RadarSharedState()) {
    val feed = RadarFeedViewModel(shared)
    val cvLab = CvLabViewModel(shared)
    val warRoom = WarRoomViewModel(shared)
    val intel = IntelViewModel(shared)
    val authSettings = AuthSettingsViewModel(shared)
}
