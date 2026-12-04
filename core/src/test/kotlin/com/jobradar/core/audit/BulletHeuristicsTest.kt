package com.jobradar.core.audit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BulletHeuristicsTest {

    @Test
    fun `numbers quantify a bullet`() {
        assertTrue(BulletHeuristics.isQuantified("Reduced churn by 12% in two quarters"))
    }

    @Test
    fun `scope is recognised without a metric`() {
        assertTrue(BulletHeuristics.mentionsScopeOrStakeholders("Mentored 4 engineers across the team"))
        assertFalse(BulletHeuristics.mentionsScopeOrStakeholders("Migrated the billing service"))
    }

    @Test
    fun `passive voice is detected`() {
        assertTrue(BulletHeuristics.isPassiveVoice("The migration was delivered by the vendor team"))
        assertFalse(BulletHeuristics.isPassiveVoice("Led the migration"))
    }

    @Test
    fun `cliche matching ignores case`() {
        assertEquals(listOf("responsible for"), BulletHeuristics.clicheMatches("Responsible for weekly reporting"))
    }

    @Test
    fun `action verbs are required to open a bullet`() {
        assertTrue(BulletHeuristics.startsWithActionVerb("Shipped the onboarding redesign"))
        assertFalse(BulletHeuristics.startsWithActionVerb("The onboarding redesign"))
    }

    @Test
    fun `bullets over 35 words are flagged`() {
        val long = (1..36).joinToString(" ") { "word$it" }
        assertTrue(BulletHeuristics.isOverlong(long))
        assertFalse(BulletHeuristics.isOverlong("Cut checkout latency by 40%"))
        assertEquals(36, BulletHeuristics.wordCount(long))
    }
}
