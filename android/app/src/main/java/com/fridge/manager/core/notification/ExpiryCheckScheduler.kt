package com.fridge.manager.core.notification

import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.fridge.manager.domain.notification.ExpiryAlertSchedule
import com.fridge.manager.domain.notification.ScheduleAction
import com.fridge.manager.domain.notification.ScheduledAlertTime
import java.time.Clock
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

/** 마지막으로 예약한 알림 시각 저장소 (`NotificationPreferences`가 구현). */
interface ScheduledAlertTimeStore {
    suspend fun getScheduledAlertTime(): ScheduledAlertTime?
    suspend fun setScheduledAlertTime(time: ScheduledAlertTime)
    suspend fun clearScheduledAlertTime()
}

/**
 * Phase 52·75 — 일일 유통기한 검사 예약.
 *
 * Phase 75: 24시간 주기 작업은 실제 실행 시각부터 다음 주기를 세어 절전 지연이 쌓이면 알림이 점점 늦어지므로,
 * 한 번 실행 작업(`OneTimeWorkRequest`)으로 다음 KST 알림 시각까지 지연을 걸고 워커가 실행을 마칠 때마다
 * [scheduleNextRun]으로 다음 날 알림 시각을 다시 계산해 예약한다.
 *
 * 앱 시작·새로고침의 [schedule]은 알림 시각이 저장된 예약 시각과 다르거나 대기 중인 작업이 없을 때만 `REPLACE`로
 * 다시 넣고, 같으면 `KEEP`으로 그대로 둔다. 이전 버전의 주기 작업([ExpiryCheckWorker.LEGACY_PERIODIC_WORK_NAME])은
 * 예약·취소할 때마다 지운다.
 */
class ExpiryCheckScheduler(
    private val workManager: WorkManager,
    private val store: ScheduledAlertTimeStore,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun schedule(hour: Int, minute: Int): ScheduleAction {
        cancelLegacyPeriodicWork()
        val requested = ScheduledAlertTime(hour, minute)
        val workActive = workManager.getWorkInfosForUniqueWorkFlow(ExpiryCheckWorker.WORK_NAME)
            .first()
            .any { !it.state.isFinished }
        val action = ExpiryAlertSchedule.decide(requested, store.getScheduledAlertTime(), workActive)
        val policy = when (action) {
            ScheduleAction.REENQUEUE -> ExistingWorkPolicy.REPLACE
            ScheduleAction.KEEP -> ExistingWorkPolicy.KEEP
        }
        workManager.enqueueUniqueWork(ExpiryCheckWorker.WORK_NAME, policy, buildRequest(hour, minute))
        if (action == ScheduleAction.REENQUEUE) {
            store.setScheduledAlertTime(requested)
        }
        return action
    }

    /**
     * 워커가 실행을 마칠 때 다음 알림 시각을 지금 시각 기준으로 다시 계산해 예약한다.
     * 실행 중인 자기 자신을 취소하지 않도록 `APPEND_OR_REPLACE`로 뒤에 붙인다(지금 작업이 끝나면 대기 시작).
     */
    suspend fun scheduleNextRun(hour: Int, minute: Int) {
        workManager.enqueueUniqueWork(
            ExpiryCheckWorker.WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            buildRequest(hour, minute),
        )
        store.setScheduledAlertTime(ScheduledAlertTime(hour, minute))
        // 이전 주기 작업으로 실행 중인 경우 자기 자신이 취소되므로 새 작업을 넣은 뒤 마지막에 지운다
        cancelLegacyPeriodicWork()
    }

    suspend fun cancel() {
        cancelLegacyPeriodicWork()
        workManager.cancelUniqueWork(ExpiryCheckWorker.WORK_NAME)
        store.clearScheduledAlertTime()
    }

    private fun buildRequest(hour: Int, minute: Int) =
        OneTimeWorkRequestBuilder<ExpiryCheckWorker>()
            .setInitialDelay(
                ExpiryAlertSchedule.initialDelayMinutes(ZonedDateTime.now(clock), hour, minute),
                TimeUnit.MINUTES,
            )
            .build()

    /** Phase 75: 이전 버전이 남긴 24시간 주기 작업 정리 (없으면 아무 일도 하지 않음). */
    private fun cancelLegacyPeriodicWork() {
        workManager.cancelUniqueWork(ExpiryCheckWorker.LEGACY_PERIODIC_WORK_NAME)
    }
}
