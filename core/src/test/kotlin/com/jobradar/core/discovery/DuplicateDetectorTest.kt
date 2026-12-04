package com.jobradar.core.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateDetectorTest {

    private val description = "Own the billing platform end to end, lead two engineers, " +
        "ship weekly and keep checkout latency under 200ms for three million sessions."

    @Test
    fun `minhash paramaters follow b16 r8`() {
        assertEquals(16, MinHash.BANDS)
        assertEquals(8, MinHash.ROWS)
        assertEquals(128, MinHash.PERMUTATIONS)
    }

    @Test
    fun `nearly identical listings cluster together`() {
        val a = JobDocument("1", "Senior Backend Engineer", "Acme", "Berlin", description)
        val b = JobDocument("2", "Senior Backend Engineer (m/f/d)", "Acme", "Berlin", "$description Apply now.")
        val unrelated = JobDocument(
            "3", "Product Designer", "Northwind", "Lisbon",
            "Design the roadmap with research, prototype in Figma, and run usability studies every sprint.",
        )
        val clusters = DuplicateDetector.clusters(listOf(a, b, unrelated))
        assertEquals(1, clusters.size)
        assertEquals(listOf("1", "2"), clusters.single().memberIds)
        assertEquals("1", clusters.single().canonicalId)
    }

    @Test
    fun `different employers are never clustered`() {
        val a = JobDocument("1", "Senior Backend Engineer", "Acme", "Berlin", description)
        val b = JobDocument("2", "Senior Backend Engineer", "Globex", "Berlin", description)
        assertTrue(DuplicateDetector.clusters(listOf(a, b)).isEmpty())
    }

    @Test
    fun `jaccard handles empty sets`() {
        assertEquals(1.0, MinHash.jaccard(emptySet(), emptySet()), 1e-9)
        assertEquals(0.0, MinHash.jaccard(setOf(1), emptySet()), 1e-9)
    }

    @Test
    fun `signatures are stable across runs`() {
        val first = MinHash.signature(MinHash.shingles(description))
        val second = MinHash.signature(MinHash.shingles(description))
        assertTrue(first.contentEquals(second))
    }
}
