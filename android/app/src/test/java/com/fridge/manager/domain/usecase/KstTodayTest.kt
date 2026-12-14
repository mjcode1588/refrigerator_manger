package com.fridge.manager.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** Phase 53: 앱을 켜 둔 채 자정(KST)을 넘긴 뒤 화면에 돌아오면 D-day 기준 날짜가 바뀐다. */
class KstTodayTest {

    private class MutableClock(var instant: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = Clock.fixed(instant, zone)
        override fun instant(): Instant = instant
    }

    @Test
    fun usesKstDate_notUtcOrDeviceZone() {
        // UTC 12-14 16:00 = KST 12-15 01:00
        val today = KstToday(MutableClock(Instant.parse("2026-12-14T16:00:00Z")))
        assertEquals(LocalDate.of(2026, 12, 15), today.today.value)
    }

    @Test
    fun refresh_afterKstMidnight_emitsNewDate() {
        val clock = MutableClock(Instant.parse("2026-12-14T14:59:00Z")) // KST 23:59
        val today = KstToday(clock)
        assertEquals(LocalDate.of(2026, 12, 14), today.today.value)

        clock.instant = Instant.parse("2026-12-14T15:01:00Z") // KST 다음 날 00:01
        // refresh 전에는 그대로
        assertEquals(LocalDate.of(2026, 12, 14), today.today.value)
        today.refresh()
        assertEquals(LocalDate.of(2026, 12, 15), today.today.value)
    }

    @Test
    fun refresh_sameDay_keepsSameValue() {
        val clock = MutableClock(Instant.parse("2026-12-14T01:00:00Z"))
        val today = KstToday(clock)
        val before = today.today.value
        clock.instant = Instant.parse("2026-12-14T10:00:00Z")
        today.refresh()
        assertEquals(before, today.today.value)
    }
}
