package com.fridge.manager.core.notification

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.fridge.manager.core.database.ItemDao
import com.fridge.manager.core.datastore.NotificationPreferences
import com.fridge.manager.core.datastore.TokenStorage
import com.fridge.manager.core.network.ApiService
import com.fridge.manager.data.repository.toItemEntity
import com.fridge.manager.domain.item.ExpiryAlertEntry
import com.fridge.manager.domain.item.ExpiryNotificationText
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.notification.ExpiryAlertFilter
import com.fridge.manager.domain.notification.ScheduleAction
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.time.LocalDate

@HiltWorker
class ExpiryCheckWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val apiService: ApiService,
    private val itemDao: ItemDao,
    private val tokenStorage: TokenStorage,
    private val notificationPreferences: NotificationPreferences,
    private val notificationHelper: NotificationHelper,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val settings = notificationPreferences.getSettings()
        if (!settings.enabled) return Result.success()

        val householdId = tokenStorage.getCurrentHouseholdId() ?: return Result.success()
        val today = LocalDate.now(CalculateDDayUseCase.KST_ZONE)
        val todayIso = today.toString()

        if (notificationPreferences.getLastNotifiedDate() == todayIso) {
            return Result.success()
        }

        // 네트워크 동기화 시도: 전체 ACTIVE 재고로 Room 교체(타 기기 소비·폐기 유령 알림 방지), 실패 시 로컬 캐시 폴백
        runCatching {
            val remote = apiService.getItems(householdId, status = "ACTIVE")
            val entities = remote.map { it.toItemEntity() }
            itemDao.replaceHouseholdItems(householdId, "ACTIVE", entities)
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
            val posted = notificationHelper.showExpirySummary(content.title, content.body)
            if (posted) {
                notificationPreferences.setLastNotifiedDate(todayIso)
            }
        }

        return Result.success()
    }

    companion object {
        const val WORK_NAME = "daily_expiry_check"

        /**
         * Phase 52: 알림 시각이 바뀌었거나 예약이 없을 때만 다시 예약(`CANCEL_AND_REENQUEUE`), 같으면 유지(`KEEP`).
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
