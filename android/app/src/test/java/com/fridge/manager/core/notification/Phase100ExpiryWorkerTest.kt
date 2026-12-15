package com.fridge.manager.core.notification

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.fridge.manager.core.database.AppDatabase
import com.fridge.manager.core.datastore.InMemoryVaultStore
import com.fridge.manager.core.datastore.NotificationPreferences
import com.fridge.manager.core.datastore.NotificationSettings
import com.fridge.manager.core.datastore.PendingPurchaseVault
import com.fridge.manager.core.datastore.SecretKeyProvider
import com.fridge.manager.core.datastore.TokenCipher
import com.fridge.manager.core.datastore.TokenStorage
import com.fridge.manager.core.di.AppModule
import com.fridge.manager.core.network.ApiService
import com.fridge.manager.data.repository.FridgeRepository
import com.fridge.manager.domain.notification.ScheduledAlertTime
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Phase 100 — 유통기한 검사 워커의 로그아웃 상태 종료·다음 예약 유지, 요약 알림 지우기·화면 재사용 플래그.
 * (코루틴 람다가 클래스 파일 이름에 메서드 이름을 쓰므로 테스트 이름은 ASCII로 둔다.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase100ExpiryWorkerTest {

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private lateinit var workManager: WorkManager
    private lateinit var tokenStorage: TokenStorage
    private lateinit var preferences: NotificationPreferences
    private lateinit var helper: NotificationHelper
    private lateinit var repository: FridgeRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setMinimumLoggingLevel(Log.ERROR)
                .setExecutor(SynchronousExecutor())
                .build(),
        )
        workManager = WorkManager.getInstance(context)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        tokenStorage = TokenStorage(
            context,
            TokenCipher(object : SecretKeyProvider {
                override fun getOrCreateKey(): SecretKey = key
                override fun deleteKey() = Unit
            }),
        )
        preferences = NotificationPreferences(context)
        helper = NotificationHelper(context)
        // 이 테스트의 경로는 서버를 부르지 않는다(로그아웃 상태·가구 없음)
        val api = Retrofit.Builder()
            .baseUrl("http://127.0.0.1:9/api/v1/")
            .client(OkHttpClient())
            .addConverterFactory(AppModule.provideJson().asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
        repository = FridgeRepository(
            apiService = api,
            locationDao = db.locationDao(),
            itemDao = db.itemDao(),
            shoppingItemDao = db.shoppingItemDao(),
            categoryDao = db.categoryDao(),
            appDatabase = db,
            tokenStorage = tokenStorage,
            pendingPurchaseVault = PendingPurchaseVault(InMemoryVaultStore()),
            buildLocationTreeUseCase = BuildLocationTreeUseCase(),
            calculateDDayUseCase = CalculateDDayUseCase(),
        )
        runBlocking {
            tokenStorage.clear()
            preferences.updateSettings(NotificationSettings(enabled = true, hour = 7, minute = 30))
            preferences.clearScheduledAlertTime()
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun buildWorker(): ExpiryCheckWorker =
        TestListenableWorkerBuilder<ExpiryCheckWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters,
                ): ListenableWorker = ExpiryCheckWorker(
                    appContext,
                    workerParameters,
                    repository,
                    db.itemDao(),
                    tokenStorage,
                    preferences,
                    helper,
                )
            })
            .build()

    private fun activeWork(): List<WorkInfo> =
        workManager.getWorkInfosForUniqueWork(ExpiryCheckWorker.WORK_NAME).get().filter { !it.state.isFinished }

    /** 토큰이 없으면(로그아웃·세션 만료) 동기화 없이 예약을 취소하고 성공으로 끝낸다 */
    @Test
    fun noAccessToken_cancelsScheduleAndSucceeds() = runBlocking {
        ExpiryCheckScheduler(workManager, preferences).schedule(7, 30)
        assertEquals(1, activeWork().size)

        val result = buildWorker().doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue(activeWork().isEmpty())
        assertNull(preferences.getScheduledAlertTime())
    }

    /** 로그인 상태면(가구가 없어 검사는 건너뛰어도) 끝날 때 다음 알림을 예약한다 */
    @Test
    fun loggedIn_schedulesNextRunAtSettingsTime() = runBlocking {
        tokenStorage.saveTokens("access", "refresh", "tester")
        assertTrue(activeWork().isEmpty())

        val result = buildWorker().doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(1, activeWork().size)
        assertEquals(ScheduledAlertTime(7, 30), preferences.getScheduledAlertTime())
    }

    /** 알림을 꺼 두었으면 다음 예약을 넣지 않는다(기존 동작 유지) */
    @Test
    fun alertsDisabled_doesNotScheduleNextRun() = runBlocking {
        tokenStorage.saveTokens("access", "refresh", "tester")
        preferences.updateSettings { it.copy(enabled = false) }

        val result = buildWorker().doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue(activeWork().isEmpty())
    }

    /** 로그아웃·가구 전환 때 요약 알림을 지우고, 알림을 누르면 열려 있는 화면을 재사용하는 플래그를 쓴다 */
    @Test
    fun cancelExpirySummary_removesPostedNotification_andIntentReusesActivity() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        assertTrue(helper.showExpirySummary("임박 1개", "우유 D-1", itemCount = 1))
        val posted = shadowOf(manager).allNotifications
        assertEquals(1, posted.size)
        val intent = shadowOf(posted.single().contentIntent).savedIntent
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertTrue(intent.getBooleanExtra(NotificationHelper.EXTRA_OPEN_EXPIRING, false))

        helper.cancelExpirySummary()
        assertTrue(shadowOf(manager).allNotifications.isEmpty())

        // 보낸 알림이 없어도 지우기는 안전
        NotificationHelper.cancelExpirySummary(context)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }
}
