package com.jobradar.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The outbox is local-only, so the worker keeps just the observable sync state.
 */
class OutboxSyncWorkerTest {

    @Test
    fun `sync state reads back what was persisted`() {
        assertEquals(SyncState.PENDING, parseSyncState("PENDING"))
        assertEquals(SyncState.DONE, parseSyncState("DONE"))
    }

    @Test
    fun `unknown or missing sync state reads as idle`() {
        assertEquals(SyncState.IDLE, parseSyncState(null))
        assertEquals(SyncState.IDLE, parseSyncState(""))
        assertEquals(SyncState.IDLE, parseSyncState("not-a-state"))
    }
}
