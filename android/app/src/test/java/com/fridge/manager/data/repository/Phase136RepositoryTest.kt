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
import com.fridge.manager.core.network.UpdateItemRequest
import com.fridge.manager.ui.main.LocationSettingsChanges
import com.fridge.manager.ui.main.MinusConsumeAmount
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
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
 * Phase 136 — 수량 `−`/`+` 차이 요청, 끝난 품목 수정·이동의 다시 받기, `−`로 0 소비량·응답 상태, 위치 설정 부분 수정.
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase136RepositoryTest {

    private val hh = 1L
    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var repository: FridgeRepository

    /** 경로 → 응답. 없으면 404 */
    private val routes = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val key = "${request.method} ${request.path!!.substringAfter("/api/v1").substringBefore('?')}"
                return routes[key]?.invoke(request) ?: MockResponse().setResponseCode(404).setBody("{}")
            }
        }
        server.start()
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val client = OkHttpClient.Builder()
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
    }

    @After
    fun tearDown() {
        db.close()
        runCatching { server.shutdown() }
    }

    private fun itemJson(id: Long, name: String, quantity: Double) = """
        {"id":$id,"household_id":$hh,"location_id":10,"location_path":"냉장고","name":"$name",
         "category":"VEGETABLE","quantity":$quantity,"unit":"개","expiry_date":null,"expiry_type":"USE_BY",
         "expiry_state":"NONE","status":"ACTIVE","updated_at":"2026-12-15T00:00:00Z"}
    """.trimIndent()

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    private fun itemNotActive() = MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json")
        .setBody("""{"error":{"code":"ITEM_NOT_ACTIVE","message":"이미 다 쓰거나 버린 품목이라 수량·기한을 바꿀 수 없어요."}}""")

    private fun cachedQuantities(): Map<String, Double> = runBlocking {
        repository.observeActiveItems(hh).first().associate { it.name to it.quantity }
    }

    private fun bodyOf(req: RecordedRequest): JsonObject =
        Json.parseToJsonElement(req.body.readUtf8()).jsonObject

    @Test
    fun updateQuantitySendsDeltaOnly(): Unit = runBlocking {
        routes["GET /households/1/items"] = { ok("[${itemJson(1, "우유", 3.0)}]") }
        repository.syncItems(hh)
        val sent = mutableListOf<JsonObject>()
        routes["PATCH /households/1/items/1"] = { req ->
            sent += bodyOf(req)
            ok(itemJson(1, "우유", 1.0)) // 그사이 다른 가족이 1개 소비
        }
        repository.updateQuantity(hh, 1, -1.0)
        assertEquals(setOf("quantity_delta"), sent.single().keys)
        assertEquals(-1.0, sent.single().getValue("quantity_delta").jsonPrimitive.double, 0.0)
        assertEquals(1.0, cachedQuantities().getValue("우유"), 0.0)
    }

    @Test
    fun patchOfFinishedItemResyncsAndRethrows(): Unit = runBlocking {
        routes["GET /households/1/items"] = { ok("[${itemJson(1, "두부", 2.0)},${itemJson(2, "김치", 1.0)}]") }
        repository.syncItems(hh)
        routes["PATCH /households/1/items/1"] = { itemNotActive() }
        routes["GET /households/1/items"] = { ok("[${itemJson(2, "김치", 1.0)}]") }

        val calls = listOf<suspend () -> Unit>(
            { repository.updateQuantity(hh, 1, 1.0) },
            { repository.moveItem(hh, 1, 11) },
            { repository.updateItem(hh, 1, UpdateItemRequest(quantity = 3.0)) },
        )
        for (call in calls) {
            routes["GET /households/1/items"] = { ok("[${itemJson(1, "두부", 2.0)},${itemJson(2, "김치", 1.0)}]") }
            repository.syncItems(hh)
            routes["GET /households/1/items"] = { ok("[${itemJson(2, "김치", 1.0)}]") }
            val err = runCatching { call() }.exceptionOrNull()
            assertTrue("409 is rethrown: $err", err is retrofit2.HttpException && err.code() == 409)
            assertEquals(setOf("김치"), cachedQuantities().keys)
        }
    }

    @Test
    fun deltaBelowZeroResyncs(): Unit = runBlocking {
        routes["GET /households/1/items"] = { ok("[${itemJson(1, "두부", 2.0)}]") }
        repository.syncItems(hh)
        routes["PATCH /households/1/items/1"] = {
            MockResponse().setResponseCode(422).setHeader("Content-Type", "application/json")
                .setBody("""{"error":{"code":"INVALID_QUANTITY_DELTA","message":"남은 수량보다 많이 뺄 수 없어요."}}""")
        }
        routes["GET /households/1/items"] = { ok("[${itemJson(1, "두부", 1.0)}]") }
        val err = runCatching { repository.updateQuantity(hh, 1, -1.0) }.exceptionOrNull()
        assertTrue(err is retrofit2.HttpException && err.code() == 422)
        assertEquals(1.0, cachedQuantities().getValue("두부"), 0.0)
    }

    @Test
    fun consumeWithDisplayedAmountReturnsStatus(): Unit = runBlocking {
        routes["GET /households/1/items"] = { ok("[${itemJson(1, "우유", 1.0)}]") }
        repository.syncItems(hh)
        val sent = mutableListOf<JsonObject>()
        // 그사이 다른 가족이 묶음을 더해 2개 → 보이던 1개만 소비하고 1개 남음
        routes["POST /households/1/items/1/consume"] = { req ->
            sent += bodyOf(req)
            ok(itemJson(1, "우유", 1.0))
        }
        val status = repository.consumeItem(hh, 1, amount = MinusConsumeAmount.of(1.0))
        assertEquals("ACTIVE", status)
        assertEquals(1.0, sent.single().getValue("amount").jsonPrimitive.double, 0.0)
    }

    @Test
    fun locationSettingsSendsChangedFieldsWithPartialFlag(): Unit = runBlocking {
        val sent = mutableListOf<JsonObject>()
        routes["PATCH /households/1/location-settings"] = { req ->
            sent += bodyOf(req)
            ok("""{"id":1,"name":"우리집","role":"MEMBER","region_name":"서울","preferred_marts":"쿠팡","created_at":"2026-12-15T00:00:00Z"}""")
        }
        val changes = LocationSettingsChanges.of("서울", "이마트", "서울", "쿠팡")
        val info = repository.updateHouseholdLocationSettings(hh, changes.regionName, changes.preferredMarts)
        assertEquals("쿠팡", info.preferredMarts)
        assertEquals(setOf("preferred_marts", "partial"), sent.single().keys)
    }
}
