package com.jobradar.core.cvlab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FixQueueTest {

    private fun inputs(
        bullets: List<String>,
        demand: List<String> = listOf("kotlin", "postgresql"),
        skills: List<String> = listOf("kotlin", "postgresql"),
    ) = FixQueueInputs(
        bullets = bullets,
        demandSkills = demand,
        profileSkills = skills,
    )

    private val bullets = listOf(
        "Led a team of 6 engineers to rebuild the billing platform",
        "Responsible for weekly reporting",
        "Shipped the data migration",
    )

    @Test
    fun `one actionable issue per bullet`() {
        val queue = FixQueue.build(inputs(bullets))
        assertEquals(1, queue.count { it.bulletIndex == 1 })
        val weak = queue.single { it.bulletIndex == 1 }
        assertEquals(FixKind.WEAK_BULLET, weak.kind)
    }

    @Test
    fun `rewrite waits for the micro answer`() {
        val queue = FixQueue.build(inputs(bullets))
        val missing = queue.single { it.bulletIndex == 2 }
        assertEquals(FixKind.MISSING_METRIC_OR_SCALE, missing.kind)
        assertNull(FixQueue.propose(missing, null).text)
        assertTrue(FixQueue.propose(missing, "  ").needsAnswer)

        val proposal = FixQueue.propose(
            missing,
            "cut manual reporting from 6 hours to 40 minutes a week",
        )
        assertEquals(
            "Shipped the data migration — cut manual reporting from 6 hours to 40 minutes a week",
            proposal.text,
        )
        assertFalse(proposal.needsAnswer)
    }

    @Test
    fun `skill gap never auto inserts an in demand skill`() {
        val queue = FixQueue.build(
            inputs(bullets = emptyList(), demand = listOf("kafka"), skills = listOf("kotlin")),
        )
        val issue = queue.single { it.kind == FixKind.UNVERIFIED_SKILL_GAP }
        assertEquals("kafka", issue.bullet)

        val pending = FixQueue.propose(issue, "yes, strong")
        assertTrue(pending.requiresSkillConfirmation)
        assertNull(pending.skillToAdd)
        assertNull(pending.text)
    }

    @Test
    fun `skill integrity needs proficiency and role evidence`() {
        val issue = FixQueue.build(
            inputs(bullets = emptyList(), demand = listOf("kafka"), skills = listOf("kotlin")),
        ).single { it.kind == FixKind.UNVERIFIED_SKILL_GAP }

        assertNull(
            FixQueue.propose(
                issue,
                answer = null,
                confirmation = SkillConfirmation("kafka", SkillProficiency.AWARE, "Kafka work at Acme"),
            ).skillToAdd,
        )
        assertNull(
            FixQueue.propose(
                issue,
                answer = null,
                confirmation = SkillConfirmation("kafka", SkillProficiency.STRONG, "Some work at Acme"),
            ).skillToAdd,
        )

        val confirmed = FixQueue.propose(
            issue,
            answer = null,
            confirmation = SkillConfirmation("kafka", SkillProficiency.STRONG, "Led Kafka migration at Acme"),
        )
        assertEquals("kafka", confirmed.skillToAdd)
        assertFalse(confirmed.requiresSkillConfirmation)
        assertNotNull(confirmed.text)
    }

    @Test
    fun `date inconsistencies do not create a chronology penalty`() {
        val queue = FixQueue.build(inputs(bullets).copy(inconsistentDates = 2))
        assertEquals(0, queue.count { it.kind == FixKind.CHRONOLOGY_GAP })
        // Every flagged bullet still gets exactly one actionable issue.
        assertTrue(queue.groupingBy { it.bulletIndex }.eachCount().values.all { it == 1 })
    }

    @Test
    fun `layout issues are still raised once`() {
        val queue = FixQueue.build(
            inputs(bullets).copy(inconsistentDates = 2, scannedPdf = true),
        )
        assertEquals(1, queue.count { it.kind == FixKind.LAYOUT_RISK })
        assertEquals(0, queue.count { it.kind == FixKind.CHRONOLOGY_GAP })
    }

    @Test
    fun `experience gaps stay informational context and add no fix card`() {
        val first = com.jobradar.core.audit.ExperienceMath.parseInterval("2018-01", "2019-01")
        val second = com.jobradar.core.audit.ExperienceMath.parseInterval("2020-06", "2021-06")
        assertNotNull(first)
        assertNotNull(second)
        val gaps = com.jobradar.core.audit.ExperienceMath.gaps(listOf(first!!, second!!))
        assertEquals(1, gaps.size)
        assertEquals(16, gaps.single().months)

        val queue = FixQueue.build(inputs(bullets).copy(inconsistentDates = gaps.size))
        assertTrue(queue.none { it.kind == FixKind.CHRONOLOGY_GAP })
        assertTrue(queue.none { it.title.contains("gap", ignoreCase = true) })
    }
}
