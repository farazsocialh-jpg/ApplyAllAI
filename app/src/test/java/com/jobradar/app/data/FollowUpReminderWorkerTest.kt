package com.jobradar.app.data

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Pure helpers of the daily follow-up reminder worker. */
@RunWith(RobolectricTestRunner::class)
class FollowUpReminderWorkerTest {

    @Test
    fun `end of today uses the user zone`() {
        val now = Instant.parse("2026-12-22T23:30:00Z")
        // 23:30 UTC is already 23 Dec in Tokyo (UTC+9).
        val zone = "Asia/Tokyo"
        val end = FollowUpReminderWorker.endOfTodayMillis(zone, now)
        val expected = LocalDate.of(2026, 12, 23)
            .atTime(23, 59, 59, 999_999_999)
            .atZone(ZoneId.of(zone))
            .toInstant()
            .toEpochMilli()
        assertEquals(expected, end)
    }

    @Test
    fun `unknown zone falls back to the device zone`() {
        val now = Instant.parse("2026-12-22T12:00:00Z")
        val end = FollowUpReminderWorker.endOfTodayMillis("Not/AZone", now)
        val expected = LocalDate.ofInstant(now, ZoneId.systemDefault())
            .atTime(23, 59, 59, 999_999_999)
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        assertEquals(expected, end)
    }

    @Test
    fun `prep deep link carries the entry id`() {
        assertEquals("applyallai://prep/entry-42", FollowUpReminderWorker.prepUri("entry-42").toString())
    }
}
