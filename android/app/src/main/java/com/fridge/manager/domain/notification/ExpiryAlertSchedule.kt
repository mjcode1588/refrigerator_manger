package com.fridge.manager.domain.notification

import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** 하루 1회 알림을 예약한 시각(시·분). Phase 52: 예약할 때마다 저장해 다음 예약과 비교한다. */
data class ScheduledAlertTime(val hour: Int, val minute: Int)

/** 예약 요청을 받았을 때 할 일. */
enum class ScheduleAction {
    /** 기존 예약을 지우고 새 초기 지연으로 다시 예약 (`REPLACE`). */
    REENQUEUE,

    /** 기존 예약 유지 (`KEEP`). */
    KEEP,
}

/**
 * Phase 52 — 유통기한 알림 예약 계산 (순수 함수).
 *
 * 앱 시작·새로고침 때는 알림 시각이 바뀌었거나 대기 중인 작업이 없을 때만 새 지연으로 다시 넣고 그 외에는 그대로 둔다.
 * Phase 75: 작업은 한 번 실행 작업이며, 워커가 끝날 때마다 [initialDelayMinutes]로 다음 KST 알림 시각을 다시 계산한다.
 */
object ExpiryAlertSchedule {

    /**
     * `now` 기준으로 다음 `hour:minute`(KST)까지 남은 분. 최소 1분.
     * Phase 100: 초 단위 나머지는 올림해 설정 시각보다 일찍 실행되지 않게 한다.
     */
    fun initialDelayMinutes(
        now: ZonedDateTime,
        hour: Int,
        minute: Int,
        zone: ZoneId = CalculateDDayUseCase.KST_ZONE,
    ): Long {
        val local = now.withZoneSameInstant(zone)
        var nextRun = local.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        if (!nextRun.isAfter(local)) {
            nextRun = nextRun.plusDays(1)
        }
        return Phase100Policies.ceilMinutes(Duration.between(local, nextRun)).coerceAtLeast(1)
    }

    /**
     * @param requested 지금 설정된 알림 시각
     * @param stored 마지막으로 예약할 때 저장한 시각 (없으면 null)
     * @param workActive 같은 이름의 예약 작업이 대기·실행 중인지
     */
    fun decide(
        requested: ScheduledAlertTime,
        stored: ScheduledAlertTime?,
        workActive: Boolean,
    ): ScheduleAction =
        if (workActive && stored == requested) ScheduleAction.KEEP else ScheduleAction.REENQUEUE

    /**
     * Phase 75 — 워커가 실행을 마친 뒤 다음 날 알림을 다시 예약할지.
     * 알림을 껐거나(설정 저장 시 예약 취소), 로그아웃·설정 변경으로 작업이 취소(`isStopped`)됐으면 다시 넣지 않는다.
     */
    fun shouldScheduleNextRun(alertsEnabled: Boolean, workStopped: Boolean): Boolean =
        alertsEnabled && !workStopped
}

/** 알림 대상으로 고른 품목과 그 D-day. */
data class ExpiryAlertCandidate<T>(val item: T, val dDay: Int)

/**
 * Phase 52 — `ExpiryCheckWorker`의 알림 대상 필터 (순수 함수).
 * 오늘 만료·임박(`1..alertDays`)은 항상, 이미 지난 품목은 `includeExpired`일 때만 포함한다.
 */
object ExpiryAlertFilter {
    private val calculateDDay = CalculateDDayUseCase()

    fun <T> select(
        items: List<T>,
        expiryDate: (T) -> String?,
        alertDays: Int,
        includeExpired: Boolean,
        today: LocalDate,
    ): List<ExpiryAlertCandidate<T>> = items.mapNotNull { item ->
        val (dDay, state) = calculateDDay(expiryDate(item), alertDays, today)
        val include = when (state) {
            ExpiryState.EXPIRED -> includeExpired
            ExpiryState.TODAY, ExpiryState.EXPIRING_SOON -> true
            else -> false
        }
        if (include && dDay != null) ExpiryAlertCandidate(item, dDay) else null
    }
}
