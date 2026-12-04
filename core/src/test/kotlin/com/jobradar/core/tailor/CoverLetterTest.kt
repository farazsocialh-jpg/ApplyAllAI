package com.jobradar.core.tailor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverLetterTest {

    private val bullets = listOf(
        "Reduced checkout latency by 40% for 2M sessions",
        "Led a team of 6 engineers across billing",
    )
    private val target = TailorTarget(
        jobTitle = "Staff Backend Engineer",
        employer = "Northwind Labs",
        description = "Kotlin services on Kubernetes with PostgreSQL.",
        skills = listOf("kotlin", "postgresql"),
        personaTitles = listOf("Staff Backend Engineer"),
    )

    @Test
    fun `cover letter is role specific and fact diff gated`() {
        val letter = CoverLetterWriter.write(
            profileName = "A candidate",
            bullets = bullets,
            skills = listOf("kotlin", "postgresql"),
            target = target,
            tone = CoverTone.CONCISE,
        )
        assertTrue(letter.paragraphs.isNotEmpty())
        assertTrue(letter.paragraphs.first().text.contains("Staff Backend Engineer"))
        assertTrue(letter.paragraphs.first().text.contains("Northwind Labs"))
        assertTrue(letter.questions.joinToString(" | "), letter.questions.isEmpty())
    }

    @Test
    fun `detailed tone adds grounded achievements`() {
        val letter = CoverLetterWriter.write(
            profileName = "A candidate",
            bullets = bullets,
            skills = listOf("kotlin", "postgresql"),
            target = target,
            tone = CoverTone.DETAILED,
        )
        assertTrue(letter.paragraphs.size >= 3)
        assertTrue(letter.paragraphs.any { it.sourceBulletIndices.isNotEmpty() })
        assertTrue(letter.questions.joinToString(" | "), letter.questions.isEmpty())
    }

    @Test
    fun `the subject names the role`() {
        val letter = CoverLetterWriter.write("A candidate", bullets, listOf("kotlin"), target)
        assertTrue(letter.subject.contains("Staff Backend Engineer"))
        assertFalse(letter.subject.isBlank())
    }
}
