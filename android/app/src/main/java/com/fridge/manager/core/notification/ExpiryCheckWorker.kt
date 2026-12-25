package com.fridge.manager.core.notification

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.fridge.manager.core.database.ItemDao
import com.fridge.manager.core.datastore.NotificationPreferences
import com.fridge.manager.core.datastore.NotificationSettings
import com.fridge.manager.core.datastore.TokenStorage
import com.fridge.manager.core.coroutines.runCatchingCancellable
import com.fridge.manager.data.repository.FridgeRepository
import com.fridge.manager.domain.item.ExpiryAlertEntry
import com.fridge.manager.domain.item.ExpiryNotificationText
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.notification.ExpiryAlertFilter
import com.fridge.manager.domain.notification.AlertScheduleSetting
import com.fridge.manager.domain.notification.Phase100Policies
import com.fridge.manager.domain.notification.ScheduleAction
import com.fridge.manager.domain.notification.ScheduledAlertTime
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import com.fridge.manager.ui.main.ExpirySyncSkip
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.time.LocalDate
import retrofit2.HttpException

@HiltWorker
class ExpiryCheckWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val repository: FridgeRepository,
    private val itemDao: ItemDao,
    private val tokenStorage: TokenStorage,
    private val notificationPreferences: NotificationPreferences,
    private val notificationHelper: NotificationHelper,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        // Phase 100: 로그아웃·세션 만료로 토큰이 없으면 동기화·알림 없이 예약을 취소하고 끝낸다
        // (작업만 살아 매일 헛돌지 않게). 토큰 읽기 일시 오류는 로그인 상태로 본다(Phase 89).
        val hasToken = runCatchingCancellable { tokenStorage.hasAccessToken() }.getOrDefault(true)
        if (Phase100Policies.shouldStopForLoggedOut(hasToken)) {
            runCatchingCancellable { scheduler().cancel() }
                .onFailure { Log.w(TAG, "로그아웃 상태 예약 취소 실패", it) }
            return Result.success()
        }

        // Phase 100: 설정을 읽지 못해도(DataStore 오류) 예외로 끝내지 않고 아래에서 다음 예약을 이어 간다
        val settings = runCatchingCancellable { notificationPreferences.getSettings() }
            .onFailure { Log.w(TAG, "알림 설정 읽기 실패", it) }
            .getOrNull()
        if (settings != null && !settings.enabled) return Result.success()

        // Phase 75: 검사 중 오류가 나도 다음 날 예약은 이어 가도록 실패를 삼키고(취소는 그대로 전파),
        // 끝날 때 다음 KST 알림 시각을 다시 계산해 예약한다(절전 지연이 다음 날로 쌓이지 않음).
        if (settings != null) {
            runCatchingCancellable { checkAndNotify(settings) }
                .onFailure { Log.w(TAG, "유통기한 검사 실패", it) }
        }

        scheduleNextRunSafely(firstRead = settings)
        return Result.success()
    }

    /**
     * Phase 100: 끝부분(설정 다시 읽기·다음 예약)에서 오류가 나도 워커를 실패로 끝내지 않는다.
     * 설정을 다시 읽지 못하면 처음 읽은 설정, 그마저 없으면 기본 시각으로 다음 예약을 넣어 매일 알림이 끊기지 않게 한다.
     */
    private suspend fun scheduleNextRunSafely(firstRead: NotificationSettings?) {
        val latest = runCatchingCancellable { notificationPreferences.getSettings() }
            .onFailure { Log.w(TAG, "알림 설정 다시 읽기 실패", it) }
            .getOrNull()
        val next = Phase100Policies.nextRunAfterWork(
            latest = latest?.toScheduleSetting(),
            firstRead = firstRead?.toScheduleSetting(),
            workStopped = isStopped,
            defaultTime = NotificationSettings().toScheduleSetting().time,
        ) ?: return
        runCatchingCancellable { scheduler().scheduleNextRun(next.hour, next.minute) }
            .onFailure { Log.w(TAG, "다음 유통기한 검사 예약 실패", it) }
    }

    private fun scheduler() = ExpiryCheckScheduler(WorkManager.getInstance(applicationContext), notificationPreferences)

    private fun NotificationSettings.toScheduleSetting() =
        AlertScheduleSetting(enabled = enabled, time = ScheduledAlertTime(hour, minute))

    private suspend fun checkAndNotify(settings: NotificationSettings) {
        val householdId = tokenStorage.getCurrentHouseholdId() ?: return
        val today = LocalDate.now(CalculateDDayUseCase.KST_ZONE)
        val todayIso = today.toString()

        if (notificationPreferences.getLastNotifiedDate() == todayIso) {
            return
        }

        // 네트워크 동기화 시도: 전체 ACTIVE 재고로 Room 교체(타 기기 소비·폐기 유령 알림 방지), 실패 시 로컬 캐시 폴백
        // Phase 69: 취소는 삼키지 않고, 앱에서 방금 한 변경을 늦은 응답으로 덮어쓰지 않는 저장소 동기화를 쓴다
        val sync = runCatchingCancellable { repository.syncItems(householdId) }
        // Phase 154: 가구에서 빠졌거나 권한이 없으면(`403`) 옛 캐시로 알리지 않고 이 가구 알림을 이번에 건너뛴다
        val syncCode = (sync.exceptionOrNull() as? HttpException)?.code()
        if (ExpirySyncSkip.shouldSkipNotifications(syncCode)) {
            Log.i(TAG, "가구 동기화 거절($syncCode) — 이번 유통기한 알림을 건너뜀")
            return
        }
        if (ExpirySyncSkip.householdChanged(householdId, tokenStorage.getCurrentHouseholdId())) {
            Log.i(TAG, "동기화 중 가구가 바뀌었거나 세션이 끝남 — 이번 유통기한 알림을 건너뜀")
            return
        }

        val cutoffIso = today.plusDays(settings.alertDays.toLong()).toString()
        val candidates = itemDao.getExpiringItems(householdId, cutoffIso)
        val alertItems = ExpiryAlertFilter.select(
            items = candidates,
            expiryDate = { it.expiryDate },
            alertDays = settings.alertDays,
            includeExpired = settings.includeExpired,
            today = today,
        )

        val content = ExpiryNotificationText.build(
            alertItems.map { (item, dDay) ->
                ExpiryAlertEntry(
                    name = item.name,
                    unit = item.unit,
                    locationPath = item.locationPath,
                    expiryDate = item.expiryDate,
                    dDay = dDay,
                    // Phase 36: 묶음 2개 이상이면 가장 빠른 기한 묶음 수량을 문구에 붙인다
                    earliestLotQuantity = ItemLots.earliestLotQuantity(
                        lots = item.lots,
                        itemExpiryDate = item.expiryDate,
                        quantity = { it.quantity },
                        expiryDate = { it.expiryDate },
                    ),
                )
            },
        )
        if (content != null) {
            // Phase 52: 권한이 없어 실제로 보내지 못한 날은 기록하지 않는다 (권한을 켜면 같은 날 다시 시도)
            val posted = notificationHelper.showExpirySummary(
                content.title,
                content.body,
                itemCount = alertItems.size,
                lines = content.lines,
            )
            if (posted) {
                notificationPreferences.setLastNotifiedDate(todayIso)
            }
        }
    }

    companion object {
        private const val TAG = "ExpiryCheckWorker"

        /** Phase 75: 한 번 실행 작업 이름 (워커가 실행을 마칠 때마다 다음 날 작업을 다시 넣는다). */
        const val WORK_NAME = "daily_expiry_check_once"

        /** Phase 52–74에서 쓰던 24시간 주기 작업 이름. 예약·취소 때 지운다. */
        const val LEGACY_PERIODIC_WORK_NAME = "daily_expiry_check"

        /**
         * Phase 52·75: 알림 시각이 바뀌었거나 대기 중인 작업이 없을 때만 다시 예약(`REPLACE`), 같으면 유지(`KEEP`).
         */
        suspend fun scheduleDaily(
            context: Context,
            hour: Int,
            minute: Int,
            store: ScheduledAlertTimeStore,
        ): ScheduleAction = ExpiryCheckScheduler(WorkManager.getInstance(context), store).schedule(hour, minute)

        suspend fun cancel(context: Context, store: ScheduledAlertTimeStore) {
            ExpiryCheckScheduler(WorkManager.getInstance(context), store).cancel()
        }
    }
}
