package com.jobradar.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationDropdownTest {

    @Test
    fun `empty query returns no suggestions`() {
        assertEquals(emptyList<LocationSuggestion>(), DiscoveryClient.searchLocations(""))
        assertEquals(emptyList<LocationSuggestion>(), DiscoveryClient.searchLocations("   "))
    }

    @Test
    fun `caps at limit between 6 and 8`() {
        val res = DiscoveryClient.searchLocations("a", limit = 6)
        assertTrue(res.size <= 6)
        val res8 = DiscoveryClient.searchLocations("a", limit = 8)
        assertTrue(res8.size <= 8)
        // default cap
        assertTrue(DiscoveryClient.searchLocations("a").size <= 8)
    }

    @Test
    fun `limit coerced into range`() {
        assertEquals(DiscoveryClient.searchLocations("a", limit = 0).size, DiscoveryClient.searchLocations("a", limit = 1).size.coerceAtMost(1))
    }

    @Test
    fun `aliases agree`() {
        assertEquals(DiscoveryClient.searchLocations("do"), DiscoveryClient.searchGeo("do"))
        assertEquals(DiscoveryClient.searchLocations("do"), DiscoveryClient.locationSearch("do"))
        assertEquals(DiscoveryClient.searchLocations("do"), DiscoveryClient.autocompleteLocations("do"))
        assertEquals(DiscoveryClient.searchLocations("do"), DiscoveryClient.locationSuggestions("do"))
    }

    @Test
    fun `city suggestion includes country`() {
        val s = DiscoveryClient.searchLocations("doha").firstOrNull { it.type == "city" }
        assertEquals("city", s?.type)
        assertEquals("QA", s?.countryCode)
    }
}