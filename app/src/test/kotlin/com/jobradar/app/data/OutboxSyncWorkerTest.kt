package com.jobradar.app.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboxSyncWorkerTest {

    private class FakeOutboxDao(private val events: List<OutboxEventEntity>) : OutboxDao {
        val synced = linkedMapOf<String, Long>()

        override suspend fun insert(event: OutboxEventEntity) = Unit

        override suspend fun all(): List<OutboxEventEntity> = events

        override suspend fun countPending(): Int = events.count { it.eventId !in synced }

        override suspend fun pending(): List<OutboxEventEntity> = events.filter { it.eventId !in synced }

        override suspend fun markSynced(syncedAt: Long) {
            pending().forEach { event -> synced[event.eventId] = syncedAt }
        }

        override suspend fun markSynced(eventId: String, syncedAt: Long) {
            if (events.any { it.eventId == eventId }) synced[eventId] = syncedAt
        }

        override suspend fun clear() = Unit
    }

    private fun event(id: String, type: String = OutboxTypes.SAVE, reason: String? = null) = OutboxEventEntity(
        eventId = id,
        type = type,
        jobId = "job-$id",
        reason = reason,
        createdAt = 1_700_000_000_000,
    )

    @Test
    fun `401 retries only after a successful silent refresh`() {
        assertEquals(OutboxSyncDecision.STOP, outboxSyncDecision(401, refreshed = false))
        assertEquals(OutboxSyncDecision.RETRY, outboxSyncDecision(401, refreshed = true))
    }

    @Test
    fun `409 keeps events queued without retrying the same payload`() {
        assertEquals(OutboxSyncDecision.STOP, outboxSyncDecision(409))
    }

    @Test
    fun `server errors retry and client errors stop`() {
        assertEquals(OutboxSyncDecision.RETRY, outboxSyncDecision(503))
        assertEquals(OutboxSyncDecision.STOP, outboxSyncDecision(422))
        assertEquals(OutboxSyncDecision.CONTINUE, outboxSyncDecision(200))
    }

    @Test
    fun `replay payload carries every pending event`() {
        val payload = replayPayload(listOf(event("e1", OutboxTypes.DISMISS, "spam"), event("e2")))
        val expected = "{\"events\":[" +
            "{\"event_id\":\"e1\",\"type\":\"dismiss\",\"job_id\":\"job-e1\",\"reason\":\"spam\"," +
            "\"created_at\":1700000000000}," +
            "{\"event_id\":\"e2\",\"type\":\"save\",\"job_id\":\"job-e2\",\"created_at\":1700000000000}]}"
        assertEquals(expected, payload)
    }

    @Test
    fun `acked ids are parsed from the replay response`() {
        assertEquals(setOf("e1", "e3"), parseAckedIds("""{"acked_ids":["e1","e3"]}"""))
    }

    @Test
    fun `duplicate acked ids collapse into one`() {
        assertEquals(setOf("e1"), parseAckedIds("""{"acked_ids":["e1","e1"]}"""))
    }

    @Test
    fun `blank acked ids are ignored`() {
        assertEquals(setOf("e1"), parseAckedIds("""{"acked_ids":["e1","  ",""]}"""))
    }

    @Test
    fun `response without acked ids is unreadable`() {
        assertNull(parseAckedIds("""{"detail":"no events"}"""))
        assertNull(parseAckedIds("<html>bad gateway</html>"))
        assertNull(parseAckedIds("""{"acked_ids":"e1"}"""))
    }

    @Test
    fun `only acked events are marked synced`() = runBlocking {
        val dao = FakeOutboxDao(listOf(event("e1"), event("e2"), event("e3")))
        val outbox = OutboxRepository(dao)

        assertTrue(applyAck(outbox, """{"acked_ids":["e1","e3"]}"""))

        assertEquals(setOf("e1", "e3"), dao.synced.keys)
        assertEquals(listOf("e2"), dao.pending().map { it.eventId })
    }

    @Test
    fun `unreadable ack marks nothing and asks for a retry`() = runBlocking {
        val dao = FakeOutboxDao(listOf(event("e1"), event("e2")))
        val outbox = OutboxRepository(dao)

        assertFalse(applyAck(outbox, """{"detail":"rate limited"}"""))

        assertTrue(dao.synced.isEmpty())
        assertEquals(listOf("e1", "e2"), dao.pending().map { it.eventId })
    }

    @Test
    fun `empty ack marks nothing but is still a success`() = runBlocking {
        val dao = FakeOutboxDao(listOf(event("e1")))
        val outbox = OutboxRepository(dao)

        assertTrue(applyAck(outbox, """{"acked_ids":[]}"""))

        assertTrue(dao.synced.isEmpty())
        assertEquals(listOf("e1"), dao.pending().map { it.eventId })
    }
}
