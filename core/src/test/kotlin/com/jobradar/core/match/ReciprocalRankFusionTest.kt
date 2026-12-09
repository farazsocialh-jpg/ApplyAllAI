package com.jobradar.core.match

import org.junit.Assert.assertEquals
import org.junit.Test

class ReciprocalRankFusionTest {

    @Test
    fun `fuses with k equals sixty and one based ranks`() {
        assertEquals(60, ReciprocalRankFusion.K)
        val fused = ReciprocalRankFusion.fuse(
            listOf(
                WeightedRanking(1.0, listOf("a", "b")),
                WeightedRanking(1.0, listOf("b", "c")),
            ),
        )
        assertEquals(listOf("b", "a", "c"), fused.map { it.first })
        assertEquals(1.0 / 62 + 1.0 / 61, fused.first().second, 1e-12)
    }

    @Test
    fun `weights scale contribution`() {
        val fused = ReciprocalRankFusion.fuse(
            listOf(
                WeightedRanking(2.0, listOf("a")),
                WeightedRanking(1.0, listOf("b")),
            ),
        )
        assertEquals("a", fused.first().first)
    }

    @Test
    fun `missing documents contribute nothing`() {
        val fused = ReciprocalRankFusion.fuse(
            listOf(
                WeightedRanking(1.0, listOf("a", "b", "c")),
                WeightedRanking(1.0, listOf("c")),
            ),
        )
        assertEquals(setOf("a", "b", "c"), fused.map { it.first }.toSet())
        assertEquals("c", fused.first().first)
    }
}
