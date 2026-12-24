package com.fridge.manager.data.repository

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.fridge.manager.core.database.AppDatabase
import com.fridge.manager.core.datastore.InMemoryVaultStore
import com.fridge.manager.core.datastore.PendingPurchaseVault
import com.fridge.manager.core.datastore.TokenCipher
import com.fridge.manager.core.datastore.TokenStorage
import com.fridge.manager.core.di.AppModule
import com.fridge.manager.core.network.ApiService
import com.fridge.manager.domain.shopping.LogoutPendingDecision
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Phase 55 — 로그아웃 전에 보내지 못한 장보기 체크를 먼저 보내는지 검증.
 *
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer (Phase 46 `ShoppingOfflinePurchaseTest` 와 같은 구성).
 * 계약: 모두 보내면 남은 건수 0 → 대화상자 없이 로그아웃, 보내지 못하면 남은 건수를 돌려줘 확인 대화상자를 띄운다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LogoutPendingFlushTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var repository: FridgeRepository
    private val vault = PendingPurchaseVault(InMemoryVaultStore())

    @Volatile
    private var offline = false

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (offline) throw UnknownHostException("offline")
                chain.proceed(chain.request())
            }
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(500, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
            .client(client)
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
            tokenStorage = TokenStorage(context, TokenCipher()),
            pendingPurchaseVault = vault,
            buildLocationTreeUseCase = BuildLocationTreeUseCase(),
            calculateDDayUseCase = CalculateDDayUseCase(),
        )
        // 가구 1: 우유(5)·두부(6), 가구 2: 계란(7) — 모두 미구매
        server.enqueue(ok(listJson(shoppingJson(5, 1, "우유", false), shoppingJson(6, 1, "두부", false))))
        server.enqueue(ok(listJson(shoppingJson(7, 2, "계란", false))))
        runBlocking {
            repository.getShoppingItems(1)
            repository.getShoppingItems(2)
        }
        server.takeRequest()
        server.takeRequest()
    }

    @After
    fun tearDown() {
        db.close()
        runCatching { server.shutdown() }
    }

    private fun shoppingJson(id: Long, hh: Long, name: String, purchased: Boolean) = """
        {"id":$id,"household_id":$hh,"name":"$name","category":"DAIRY","quantity":1.0,"unit":"개",
         "is_purchased":$purchased,${if (purchased) "\"purchased_by\":1,\"purchased_by_nickname\":\"엄마\",\"purchased_at\":\"2026-12-14T01:00:00Z\"," else ""}
         "created_by":1,"created_at":"2026-12-14T00:00:00Z","updated_at":"2026-12-14T00:00:00Z"}
    """.trimIndent()

    private fun listJson(vararg items: String) = items.joinToString(",", "[", "]")

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    /** 두 가구에 걸쳐 오프라인 체크 3건을 쌓는다 */
    private suspend fun queueThreeOfflineChecks() {
        offline = true
        try {
            repository.setShoppingItemPurchased(1, 5, true)
            repository.setShoppingItemPurchased(1, 6, true)
            repository.setShoppingItemPurchased(2, 7, true)
        } finally {
            offline = false
        }
        assertEquals(3, repository.countPendingShoppingPurchases())
    }

    /** 연결되어 있으면 모든 가구의 대기 체크를 보내고 남은 건수 0 → 대화상자 없이 로그아웃 */
    @Test
    fun flushSucceedsSoLogoutProceedsWithoutDialog(): Unit = runBlocking {
        queueThreeOfflineChecks()
        server.enqueue(ok(shoppingJson(5, 1, "우유", true)))
        server.enqueue(ok(shoppingJson(6, 1, "두부", true)))
        server.enqueue(ok(shoppingJson(7, 2, "계란", true)))

        val remaining = repository.flushPendingShoppingPurchasesBeforeLogout()

        assertEquals(0, remaining)
        val paths = List(3) { server.takeRequest(1, TimeUnit.SECONDS)!! }
            .onEach { assertEquals("PATCH", it.method) }
            .map { it.path!! }
        assertTrue(paths.any { it.endsWith("/households/1/shopping-items/5") })
        assertTrue(paths.any { it.endsWith("/households/1/shopping-items/6") })
        assertTrue(paths.any { it.endsWith("/households/2/shopping-items/7") })
        assertEquals(LogoutPendingDecision.Proceed, LogoutPendingDecision.decide(remaining))
    }

    /** 오프라인이면 아무것도 보내지 못하고 남은 건수(3)를 돌려준다 → 확인 대화상자 */
    @Test
    fun flushFailsOfflineSoRemainingCountIsReported(): Unit = runBlocking {
        queueThreeOfflineChecks()
        offline = true

        val remaining = repository.flushPendingShoppingPurchasesBeforeLogout()
        offline = false

        assertEquals(3, remaining)
        assertEquals(LogoutPendingDecision.ConfirmDiscard(3), LogoutPendingDecision.decide(remaining))
    }

    /** 한 가구는 서버 오류로 실패해도 다른 가구는 보내고, 실패한 가구의 건수만 남는다 */
    @Test
    fun partialFailureReportsOnlyUnsentChecks(): Unit = runBlocking {
        queueThreeOfflineChecks()
        // 가구 1: 우유 성공, 두부 503 → 가구 1 중단 / 가구 2: 계란 성공
        server.enqueue(ok(shoppingJson(5, 1, "우유", true)))
        server.enqueue(MockResponse().setResponseCode(503).setBody("{}"))
        server.enqueue(ok(shoppingJson(7, 2, "계란", true)))

        val remaining = repository.flushPendingShoppingPurchasesBeforeLogout()

        assertEquals(1, remaining)
        assertEquals(listOf(6L), db.shoppingItemDao().getAllPendingPurchases().map { it.id })
    }

    /** 대기 체크가 없으면 요청 없이 0 */
    @Test
    fun noPendingChecksSendsNothing(): Unit = runBlocking {
        val before = server.requestCount

        assertEquals(0, repository.flushPendingShoppingPurchasesBeforeLogout())
        assertEquals(before, server.requestCount)
    }

    /** Phase 64: 세션 만료 정리는 대기 체크를 보관함에 넣은 뒤 Room 을 비우고, 서버에는 아무것도 보내지 않는다 */
    @Test
    fun sessionExpiryStashesPendingChecksBeforeClearing(): Unit = runBlocking {
        vault.recordSessionUser(42)
        queueThreeOfflineChecks()
        val before = server.requestCount

        val stashed = repository.clearAfterSessionExpired()

        assertEquals(3, stashed)
        assertEquals(0, repository.countPendingShoppingPurchases())
        assertEquals(before, server.requestCount)
        val kept = vault.pendingFor(42)
        assertEquals(listOf(5L, 6L, 7L), kept.map { it.id }.sorted())
        assertTrue(kept.all { it.pendingPurchased })
    }

    /** Phase 64: 직접 로그아웃(Phase 55 확인 후)은 보관함도 지운다 */
    @Test
    fun explicitLogoutClearsVault(): Unit = runBlocking {
        vault.recordSessionUser(42)
        queueThreeOfflineChecks()
        repository.clearAfterSessionExpired()

        repository.logout()

        assertEquals(0, vault.storedCount())
        assertEquals(null, vault.sessionUserId())
    }

    /** Phase 183: 로그아웃 도중 끝난 요청이 남긴 이전 계정의 캐시가 다음 로그인에 보이지 않게 한다 */
    @Test
    fun `login keeps the cache only for the same recorded user`() {
        assertEquals(false, shouldClearCacheOnLogin(previousUserId = 7L, userId = 7L))
        assertEquals(true, shouldClearCacheOnLogin(previousUserId = 7L, userId = 8L))
        assertEquals(true, shouldClearCacheOnLogin(previousUserId = null, userId = 7L))
    }
}
