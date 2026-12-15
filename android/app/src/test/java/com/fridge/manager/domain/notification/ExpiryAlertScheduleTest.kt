package com.fridge.manager.domain.notification

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

/** Phase 52: 알림 예약 지연 계산·예약 정책·알림 대상 필터 (`03-expiry-notification.md` 2.2절). */
class ExpiryAlertScheduleTest {

    private val kst = ZoneId.of("Asia/Seoul")

    private fun kstAt(hour: Int, minute: Int, second: Int = 0): ZonedDateTime =
        ZonedDateTime.of(2026, 12, 14, hour, minute, second, 0, kst)

    @Test
    fun `알림 시각 전이면 오늘 그 시각까지 남은 분`() {
        assertEquals(90L, ExpiryAlertSchedule.initialDelayMinutes(kstAt(7, 30), 9, 0))
    }

    @Test
    fun `알림 시각이 지났으면 다음 날 그 시각까지`() {
        // 10:00 → 다음 날 09:00 = 23시간
        assertEquals(23 * 60L, ExpiryAlertSchedule.initialDelayMinutes(kstAt(10, 0), 9, 0))
    }

    @Test
    fun `정확히 알림 시각이면 하루 뒤로 예약`() {
        assertEquals(24 * 60L, ExpiryAlertSchedule.initialDelayMinutes(kstAt(9, 0), 9, 0))
    }

    @Test
    fun `1분 미만 남아도 최소 1분`() {
        assertEquals(1L, ExpiryAlertSchedule.initialDelayMinutes(kstAt(8, 59, 30), 9, 0))
    }

    @Test
    fun `기기 시간대와 무관하게 KST 기준으로 계산`() {
        // UTC 2026-12-14 00:00 = KST 09:00 → KST 18:00까지 9시간
        val utcMidnight = ZonedDateTime.of(2026, 12, 14, 0, 0, 0, 0, ZoneId.of("UTC"))
        assertEquals(9 * 60L, ExpiryAlertSchedule.initialDelayMinutes(utcMidnight, 18, 0))
        // 뉴욕 기기에서도 같은 순간이면 같은 결과
        assertEquals(
            9 * 60L,
            ExpiryAlertSchedule.initialDelayMinutes(utcMidnight.withZoneSameInstant(ZoneId.of("America/New_York")), 18, 0),
        )
    }

    @Test
    fun `예약 시각이 같고 작업이 있으면 유지`() {
        assertEquals(
            ScheduleAction.KEEP,
            ExpiryAlertSchedule.decide(ScheduledAlertTime(9, 0), ScheduledAlertTime(9, 0), workActive = true),
        )
    }

    @Test
    fun `예약 시각이 바뀌면 다시 예약`() {
        assertEquals(
            ScheduleAction.REENQUEUE,
            ExpiryAlertSchedule.decide(ScheduledAlertTime(18, 0), ScheduledAlertTime(9, 0), workActive = true),
        )
    }

    @Test
    fun `저장된 예약 시각이 없으면 다시 예약 (이전 버전에서 올라온 경우)`() {
        assertEquals(
            ScheduleAction.REENQUEUE,
            ExpiryAlertSchedule.decide(ScheduledAlertTime(9, 0), null, workActive = true),
        )
    }

    @Test
    fun `작업이 없으면 시각이 같아도 다시 예약`() {
        assertEquals(
            ScheduleAction.REENQUEUE,
            ExpiryAlertSchedule.decide(ScheduledAlertTime(9, 0), ScheduledAlertTime(9, 0), workActive = false),
        )
    }

    private data class Item(val name: String, val expiry: String?)

    private val today = LocalDate.of(2026, 12, 14)
    private val items = listOf(
        Item("지난것", "2026-12-12"),
        Item("오늘", "2026-12-14"),
        Item("내일", "2026-12-15"),
        Item("3일뒤", "2026-12-17"),
        Item("4일뒤", "2026-12-18"),
        Item("기한없음", null),
    )

    @Test
    fun `알림 대상 - 만료 포함이면 지난 품목과 오늘·임박 품목`() {
        val result = ExpiryAlertFilter.select(items, { it.expiry }, alertDays = 3, includeExpired = true, today = today)
        assertEquals(listOf("지난것" to -2, "오늘" to 0, "내일" to 1, "3일뒤" to 3), result.map { it.item.name to it.dDay })
    }

    @Test
    fun `알림 대상 - 만료 제외면 지난 품목은 빠진다`() {
        val result = ExpiryAlertFilter.select(items, { it.expiry }, alertDays = 3, includeExpired = false, today = today)
        assertEquals(listOf("오늘", "내일", "3일뒤"), result.map { it.item.name })
    }

    @Test
    fun `알림 대상 - 기준일 1일이면 내일까지만`() {
        val result = ExpiryAlertFilter.select(items, { it.expiry }, alertDays = 1, includeExpired = false, today = today)
        assertEquals(listOf("오늘", "내일"), result.map { it.item.name })
    }

    // Phase 75: 워커가 끝날 때마다 다음 KST 알림 시각을 다시 계산하므로 늦게 실행돼도 다음 날은 제시각
    @Test
    fun `알림이 늦게 실행돼도 다음 예약은 다음 날 제시각까지`() {
        // 09:40에 실행(40분 지연) → 다음 날 09:00 = 23시간 20분 (24시간 주기면 다음 날 09:40 이후)
        assertEquals(23 * 60L + 20, ExpiryAlertSchedule.initialDelayMinutes(kstAt(9, 40), 9, 0))
        // 새벽에 미뤄졌다 실행돼도 같은 날 09:00 → 다음 날 09:00로 이어짐
        assertEquals(24 * 60L - 30, ExpiryAlertSchedule.initialDelayMinutes(kstAt(9, 30), 9, 0))
    }

    @Test
    fun `실행을 마치면 알림이 켜져 있고 작업이 취소되지 않았을 때만 다음 날 예약`() {
        assertEquals(true, ExpiryAlertSchedule.shouldScheduleNextRun(alertsEnabled = true, workStopped = false))
        assertEquals(false, ExpiryAlertSchedule.shouldScheduleNextRun(alertsEnabled = false, workStopped = false))
        assertEquals(false, ExpiryAlertSchedule.shouldScheduleNextRun(alertsEnabled = true, workStopped = true))
    }
}
