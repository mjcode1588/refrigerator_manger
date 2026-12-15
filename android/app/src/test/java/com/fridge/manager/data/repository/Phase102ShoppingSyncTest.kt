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
import com.fridge.manager.domain.shopping.ShoppingItemGone
import com.fridge.manager.domain.shopping.ShoppingItemGoneException
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.io.IOException
import java.net.UnknownHostException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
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
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Phase 102 — 지워진 품목 체크 404, 계속 거절되는 대기 체크, 끝난 품목 캐시, 모든 가구 대기 체크 전송.
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer(요청마다 응답을 정하는 Dispatcher).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase102ShoppingSyncTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var repository: FridgeRepository

    /** "METHOD /path" → 응답. 없으면 404 */
    private val routes = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()

    /** 서버에 닿은 요청 ("METHOD /path") */
    private val received = Collections.synchronizedList(mutableListOf<String>())

    /** 이 문자열을 포함한 경로는 서버에 닿기 전에 연결 오류로 끝난다. "" 이면 모든 요청. null 이면 온라인 */
    @Volatile
    private var offlinePath: String? = null

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val key = "${request.method} ${request.path!!.substringAfter("/api/v1").substringBefore('?')}"
                received += key
                return routes[key]?.invoke(request) ?: MockResponse().setResponseCode(404).setBody("{}")
            }
        }
        server.start()
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val blocked = offlinePath
                if (blocked != null && chain.request().url.encodedPath.contains(blocked)) {
                    throw UnknownHostException("offline")
                }
                chain.proceed(chain.request())
            }
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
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
        // 가구 1: 우유(5)·두부(6), 가구 2: 계란(7) 미구매
        routes["GET /households/1/shopping-items"] = {
            ok("[${shoppingJson(5, 1, "우유")},${shoppingJson(6, 1, "두부")}]")
        }
        routes["GET /households/2/shopping-items"] = { ok("[${shoppingJson(7, 2, "계란")}]") }
        runBlocking {
            repository.getShoppingItems(1)
            repository.getShoppingItems(2)
        }
        received.clear()
    }

    @After
    fun tearDown() {
        db.close()
        runCatching { server.shutdown() }
    }

    private fun shoppingJson(id: Long, hh: Long, name: String, purchased: Boolean = false) = """
        {"id":$id,"household_id":$hh,"name":"$name","category":"DAIRY","quantity":1.0,"unit":"개",
         "is_purchased":$purchased,"created_by":1,"created_at":"2026-12-15T00:00:00Z","updated_at":"2026-12-15T00:00:00Z"}
    """.trimIndent()

    private fun itemJson(id: Long, name: String, status: String) = """
        {"id":$id,"household_id":1,"location_id":10,"location_path":"냉장고","name":"$name",
         "category":"VEGETABLE","quantity":${if (status == "ACTIVE") 2.0 else 0.0},"unit":"개","expiry_date":null,
         "expiry_type":"USE_BY","expiry_state":"NONE","status":"$status","updated_at":"2026-12-15T00:00:00Z"}
    """.trimIndent()

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    private fun status(code: Int) = MockResponse().setResponseCode(code)
        .setHeader("Content-Type", "application/json").setBody("{}")

    private suspend fun queueOffline(hh: Long, id: Long, purchased: Boolean = true) {
        offlinePath = ""
        try {
            assertEquals(ShoppingPurchaseResult.QUEUED, repository.setShoppingItemPurchased(hh, id, purchased))
        } finally {
            offlinePath = null
        }
    }

    private fun cached(hh: Long = 1): Map<Long, ShoppingItem> = runBlocking {
        repository.observeShoppingItems(hh).first().associateBy { it.id }
    }

    /** 다른 가족이 먼저 지운 품목을 체크하면 행을 되살리지 않고 지운 뒤 `이미 삭제된 항목` 안내 */
    @Test
    fun checkingAlreadyDeletedItemRemovesRowWithGoneMessage(): Unit = runBlocking {
        routes["PATCH /households/1/shopping-items/5"] = { status(404) }

        val err = runCatching { repository.setShoppingItemPurchased(1, 5, true) }.exceptionOrNull()

        assertTrue("404 → ShoppingItemGoneException: $err", err is ShoppingItemGoneException)
        assertEquals(ShoppingItemGone.MESSAGE, err!!.message)
        assertNull(cached()[5])
        assertFalse(cached().getValue(6).isPendingSync)
        assertEquals(0, repository.countPendingShoppingPurchases())
    }

    /** 계속 거절(503)되는 대기 체크는 남기고, 다른 대기 체크 전송과 목록 받기는 계속한다 */
    @Test
    fun rejectedPendingCheckDoesNotBlockOtherChecksOrRefresh(): Unit = runBlocking {
        queueOffline(1, 5)
        queueOffline(1, 6)
        routes["PATCH /households/1/shopping-items/5"] = { status(503) }
        routes["PATCH /households/1/shopping-items/6"] = { ok(shoppingJson(6, 1, "두부", purchased = true)) }
        routes["GET /households/1/shopping-items"] = {
            ok("[${shoppingJson(5, 1, "우유")},${shoppingJson(6, 1, "두부", purchased = true)}]")
        }

        val list = repository.getShoppingItems(1)

        assertEquals(setOf(5L, 6L), list.map { it.id }.toSet())
        assertEquals(
            listOf(
                "PATCH /households/1/shopping-items/5",
                "PATCH /households/1/shopping-items/6",
                "GET /households/1/shopping-items",
            ),
            received.toList(),
        )
        val milk = cached().getValue(5)
        assertTrue("거절된 체크는 기기에 남는다", milk.isPurchased)
        assertTrue(milk.isPendingSync)
        assertFalse(cached().getValue(6).isPendingSync)
    }

    /** 연결 문제(IOException)면 그 자리에서 멈추고 목록도 받지 않는다 */
    @Test
    fun networkErrorDuringFlushStillStopsRefresh(): Unit = runBlocking {
        queueOffline(1, 5)
        queueOffline(1, 6)
        offlinePath = "/shopping-items/5"

        val err = runCatching { repository.getShoppingItems(1) }.exceptionOrNull()
        offlinePath = null

        assertTrue("IOException 은 그대로: $err", err is IOException)
        assertEquals(emptyList<String>(), received.toList())
        assertTrue(cached().getValue(5).isPendingSync)
        assertTrue(cached().getValue(6).isPendingSync)
    }

    /** Phase 82 유지: 거절로 남은 대기 체크가 있으면 구매 완료 비우기를 하지 않는다 */
    @Test
    fun clearPurchasedIsRefusedWhileRejectedCheckRemains(): Unit = runBlocking {
        queueOffline(1, 5, purchased = false)
        queueOffline(1, 6)
        routes["PATCH /households/1/shopping-items/5"] = { status(500) }
        routes["PATCH /households/1/shopping-items/6"] = { ok(shoppingJson(6, 1, "두부", purchased = true)) }
        routes["POST /households/1/shopping-items/clear-purchased"] = { ok("""{"deleted_count":1}""") }

        val err = runCatching { repository.clearPurchasedShoppingItems(1) }.exceptionOrNull()

        assertTrue("남은 체크가 있으면 비우지 않는다: $err", err is PendingShoppingPurchasesException)
        assertFalse(received.any { it.startsWith("POST") })
        assertTrue(received.contains("PATCH /households/1/shopping-items/6"))
        assertTrue(cached().getValue(5).isPendingSync)
        assertFalse(cached().getValue(6).isPendingSync)
    }

    /** 연결 복구 시 모든 가구의 대기 체크를 보내고, 한 가구의 연결 실패가 다른 가구를 막지 않는다 */
    @Test
    fun flushForAllHouseholdsContinuesPastFailingHousehold(): Unit = runBlocking {
        queueOffline(1, 5)
        queueOffline(2, 7)
        offlinePath = "/households/1/"
        routes["PATCH /households/2/shopping-items/7"] = { ok(shoppingJson(7, 2, "계란", purchased = true)) }

        val remaining = repository.flushPendingShoppingPurchasesForAllHouseholds()
        offlinePath = null

        assertEquals(1, remaining)
        assertEquals(listOf("PATCH /households/2/shopping-items/7"), received.toList())
        assertTrue(cached(1).getValue(5).isPendingSync)
        assertFalse(cached(2).getValue(7).isPendingSync)
    }

    /** 소비·폐기로 끝난 품목(응답 상태가 ACTIVE 아님)은 기기 품목 표에서 지운다 */
    @Test
    fun consumedOrDiscardedItemsAreRemovedFromItemCache(): Unit = runBlocking {
        routes["GET /households/1/items"] = {
            ok("[${itemJson(1, "두부", "ACTIVE")},${itemJson(2, "우유", "ACTIVE")},${itemJson(3, "계란", "ACTIVE")}]")
        }
        repository.syncItems(1)
        routes["POST /households/1/items/1/consume"] = { ok(itemJson(1, "두부", "CONSUMED")) }
        routes["POST /households/1/items/2/discard"] = { ok(itemJson(2, "우유", "DISCARDED")) }
        routes["POST /households/1/items/3/consume"] = { ok(itemJson(3, "계란", "ACTIVE")) }

        repository.consumeItem(1, 1)
        repository.discardItem(1, 2)
        repository.consumeItem(1, 3, amount = 1.0)

        assertNull(db.itemDao().getItem(1, 1))
        assertNull(db.itemDao().getItem(1, 2))
        assertEquals("ACTIVE", db.itemDao().getItem(1, 3)?.status)
        assertEquals(listOf("계란"), repository.observeActiveItems(1).first().map { it.name })
    }
}
