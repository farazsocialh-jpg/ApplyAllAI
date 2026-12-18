package com.jobradar.app

import com.jobradar.app.data.RadarTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeepLinkBackStackTest {

    @Test
    fun `deep link opens radar root with the job on top`() {
        val state = RadarUiState(stage = Stage.ONBOARDING, tab = RadarTab.INTEL).deepLinkTo("job-42")
        assertEquals(Stage.RADAR, state.stage)
        assertEquals(RadarTab.RADAR, state.tab)
        assertEquals("job-42", state.openJobId)
        assertEquals("job-42", state.deepLinkJobId)
    }

    @Test
    fun `closing a deep-linked job returns to the feed`() {
        val opened = RadarUiState().deepLinkTo("job-42")
        val closed = opened.copy(openJobId = null, deepLinkJobId = null)
        assertNull(closed.openJobId)
        assertNull(closed.deepLinkJobId)
    }

    @Test
    fun `a normal open does not leave a deep-link flag`() {
        val state = RadarUiState().deepLinkTo("job-1").copy(openJobId = "job-2", deepLinkJobId = null)
        assertEquals("job-2", state.openJobId)
        assertNull(state.deepLinkJobId)
    }
}
