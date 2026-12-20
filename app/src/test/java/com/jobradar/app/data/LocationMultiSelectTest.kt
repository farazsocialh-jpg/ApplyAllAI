package com.jobradar.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationMultiSelectTest {

    @Test
    fun `addLocationCity adds country and city`() {
        val (countries, cities) = addLocationCity(emptyList(), emptyList(), "Doha", "QA")
        assertEquals(listOf("QA"), countries)
        assertEquals(listOf("Doha"), cities)
    }

    @Test
    fun `addLocationCity is idempotent`() {
        val (c1, ci1) = addLocationCity(listOf("QA"), listOf("Doha"), "Doha", "QA")
        assertEquals(listOf("QA"), c1)
        assertEquals(listOf("Doha"), ci1)
    }

    @Test
    fun `aliases agree`() {
        assertEquals(addLocationCity(emptyList(), emptyList(), "Doha", "QA"), addSelectedCity(emptyList(), emptyList(), "Doha", "QA"))
        assertEquals(addLocationCity(emptyList(), emptyList(), "Doha", "QA"), selectLocationCity(emptyList(), emptyList(), "Doha", "QA"))
    }

    @Test
    fun `removeLocationCountry removes cities in country`() {
        val (countries, cities) = removeLocationCountry(listOf("QA", "AE"), listOf("Doha", "Dubai"), "QA")
        assertEquals(listOf("AE"), countries)
        assertEquals(listOf("Dubai"), cities)
    }

    @Test
    fun `removeLocationCountry aliases`() {
        assertEquals(removeLocationCountry(listOf("QA"), listOf("Doha"), "QA"), removeSelectedCountry(listOf("QA"), listOf("Doha"), "QA"))
    }

    @Test
    fun `no arbitrary text saved - chips only from catalog`() {
        val suggestions = DiscoveryClient.searchLocations("xyznonexistent")
        assertTrue(suggestions.isEmpty())
    }
}