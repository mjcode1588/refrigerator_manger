package com.fridge.manager.domain.notification

import com.fridge.manager.core.notification.ExpiryNotificationLaunch
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 100 — 예약 지연 올림, 앱 시작 예약 확인, 로그아웃 상태 워커 종료, 워커 끝부분 다음 예약 판단.
 */
class Phase100PoliciesTest {

    private val nine = ScheduledAlertTime(9, 0)
    private val seven = ScheduledAlertTime(7, 30)

    private fun kstAt(h: Int, m: Int, s: Int = 0, nanos: Int = 0) =
        ZonedDateTime.of(2026, 12, 15, h, m, s, nanos, ZoneId.of("Asia/Seoul"))

    @Test
    fun `분 단위 올림`() {
        assertEquals(0L, Phase100Policies.ceilMinutes(Duration.ZERO))
        assertEquals(0L, Phase100Policies.ceilMinutes(Duration.ofSeconds(-5)))
        assertEquals(1L, Phase100Policies.ceilMinutes(Duration.ofNanos(1)))
        assertEquals(1L, Phase100Policies.ceilMinutes(Duration.ofSeconds(60)))
        assertEquals(2L, Phase100Policies.ceilMinutes(Duration.ofSeconds(61)))
        assertEquals(90L, Phase100Policies.ceilMinutes(Duration.ofMinutes(90)))
    }

    @Test
    fun `초가 남으면 예약 지연을 올려 설정 시각보다 일찍 실행되지 않음`() {
        // 07:29:30 → 09:00 까지 90분 30초 → 91분(내림이면 08:59:30 에 실행돼 같은 날 다시 실행됨)
        assertEquals(91L, ExpiryAlertSchedule.initialDelayMinutes(kstAt(7, 29, 30), 9, 0))
        // 08:59:59.5 → 0.5초 → 1분
        assertEquals(1L, ExpiryAlertSchedule.initialDelayMinutes(kstAt(8, 59, 59, 500_000_000), 9, 0))
        // 실행이 조금 늦어 09:00:00.2 에 끝나면 다음 날 09:00 이후(1440분)로
        assertEquals(24 * 60L, ExpiryAlertSchedule.initialDelayMinutes(kstAt(9, 0, 0, 200_000_000), 9, 0))
        // 딱 맞으면 그대로
        assertEquals(90L, ExpiryAlertSchedule.initialDelayMinutes(kstAt(7, 30), 9, 0))
    }

    @Test
    fun `지연이 지난 실행 시각은 항상 설정 시각 이후`() {
        for (second in listOf(0, 1, 29, 30, 59)) {
            val now = kstAt(8, 10, second, 123_000_000)
            val delay = ExpiryAlertSchedule.initialDelayMinutes(now, 9, 0)
            val fireAt = now.plusMinutes(delay)
            assertFalse("$second 초: $fireAt", fireAt.isBefore(kstAt(9, 0)))
            assertTrue(fireAt.isBefore(kstAt(9, 1)))
        }
    }

    @Test
    fun `앱 시작 때 로그인과 가구가 모두 있어야 예약 확인`() {
        assertTrue(Phase100Policies.shouldSyncScheduleOnLaunch(hasAccessToken = true, householdId = 1L))
        assertFalse(Phase100Policies.shouldSyncScheduleOnLaunch(hasAccessToken = true, householdId = null))
        assertFalse(Phase100Policies.shouldSyncScheduleOnLaunch(hasAccessToken = false, householdId = 1L))
        assertFalse(Phase100Policies.shouldSyncScheduleOnLaunch(hasAccessToken = false, householdId = null))
    }

    @Test
    fun `토큰이 없을 때만 워커가 예약을 취소하고 끝냄`() {
        assertTrue(Phase100Policies.shouldStopForLoggedOut(hasAccessToken = false))
        assertFalse(Phase100Policies.shouldStopForLoggedOut(hasAccessToken = true))
    }

    @Test
    fun `끝부분 설정을 읽으면 그 설정으로 다음 예약`() {
        assertEquals(
            seven,
            Phase100Policies.nextRunAfterWork(
                latest = AlertScheduleSetting(true, seven),
                firstRead = AlertScheduleSetting(true, nine),
                workStopped = false,
                defaultTime = nine,
            ),
        )
        // 그사이 알림을 껐으면 예약하지 않음
        assertNull(
            Phase100Policies.nextRunAfterWork(
                latest = AlertScheduleSetting(false, seven),
                firstRead = AlertScheduleSetting(true, nine),
                workStopped = false,
                defaultTime = nine,
            ),
        )
    }

    @Test
    fun `끝부분 설정을 읽지 못하면 처음 읽은 설정, 그마저 없으면 기본 시각`() {
        assertEquals(
            seven,
            Phase100Policies.nextRunAfterWork(
                latest = null,
                firstRead = AlertScheduleSetting(true, seven),
                workStopped = false,
                defaultTime = nine,
            ),
        )
        assertNull(
            Phase100Policies.nextRunAfterWork(
                latest = null,
                firstRead = AlertScheduleSetting(false, seven),
                workStopped = false,
                defaultTime = nine,
            ),
        )
        assertEquals(
            nine,
            Phase100Policies.nextRunAfterWork(latest = null, firstRead = null, workStopped = false, defaultTime = nine),
        )
    }

    @Test
    fun `작업이 취소됐으면 다음 예약 안 함`() {
        assertNull(
            Phase100Policies.nextRunAfterWork(
                latest = AlertScheduleSetting(true, nine),
                firstRead = AlertScheduleSetting(true, nine),
                workStopped = true,
                defaultTime = nine,
            ),
        )
        assertNull(Phase100Policies.nextRunAfterWork(null, null, workStopped = true, defaultTime = nine))
    }

    @Test
    fun `알림으로 열 때마다 요청 번호가 올라 열려 있는 화면에서도 다시 열림`() {
        assertEquals(1, ExpiryNotificationLaunch.nextOpenRequest(0, open = true))
        assertEquals(2, ExpiryNotificationLaunch.nextOpenRequest(1, open = true))
        assertEquals(2, ExpiryNotificationLaunch.nextOpenRequest(2, open = false))
        // Phase 188: 시각으로 만든 번호 — 앱이 다시 만들어져도 이전 실행의 번호(1, 2…)와 겹치지 않는다
        val now = 1_798_000_000_000L
        val first = ExpiryNotificationLaunch.nextOpenRequest(0, open = true, nowMs = now)
        assertTrue(first > 1_000)
        assertEquals(first + 1, ExpiryNotificationLaunch.nextOpenRequest(first, open = true, nowMs = now))
        assertEquals(first, ExpiryNotificationLaunch.nextOpenRequest(first, open = false, nowMs = now + 5))
        assertTrue(ExpiryNotificationLaunch.nextOpenRequest(first, open = true, nowMs = now + 60_000) != first)
        // 새 인텐트(onNewIntent)는 복원이 아니므로 알림 표시가 있으면 연다
        assertTrue(
            ExpiryNotificationLaunch.shouldOpenExpiring(
                hasOpenExpiringExtra = true,
                restoredFromSavedState = false,
                launchedFromHistory = false,
            ),
        )
    }
}
