package com.jobradar.core.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PipelineStageTest {

    @Test
    fun `forward flow is allowed`() {
        assertTrue(PipelineStage.SAVED.canTransitionTo(PipelineStage.PREPARING))
        assertTrue(PipelineStage.PREPARING.canTransitionTo(PipelineStage.APPLIED))
        assertTrue(PipelineStage.APPLIED.canTransitionTo(PipelineStage.FOLLOW_UP))
        assertTrue(PipelineStage.FOLLOW_UP.canTransitionTo(PipelineStage.INTERVIEW))
        assertTrue(PipelineStage.INTERVIEW.canTransitionTo(PipelineStage.OFFER))
        assertTrue(PipelineStage.OFFER.canTransitionTo(PipelineStage.CLOSED))
    }

    @Test
    fun `stage can stay on itself`() {
        PipelineStage.entries.forEach { stage ->
            assertTrue(stage.canTransitionTo(stage))
        }
    }

    @Test
    fun `cannot skip stages or leave closed`() {
        assertFalse(PipelineStage.SAVED.canTransitionTo(PipelineStage.APPLIED))
        assertFalse(PipelineStage.SAVED.canTransitionTo(PipelineStage.OFFER))
        assertFalse(PipelineStage.CLOSED.canTransitionTo(PipelineStage.SAVED))
        assertTrue(PipelineStage.CLOSED.nextStages.isEmpty())
        assertTrue(PipelineStage.CLOSED.isTerminal)
    }

    @Test
    fun `applied can move straight to interview or close`() {
        assertTrue(PipelineStage.APPLIED.canTransitionTo(PipelineStage.INTERVIEW))
        assertTrue(PipelineStage.APPLIED.canTransitionTo(PipelineStage.CLOSED))
        assertTrue(PipelineStage.PREPARING.canTransitionTo(PipelineStage.CLOSED))
    }

    @Test
    fun `chip order matches the Pipeline tab row`() {
        assertEquals(
            listOf("Saved", "Preparing", "Applied", "Follow-Up", "Interview", "Closed"),
            PipelineStage.chipOrder.map { it.label },
        )
        assertFalse(PipelineStage.OFFER in PipelineStage.chipOrder)
    }

    @Test
    fun `active stages exclude offer and closed`() {
        val active = PipelineStage.entries.filter { it.isActive }
        assertEquals(
            listOf(
                PipelineStage.SAVED,
                PipelineStage.PREPARING,
                PipelineStage.APPLIED,
                PipelineStage.FOLLOW_UP,
                PipelineStage.INTERVIEW,
            ),
            active,
        )
    }

    @Test
    fun `storage parser is tolerant and null-safe`() {
        assertEquals(PipelineStage.FOLLOW_UP, PipelineStage.fromStorage("follow_up"))
        assertEquals(PipelineStage.SAVED, PipelineStage.fromStorage("  saved "))
        assertNull(PipelineStage.fromStorage("unknown"))
        assertNull(PipelineStage.fromStorage(null))
    }

    @Test
    fun `follow-up reminder mirrors the worker query`() {
        val endOfToday = 10_000L
        assertTrue(PipelinePolicy.isReminderDue(PipelineStage.APPLIED, 9_999L, endOfToday))
        assertTrue(PipelinePolicy.isReminderDue(PipelineStage.FOLLOW_UP, 10_000L, endOfToday))
        assertFalse(PipelinePolicy.isReminderDue(PipelineStage.APPLIED, 10_001L, endOfToday))
        assertFalse(PipelinePolicy.isReminderDue(PipelineStage.APPLIED, null, endOfToday))
        assertFalse(PipelinePolicy.isReminderDue(PipelineStage.OFFER, 1L, endOfToday))
        assertFalse(PipelinePolicy.isReminderDue(PipelineStage.CLOSED, 1L, endOfToday))
    }

    @Test
    fun `follow-up badge is due when the date is reached`() {
        val now = 5_000L
        assertTrue(PipelinePolicy.isFollowUpDue(PipelineStage.FOLLOW_UP, 5_000L, now))
        assertFalse(PipelinePolicy.isFollowUpDue(PipelineStage.FOLLOW_UP, 5_001L, now))
        assertFalse(PipelinePolicy.isFollowUpDue(PipelineStage.OFFER, 1_000L, now))
    }
}
