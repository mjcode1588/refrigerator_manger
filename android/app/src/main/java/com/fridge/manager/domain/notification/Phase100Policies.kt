package com.fridge.manager.domain.notification

import java.time.Duration

/** Phase 100: 워커가 읽은 알림 설정 중 다음 예약에 필요한 값만 (순수 함수 입력). */
data class AlertScheduleSetting(val enabled: Boolean, val time: ScheduledAlertTime)

/**
 * Phase 100 — 유통기한 알림 예약 복구·로그아웃 정리 판단 (순수 함수).
 *
 * - 예약 지연은 분 단위로 **올림**해 설정 시각보다 일찍 실행되지 않게 한다(내림이면 최대 1분 일찍 돌고
 *   같은 날 한 번 더 실행됨).
 * - 앱 시작 때 로그인·가구가 있으면 예약을 다시 맞춘다(같은 시각·대기 중 작업이면 `KEEP` 이라 멱등).
 * - 워커는 토큰이 없으면(로그아웃·세션 만료) 동기화 없이 예약을 취소하고 끝낸다. 토큰 읽기 일시 오류는
 *   로그인 상태로 본다(Phase 89 `TokenStorage.hasAccessToken`).
 * - 워커 끝부분에서 설정을 다시 읽지 못해도 다음 예약은 이어 간다(앞서 읽은 설정 → 기본 시각 순으로 대체).
 */
object Phase100Policies {

    /** [duration]을 분 단위로 올림한다(0 이하는 0). */
    fun ceilMinutes(duration: Duration): Long {
        if (duration.isNegative || duration.isZero) return 0
        val whole = duration.toMinutes()
        return if (duration.minusMinutes(whole).isZero) whole else whole + 1
    }

    /** 앱 시작 때 알림 예약을 다시 맞출지: 로그인 상태이고 가구가 골라져 있을 때만. */
    fun shouldSyncScheduleOnLaunch(hasAccessToken: Boolean, householdId: Long?): Boolean =
        hasAccessToken && householdId != null

    /** 워커가 동기화·알림 없이 예약을 취소하고 끝낼지: 저장된 토큰이 없을 때. */
    fun shouldStopForLoggedOut(hasAccessToken: Boolean): Boolean = !hasAccessToken

    /**
     * 워커가 실행을 마친 뒤 다음 날 예약할 시각. 예약하지 않으면 `null`.
     *
     * @param latest 끝부분에서 다시 읽은 설정(읽지 못했으면 `null`)
     * @param firstRead 시작할 때 읽은 설정(읽지 못했으면 `null`)
     * @param workStopped 로그아웃·설정 변경으로 작업이 취소됐는지(`isStopped`)
     * @param defaultTime 설정을 하나도 읽지 못했을 때 쓸 기본 알림 시각
     */
    fun nextRunAfterWork(
        latest: AlertScheduleSetting?,
        firstRead: AlertScheduleSetting?,
        workStopped: Boolean,
        defaultTime: ScheduledAlertTime,
    ): ScheduledAlertTime? {
        if (workStopped) return null
        val source = latest ?: firstRead
        return when {
            source == null -> defaultTime
            ExpiryAlertSchedule.shouldScheduleNextRun(alertsEnabled = source.enabled, workStopped = false) -> source.time
            else -> null
        }
    }
}
