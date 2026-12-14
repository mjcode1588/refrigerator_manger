package com.fridge.manager.core.notification

import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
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
 * Phase 52 — 일일 유통기한 검사 예약.
 *
 * 알림 시각이 저장된 예약 시각과 다르거나 예약이 없을 때만 `CANCEL_AND_REENQUEUE`로 새 초기 지연을 걸고,
 * 같으면 `KEEP`으로 기존 주기를 유지한다(`refreshAll`마다 호출돼도 주기가 밀리지 않음).
 */
class ExpiryCheckScheduler(
    private val workManager: WorkManager,
    private val store: ScheduledAlertTimeStore,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun schedule(hour: Int, minute: Int): ScheduleAction {
        val requested = ScheduledAlertTime(hour, minute)
        val workActive = workManager.getWorkInfosForUniqueWorkFlow(ExpiryCheckWorker.WORK_NAME)
            .first()
            .any { !it.state.isFinished }
        val action = ExpiryAlertSchedule.decide(requested, store.getScheduledAlertTime(), workActive)

        val delayMinutes = ExpiryAlertSchedule.initialDelayMinutes(ZonedDateTime.now(clock), hour, minute)
        val request = PeriodicWorkRequestBuilder<ExpiryCheckWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
            .build()
        val policy = when (action) {
            ScheduleAction.REENQUEUE -> ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE
            ScheduleAction.KEEP -> ExistingPeriodicWorkPolicy.KEEP
        }
        workManager.enqueueUniquePeriodicWork(ExpiryCheckWorker.WORK_NAME, policy, request)
        if (action == ScheduleAction.REENQUEUE) {
            store.setScheduledAlertTime(requested)
        }
        return action
    }

    suspend fun cancel() {
        workManager.cancelUniqueWork(ExpiryCheckWorker.WORK_NAME)
        store.clearScheduledAlertTime()
    }
}
