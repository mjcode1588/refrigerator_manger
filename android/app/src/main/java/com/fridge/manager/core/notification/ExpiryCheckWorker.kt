package com.fridge.manager.core.notification

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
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
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

@HiltWorker
class ExpiryCheckWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val apiService: ApiService,
    private val itemDao: ItemDao,
    private val tokenStorage: TokenStorage,
    private val notificationPreferences: NotificationPreferences,
    private val notificationHelper: NotificationHelper,
    private val calculateDDayUseCase: CalculateDDayUseCase,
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
        val alertItems = candidates.filter { item ->
            val (_, state) = calculateDDayUseCase(item.expiryDate, settings.alertDays, today)
            when (state) {
                ExpiryState.EXPIRED -> settings.includeExpired
                ExpiryState.TODAY, ExpiryState.EXPIRING_SOON -> true
                else -> false
            }
        }

        val content = ExpiryNotificationText.build(
            alertItems.map { item ->
                val (dDay, _) = calculateDDayUseCase(item.expiryDate, settings.alertDays, today)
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
            notificationHelper.showExpirySummary(content.title, content.body)
            notificationPreferences.setLastNotifiedDate(todayIso)
        }

        return Result.success()
    }

    companion object {
        const val WORK_NAME = "daily_expiry_check"

        fun scheduleDaily(context: Context, hour: Int, minute: Int) {
            val now = ZonedDateTime.now(CalculateDDayUseCase.KST_ZONE)
            var nextRun = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
            if (!nextRun.isAfter(now)) {
                nextRun = nextRun.plusDays(1)
            }
            val initialDelayMinutes = Duration.between(now, nextRun).toMinutes().coerceAtLeast(1)

            val request = PeriodicWorkRequestBuilder<ExpiryCheckWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(initialDelayMinutes, TimeUnit.MINUTES)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}
