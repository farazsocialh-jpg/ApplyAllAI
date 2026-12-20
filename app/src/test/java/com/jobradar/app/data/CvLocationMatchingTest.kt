package com.jobradar.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CvLocationMatchingTest {

    @Test
    fun `matchRawLocation parses city and country`() {
        val sel = DiscoveryClient.matchRawLocation("Doha, Qatar")
        assertEquals(listOf("QA"), sel.selectedCountries)
        assertEquals(listOf("Doha"), sel.selectedCities)
    }

    @Test
    fun `aliases agree`() {
        assertEquals(DiscoveryClient.matchRawLocation("London, UK"), DiscoveryClient.matchLocation("London, UK"))
        assertEquals(DiscoveryClient.matchRawLocation("London, UK"), DiscoveryClient.canonicalLocation("London, UK"))
        assertEquals(DiscoveryClient.matchRawLocation("London, UK"), DiscoveryClient.parseLocation("London, UK"))
    }

    @Test
    fun `empty input returns empty selection`() {
        val sel = DiscoveryClient.matchRawLocation("")
        assertTrue(sel.selectedCountries.isEmpty())
        assertTrue(sel.selectedCities.isEmpty())
    }

    @Test
    fun `global remote detected`() {
        val sel = DiscoveryClient.matchRawLocation("Remote - Global")
        assertTrue(sel.includeGlobalRemote)
    }

    @Test
    fun `backward compatible storage read uses matchRawLocation`() {
        // Smoke: residenceCountryFromLocation still works
        assertEquals("GB", DiscoveryClient.residenceCountryFromLocation("London, United Kingdom"))
    }
}