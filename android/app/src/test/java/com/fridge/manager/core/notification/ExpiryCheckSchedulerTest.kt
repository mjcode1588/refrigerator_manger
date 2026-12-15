package com.fridge.manager.core.notification

import android.app.Application
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.fridge.manager.domain.notification.ScheduleAction
import com.fridge.manager.domain.notification.ScheduledAlertTime
import java.time.Clock
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 52·75 — 일일 알림 예약 정책.
 * 알림 시각이 같으면 기존 작업(같은 id)을 유지하고, 바뀌었을 때만 새 초기 지연으로 다시 넣는다.
 * Phase 75: 한 번 실행 작업으로 넣고, 이전 버전의 주기 작업은 지운다.
 * (코루틴 람다가 클래스 파일 이름에 메서드 이름을 쓰므로 테스트 이름은 ASCII로 둔다.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExpiryCheckSchedulerTest {

    private class FakeStore : ScheduledAlertTimeStore {
        var time: ScheduledAlertTime? = null
        override suspend fun getScheduledAlertTime() = time
        override suspend fun setScheduledAlertTime(time: ScheduledAlertTime) {
            this.time = time
        }
        override suspend fun clearScheduledAlertTime() {
            time = null
        }
    }

    private lateinit var workManager: WorkManager
    private val store = FakeStore()

    // KST 2026-12-14 07:30
    private val clock = Clock.fixed(
        ZonedDateTime.of(2026, 12, 14, 7, 30, 0, 0, ZoneId.of("Asia/Seoul")).toInstant(),
        ZoneId.of("UTC"),
    )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setMinimumLoggingLevel(Log.ERROR)
                .setExecutor(SynchronousExecutor())
                .build(),
        )
        workManager = WorkManager.getInstance(context)
    }

    private fun scheduler() = ExpiryCheckScheduler(workManager, store, clock)

    private fun activeWork(): List<WorkInfo> =
        workManager.getWorkInfosForUniqueWork(ExpiryCheckWorker.WORK_NAME).get().filter { !it.state.isFinished }

    /** 처음 예약하면 다음 알림 시각까지 초기 지연으로 넣고 시각을 저장 */
    @Test
    fun firstSchedule_enqueuesWithDelayUntilAlertTime_andStoresTime() = runBlocking {
        val action = scheduler().schedule(9, 0)

        assertEquals(ScheduleAction.REENQUEUE, action)
        assertEquals(ScheduledAlertTime(9, 0), store.time)
        val work = activeWork().single()
        assertEquals(WorkInfo.State.ENQUEUED, work.state)
        assertEquals(TimeUnit.MINUTES.toMillis(90), work.initialDelayMillis)
    }

    /** 같은 시각으로 다시 호출하면 기존 작업 유지 (refreshAll 반복 호출) */
    @Test
    fun sameTime_keepsExistingWork() = runBlocking {
        scheduler().schedule(9, 0)
        val firstId = activeWork().single().id

        val action = scheduler().schedule(9, 0)

        assertEquals(ScheduleAction.KEEP, action)
        assertEquals(firstId, activeWork().single().id)
    }

    /** 알림 시각을 바꾸면 기존 작업을 지우고 새 지연으로 다시 예약 */
    @Test
    fun changedTime_cancelsAndReenqueuesWithNewDelay() = runBlocking {
        scheduler().schedule(9, 0)
        val firstId = activeWork().single().id

        val action = scheduler().schedule(18, 0)

        assertEquals(ScheduleAction.REENQUEUE, action)
        assertEquals(ScheduledAlertTime(18, 0), store.time)
        val work = activeWork().single()
        assertNotEquals(firstId, work.id)
        // 07:30 → 18:00 = 10시간 30분
        assertEquals(TimeUnit.MINUTES.toMillis(630), work.initialDelayMillis)
    }

    /** 저장된 시각이 같아도 작업이 없으면 다시 예약 */
    @Test
    fun storedTimeButNoWork_reenqueues() = runBlocking {
        store.time = ScheduledAlertTime(9, 0)

        val action = scheduler().schedule(9, 0)

        assertEquals(ScheduleAction.REENQUEUE, action)
        assertEquals(1, activeWork().size)
    }

    /** 알림을 끄면 작업과 저장된 시각을 지우고 다시 켜면 새로 예약 */
    @Test
    fun cancel_clearsWorkAndStoredTime_thenScheduleAgain() = runBlocking {
        scheduler().schedule(9, 0)

        scheduler().cancel()

        assertTrue(activeWork().isEmpty())
        assertNull(store.time)
        assertEquals(ScheduleAction.REENQUEUE, scheduler().schedule(9, 0))
        assertEquals(1, activeWork().size)
    }

    /** Phase 75: 주기 작업이 아니라 한 번 실행 작업으로 예약 (워커가 끝날 때 다음 날 작업을 다시 넣음) */
    @Test
    fun schedule_usesOneTimeWork() = runBlocking {
        scheduler().schedule(9, 0)

        assertEquals(false, activeWork().single().periodicityInfo != null)
    }

    /** Phase 75: 이전 버전의 24시간 주기 작업은 예약할 때 지운다 */
    @Test
    fun schedule_cancelsLegacyPeriodicWork() = runBlocking {
        enqueueLegacyPeriodicWork()
        store.time = ScheduledAlertTime(9, 0)

        val action = scheduler().schedule(9, 0)

        assertEquals(ScheduleAction.REENQUEUE, action)
        assertTrue(activeLegacyWork().isEmpty())
        assertEquals(1, activeWork().size)
    }

    /** Phase 75: 알림을 끄면 이전 주기 작업도 함께 지운다 */
    @Test
    fun cancel_alsoCancelsLegacyPeriodicWork() = runBlocking {
        enqueueLegacyPeriodicWork()
        scheduler().schedule(9, 0)

        scheduler().cancel()

        assertTrue(activeLegacyWork().isEmpty())
        assertTrue(activeWork().isEmpty())
    }

    /** Phase 75: 늦게(09:40) 실행된 워커가 다음 예약을 넣으면 다음 날 09:00까지 지연 (밀림 누적 없음) */
    @Test
    fun scheduleNextRun_afterLateRun_targetsNextDayAlertTime() = runBlocking {
        val lateClock = Clock.fixed(
            ZonedDateTime.of(2026, 12, 14, 9, 40, 0, 0, ZoneId.of("Asia/Seoul")).toInstant(),
            ZoneId.of("UTC"),
        )

        ExpiryCheckScheduler(workManager, store, lateClock).scheduleNextRun(9, 0)

        assertEquals(ScheduledAlertTime(9, 0), store.time)
        assertEquals(TimeUnit.MINUTES.toMillis(23 * 60L + 20), activeWork().single().initialDelayMillis)
        // 이어서 앱을 열어도 같은 시각이면 유지
        assertEquals(ScheduleAction.KEEP, scheduler().schedule(9, 0))
    }

    private fun enqueueLegacyPeriodicWork() {
        workManager.enqueueUniquePeriodicWork(
            ExpiryCheckWorker.LEGACY_PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ExpiryCheckWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(1, TimeUnit.HOURS)
                .build(),
        ).result.get()
        assertEquals(1, activeLegacyWork().size)
    }

    private fun activeLegacyWork(): List<WorkInfo> =
        workManager.getWorkInfosForUniqueWork(ExpiryCheckWorker.LEGACY_PERIODIC_WORK_NAME).get()
            .filter { !it.state.isFinished }
}
