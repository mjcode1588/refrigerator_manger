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
import com.fridge.manager.domain.model.ShoppingItem
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Phase 46 — 장보기 구매 체크의 오프라인 대기·재전송 검증.
 *
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer.
 * 계약: 연결이 끊겨도 체크는 기기에 남고, 다음 동기화 때 서버에 먼저 보낸 뒤 목록을 받는다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShoppingOfflinePurchaseTest {

    private val hh = 1L
    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var repository: FridgeRepository

    /** true 면 요청이 서버에 닿기 전에 연결 오류로 끝난다 (소켓 타이밍에 기대지 않는 오프라인 흉내) */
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
            pendingPurchaseVault = PendingPurchaseVault(InMemoryVaultStore()),
            buildLocationTreeUseCase = BuildLocationTreeUseCase(),
            calculateDDayUseCase = CalculateDDayUseCase(),
        )
        // 캐시에 우유(5)·두부(6) 미구매 상태로 채운다
        server.enqueue(ok(listJson(shoppingJson(5, "우유", false), shoppingJson(6, "두부", false))))
        runBlocking { repository.getShoppingItems(hh) }
        server.takeRequest()
    }

    @After
    fun tearDown() {
        db.close()
        runCatching { server.shutdown() }
    }

    private fun shoppingJson(id: Long, name: String, purchased: Boolean) = """
        {"id":$id,"household_id":$hh,"name":"$name","category":"DAIRY","quantity":1.0,"unit":"개",
         "is_purchased":$purchased,${if (purchased) "\"purchased_by\":1,\"purchased_by_nickname\":\"엄마\",\"purchased_at\":\"2026-12-14T01:00:00Z\"," else ""}
         "created_by":1,"created_at":"2026-12-14T00:00:00Z","updated_at":"2026-12-14T00:00:00Z"}
    """.trimIndent()

    private fun listJson(vararg items: String) = items.joinToString(",", "[", "]")

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    private suspend fun purchaseOffline(id: Long, purchased: Boolean): ShoppingPurchaseResult {
        offline = true
        return try {
            repository.setShoppingItemPurchased(hh, id, purchased)
        } finally {
            offline = false
        }
    }

    private fun cached(): Map<Long, ShoppingItem> = runBlocking {
        repository.observeShoppingItems(hh).first().associateBy { it.id }
    }

    private fun takePatch(): RecordedRequest = server.takeRequest(1, TimeUnit.SECONDS)!!.also {
        assertEquals("PATCH", it.method)
    }

    /** 온라인 체크는 서버에 반영되고 대기 상태가 남지 않는다 */
    @Test
    fun onlineCheckIsSyncedWithoutPending(): Unit = runBlocking {
        server.enqueue(ok(shoppingJson(5, "우유", true)))

        val result = repository.setShoppingItemPurchased(hh, 5, true)

        assertEquals(ShoppingPurchaseResult.SYNCED, result)
        val request = takePatch()
        assertTrue(request.path!!.endsWith("/households/1/shopping-items/5"))
        assertTrue(request.body.readUtf8().contains("\"is_purchased\":true"))
        val milk = cached().getValue(5)
        assertTrue(milk.isPurchased)
        assertFalse(milk.isPendingSync)
        assertEquals("엄마", milk.purchasedByNickname)
    }

    /** 오프라인 체크는 기기에 남고 대기 상태가 된다 */
    @Test
    fun offlineCheckStaysOnDeviceAsPending(): Unit = runBlocking {

        val result = purchaseOffline(5, true)

        assertEquals(ShoppingPurchaseResult.QUEUED, result)
        val milk = cached().getValue(5)
        assertTrue(milk.isPurchased)
        assertTrue(milk.isPendingSync)
        assertFalse(cached().getValue(6).isPendingSync)
    }

    /** 다음 동기화에서 대기 체크를 먼저 보낸 뒤 목록을 받는다 */
    @Test
    fun nextSyncSendsPendingCheckBeforeFetchingList(): Unit = runBlocking {
        purchaseOffline(5, true)

        server.enqueue(ok(shoppingJson(5, "우유", true)))
        server.enqueue(ok(listJson(shoppingJson(5, "우유", true), shoppingJson(6, "두부", false))))
        repository.getShoppingItems(hh)

        val patch = takePatch()
        assertTrue(patch.body.readUtf8().contains("\"is_purchased\":true"))
        assertEquals("GET", server.takeRequest().method)
        val milk = cached().getValue(5)
        assertTrue(milk.isPurchased)
        assertFalse(milk.isPendingSync)
    }

    /** 동기화가 다시 실패해도 대기 체크는 지워지지 않는다 */
    @Test
    fun pendingCheckSurvivesAnotherFailedSync(): Unit = runBlocking {
        purchaseOffline(5, true)
        offline = true

        val error = runCatching { repository.getShoppingItems(hh) }.exceptionOrNull()
        offline = false
        assertTrue(error is IOException)

        val milk = cached().getValue(5)
        assertTrue(milk.isPurchased)
        assertTrue(milk.isPendingSync)
    }

    /** 오프라인에서 체크했다 푼 품목은 마지막 값 한 번만 보낸다 */
    @Test
    fun onlyLastOfflineValueIsSentOnce(): Unit = runBlocking {
        purchaseOffline(5, true)
        purchaseOffline(5, false)

        server.enqueue(ok(shoppingJson(5, "우유", false)))
        server.enqueue(ok(listJson(shoppingJson(5, "우유", false), shoppingJson(6, "두부", false))))
        repository.getShoppingItems(hh)

        assertTrue(takePatch().body.readUtf8().contains("\"is_purchased\":false"))
        assertEquals("GET", server.takeRequest().method)
        assertEquals(3, server.requestCount) // 초기 목록 1 + PATCH 1 + 목록 1
        assertFalse(cached().getValue(5).isPurchased)
        assertFalse(cached().getValue(5).isPendingSync)
    }

    /** 서버가 거절하면 체크를 되돌리고 오류를 알린다 */
    @Test
    fun serverRejectionRevertsCheckAndThrows(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500).setBody("{}"))

        val error = runCatching { repository.setShoppingItemPurchased(hh, 5, true) }.exceptionOrNull()
        assertTrue(error is HttpException)
        assertEquals(500, (error as HttpException).code())

        val milk = cached().getValue(5)
        assertFalse(milk.isPurchased)
        assertFalse(milk.isPendingSync)
    }

    /** 대기 중 다른 사람이 지운 품목은 동기화 때 캐시에서도 사라진다 */
    @Test
    fun itemDeletedOnServerIsRemovedFromCacheOnSync(): Unit = runBlocking {
        purchaseOffline(5, true)

        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        server.enqueue(ok(listJson(shoppingJson(6, "두부", false))))
        repository.getShoppingItems(hh)

        assertNull(cached()[5])
        assertFalse(cached().getValue(6).isPendingSync)
    }

    /** 대기 체크가 있는 동안 서버 목록으로 교체해도 체크가 유지된다 */
    @Test
    fun pendingCheckSurvivesListReplace(): Unit = runBlocking {
        purchaseOffline(5, true)
        val serverRows = db.shoppingItemDao().observeByHousehold(hh).first()
            .map { it.copy(isPurchased = false, purchasedAt = null, pendingPurchased = null) }

        db.shoppingItemDao().replaceHouseholdShoppingItems(hh, serverRows)

        val milk = cached().getValue(5)
        assertTrue(milk.isPurchased)
        assertTrue(milk.isPendingSync)
        assertEquals(1, db.shoppingItemDao().getPendingPurchases(hh).size)
    }

    /** 서버 오류로 대기 체크 전송이 거절되면 체크를 남긴다 (Phase 102: 목록 받기는 계속한다) */
    @Test
    fun pendingCheckSurvivesServerErrorDuringSync(): Unit = runBlocking {
        purchaseOffline(5, true)
        server.enqueue(MockResponse().setResponseCode(503).setBody("{}"))
        server.enqueue(ok(listJson(shoppingJson(5, "우유", false), shoppingJson(6, "두부", false))))

        val error = runCatching { repository.getShoppingItems(hh) }.exceptionOrNull()
        assertNull(error)

        assertTrue(cached().getValue(5).isPendingSync)
        assertTrue(cached().getValue(5).isPurchased)
    }

    /** Phase 82: 완료 비우기 전에 오프라인에서 푼 체크를 먼저 보낸 뒤 비운다 */
    @Test
    fun clearPurchasedSendsPendingUncheckFirst(): Unit = runBlocking {
        server.enqueue(ok(shoppingJson(5, "우유", true)))
        repository.setShoppingItemPurchased(hh, 5, true)
        server.takeRequest()
        purchaseOffline(5, false)

        server.enqueue(ok(shoppingJson(5, "우유", false)))
        server.enqueue(ok("""{"deleted_count":0}"""))
        val count = repository.clearPurchasedShoppingItems(hh)

        assertEquals(0, count)
        assertTrue(takePatch().body.readUtf8().contains("\"is_purchased\":false"))
        val clear = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", clear.method)
        assertTrue(clear.path!!.endsWith("/shopping-items/clear-purchased"))
        assertFalse(cached().getValue(5).isPendingSync)
    }

    /** Phase 82: 대기 체크를 보내지 못하면(오프라인) 비우지 않는다 */
    @Test
    fun clearPurchasedIsSkippedWhenPendingCannotBeSent(): Unit = runBlocking {
        purchaseOffline(5, false)
        val before = server.requestCount
        offline = true

        val error = runCatching { repository.clearPurchasedShoppingItems(hh) }.exceptionOrNull()
        offline = false

        assertTrue(error is PendingShoppingPurchasesException)
        assertTrue(error!!.cause is IOException)
        assertEquals(before, server.requestCount)
        assertTrue(cached().getValue(5).isPendingSync)
    }

    /** Phase 82: 대기 체크 전송이 서버 오류로 실패해도 비우지 않는다 */
    @Test
    fun clearPurchasedIsSkippedWhenPendingFailsWithServerError(): Unit = runBlocking {
        purchaseOffline(5, false)
        server.enqueue(MockResponse().setResponseCode(503).setBody("{}"))

        val error = runCatching { repository.clearPurchasedShoppingItems(hh) }.exceptionOrNull()

        assertTrue(error is PendingShoppingPurchasesException)
        assertEquals("PATCH", server.takeRequest(1, TimeUnit.SECONDS)!!.method)
        assertNull(server.takeRequest(300, TimeUnit.MILLISECONDS))
        assertTrue(cached().getValue(5).isPendingSync)
    }
}
