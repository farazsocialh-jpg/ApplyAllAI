package com.jobradar.core.tailor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TailoringTest {

    private val bullets = listOf(
        "Reduced checkout latency by 40% for 2M sessions",
        "Led a team of 6 engineers across billing",
        "Responsible for weekly reporting",
    )
    private val target = TailorTarget(
        jobTitle = "Staff Backend Engineer",
        employer = "Northwind Labs",
        description = "Kotlin services on Kubernetes with PostgreSQL and observability.",
        skills = listOf("kotlin", "postgresql", "kubernetes"),
        personaTitles = listOf("Staff Backend Engineer"),
    )

    @Test
    fun `tailored cv is grounded and asks no questions`() {
        val variant = TailoringEngine.tailor(
            profileName = "A candidate",
            bullets = bullets,
            skills = listOf("kotlin", "postgresql"),
            target = target,
        )
        assertTrue(variant.changes.isNotEmpty())
        assertTrue(variant.questions.isEmpty())
        assertTrue(variant.summary.contains("Staff Backend Engineer"))
        assertTrue(variant.emphasizedSkills.contains("kotlin"))
        assertFalse(variant.emphasizedSkills.contains("kubernetes"))
    }

    @Test
    fun `tailoring keeps every source bullet and reports a fit estimate`() {
        val variant = TailoringEngine.tailor("A candidate", bullets, listOf("kotlin"), target)
        assertEquals(bullets.size, variant.bullets.size)
        assertTrue(variant.fitAfter >= variant.fitBefore)
        assertTrue(variant.changes.any { it.kind == ChangeKind.SUMMARY })
        assertTrue(variant.changes.any { it.kind == ChangeKind.REORDER })
    }

    @Test
    fun `confirmed skills raise the tailored fit estimate`() {
        val plain = TailoringEngine.tailor("A candidate", bullets, listOf("kotlin"), target)
        val confirmed = TailoringEngine.tailor(
            profileName = "A candidate",
            bullets = bullets,
            skills = listOf("kotlin"),
            target = target,
            confirmedSkills = listOf("postgresql"),
        )
        assertTrue(confirmed.fitAfter >= plain.fitAfter)
        assertTrue(confirmed.emphasizedSkills.contains("postgresql"))
    }
}
