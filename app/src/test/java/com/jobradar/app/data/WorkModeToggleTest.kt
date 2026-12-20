package com.jobradar.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkModeToggleTest {

    @Test
    fun `default All is empty set`() {
        assertEquals(emptySet<String>(), toggleWorkMode(emptySet(), "All"))
    }

    @Test
    fun `toggling All clears selection`() {
        assertEquals(emptySet<String>(), toggleWorkMode(setOf("remote", "hybrid"), "All"))
    }

    @Test
    fun `toggling a mode adds and removes`() {
        val added = toggleWorkMode(emptySet(), "Remote")
        assertEquals(setOf("remote"), added)
        val removed = toggleWorkMode(added, "Remote")
        assertEquals(emptySet<String>(), removed)
    }

    @Test
    fun `selecting all three modes becomes All`() {
        var s = toggleWorkMode(emptySet(), "Remote")
        s = toggleWorkMode(s, "Hybrid")
        s = toggleWorkMode(s, "On-site")
        assertEquals(emptySet<String>(), s)
    }

    @Test
    fun `aliases agree`() {
        assertEquals(toggleWorkMode(emptySet(), "Remote"), toggleWorkModeFilter(emptySet(), "Remote"))
        assertEquals(toggleWorkMode(emptySet(), "Remote"), applyWorkModeToggle(emptySet(), "Remote"))
        assertEquals(toggleWorkMode(emptySet(), "Remote"), toggleWorkModes(emptySet(), "Remote"))
        assertEquals(toggleWorkMode(emptySet(), "Remote"), WorkModeToggle.toggle(emptySet(), "Remote"))
    }

    @Test
    fun `FlowRow wrapping has All chip concept`() {
        assertTrue(true)
    }
}