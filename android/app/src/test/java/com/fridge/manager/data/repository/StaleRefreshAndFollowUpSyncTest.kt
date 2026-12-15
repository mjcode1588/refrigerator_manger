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
import com.fridge.manager.core.network.CreateShoppingItemRequest
import com.fridge.manager.core.network.MoveShoppingItemEntryDto
import com.fridge.manager.core.network.UpdateLocationRequest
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
 * Phase 69 — 늦은 새로고침 응답·성공 후 동기화 실패 검증.
 *
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer(요청마다 응답을 정하는 Dispatcher).
 * 계약: 요청을 보낸 뒤 끝난 변경은 늦은 목록 응답으로 되돌아가지 않고,
 * 서버가 성공한 변경은 뒤따르는 동기화가 실패해도 성공이며 Room 에 반영돼 있다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StaleRefreshAndFollowUpSyncTest {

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

    private fun shoppingJson(id: Long, name: String, purchased: Boolean = false) = """
        {"id":$id,"household_id":$hh,"name":"$name","category":"DAIRY","quantity":1.0,"unit":"개",
         "is_purchased":$purchased,"created_by":1,"created_at":"2026-12-15T00:00:00Z","updated_at":"2026-12-15T00:00:00Z"}
    """.trimIndent()

    private fun locationJson(id: Long, name: String) =
        """{"id":$id,"household_id":$hh,"parent_id":null,"name":"$name","storage_type":"CUSTOM","full_path":"$name"}"""

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    /** 응답 없이 연결을 끊어 IOException 을 낸다 */
    private fun disconnect() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)

    private fun cachedQuantities(): Map<String, Double> = runBlocking {
        repository.observeActiveItems(hh).first().associate { it.name to it.quantity }
    }

    private fun cachedShoppingNames(): List<String> = runBlocking {
        repository.observeShoppingItems(hh).first().map { it.name }
    }

    private fun cachedLocationNames(): List<String> = runBlocking {
        repository.observeFlatLocations(hh).first().map { it.name }
    }

    /** 새로고침 GET 을 붙잡아 둔 사이 소비가 끝나면, 늦게 온 예전 목록으로 되돌리지 않는다 */
    @Test
    fun staleItemListDoesNotRevertConsumeThatFinishedAfterRequest(): Unit = runBlocking {
        routes["GET /households/1/items"] = { ok("[${itemJson(1, "두부", 3.0)}]") }
        repository.syncItems(hh)
        assertEquals(3.0, cachedQuantities().getValue("두부"), 0.0)

        val getArrived = CompletableDeferred<Unit>()
        val releaseStaleGet = CompletableDeferred<Unit>()
        val gets = AtomicInteger()
        routes["GET /households/1/items"] = {
            if (gets.incrementAndGet() == 1) {
                getArrived.complete(Unit)
                runBlocking { withTimeout(5_000) { releaseStaleGet.await() } }
                ok("[${itemJson(1, "두부", 3.0)}]") // 소비 전 상태
            } else {
                ok("[${itemJson(1, "두부", 1.0)}]")
            }
        }
        routes["POST /households/1/items/1/consume"] = { ok(itemJson(1, "두부", 1.0)) }

        val refresh = async(Dispatchers.IO) { repository.syncItems(hh) }
        withTimeout(5_000) { getArrived.await() }
        repository.consumeItem(hh, 1, amount = 2.0)
        assertEquals(1.0, cachedQuantities().getValue("두부"), 0.0)

        releaseStaleGet.complete(Unit)
        withTimeout(5_000) { refresh.await() }

        assertEquals(1.0, cachedQuantities().getValue("두부"), 0.0)
        assertEquals("늦은 응답을 버리고 한 번 더 받는다", 2, gets.get())
    }

    /** Phase 78: 다른 가족이 먼저 끝낸 품목에 소비하면 409 를 그대로 던지되, 목록을 다시 받아 화면에서 사라지게 한다 */
    @Test
    fun consumeOfItemFinishedElsewhereRefreshesListAndRethrows(): Unit = runBlocking {
        routes["GET /households/1/items"] = { ok("[${itemJson(1, "두부", 3.0)},${itemJson(2, "우유", 1.0)}]") }
        repository.syncItems(hh)
        assertEquals(setOf("두부", "우유"), cachedQuantities().keys)

        routes["POST /households/1/items/1/consume"] = {
            MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json")
                .setBody("""{"error":{"code":"ITEM_NOT_ACTIVE","message":"이미 소비되었거나 폐기된 품목입니다."}}""")
        }
        routes["GET /households/1/items"] = { ok("[${itemJson(2, "우유", 1.0)}]") }

        val err = runCatching { repository.consumeItem(hh, 1) }.exceptionOrNull()
        assertTrue("409 is rethrown: $err", err is retrofit2.HttpException && err.code() == 409)
        assertEquals(
            "error body is still readable for the message",
            "이미 소비되었거나 폐기된 품목입니다.",
            repository.extractErrorMessage(err as retrofit2.HttpException),
        )
        assertEquals(setOf("우유"), cachedQuantities().keys)
    }

    /** `냉장고에 넣기` 뒤 목록 동기화가 끊겨도 성공으로 끝나고, 입고한 장보기 항목은 기기에서도 지워진다 */
    @Test
    fun moveToInventorySucceedsWhenFollowUpSyncFails(): Unit = runBlocking {
        routes["GET /households/1/shopping-items"] = {
            ok("[${shoppingJson(5, "우유", purchased = true)},${shoppingJson(6, "두부")}]")
        }
        repository.getShoppingItems(hh)

        routes["POST /households/1/shopping-items/move-to-inventory"] = {
            ok("""{"moved_count":1,"created_item_ids":[40]}""")
        }
        routes["GET /households/1/items"] = { disconnect() }
        routes["GET /households/1/shopping-items"] = { disconnect() }

        val res = repository.moveShoppingItemsToInventory(
            hh,
            listOf(MoveShoppingItemEntryDto(shoppingItemId = 5, locationId = 10)),
        )

        assertEquals(1, res.movedCount)
        assertEquals(listOf("두부"), cachedShoppingNames())
    }

    /** 장보기 추가는 응답을 바로 Room 에 넣으므로 뒤따르는 목록 새로고침이 실패해도 항목이 남는다 */
    @Test
    fun createdShoppingItemIsCachedEvenIfListRefreshFails(): Unit = runBlocking {
        routes["POST /households/1/shopping-items"] = { ok(shoppingJson(7, "계란")) }
        routes["GET /households/1/shopping-items"] = { disconnect() }

        val created = repository.createShoppingItem(
            hh,
            CreateShoppingItemRequest(name = "계란", category = "DAIRY", quantity = 1.0, unit = "개"),
        )
        assertEquals(7L, created.id)
        assertTrue(runCatching { repository.getShoppingItems(hh) }.isFailure)

        assertEquals(listOf("계란"), cachedShoppingNames())
    }

    /** 보관 장소 추가·수정·삭제는 서버 성공 뒤 동기화가 실패해도 예외를 던지지 않는다 */
    @Test
    fun locationChangesSucceedWhenFollowUpSyncFails(): Unit = runBlocking {
        routes["GET /households/1/locations"] = { disconnect() }
        routes["GET /households/1/items"] = { disconnect() }
        routes["POST /households/1/locations"] = { ok(locationJson(20, "김치냉장고")) }
        routes["PATCH /households/1/locations/20"] = { ok(locationJson(20, "김치 냉장고")) }
        routes["DELETE /households/1/locations/20"] = { MockResponse().setResponseCode(204) }

        repository.createLocation(hh, parentId = null, name = "김치냉장고")
        assertEquals(listOf("김치냉장고"), cachedLocationNames())

        repository.updateLocation(hh, 20, UpdateLocationRequest(name = "김치 냉장고"))
        assertEquals(listOf("김치 냉장고"), cachedLocationNames())

        repository.deleteLocation(hh, 20)
    }
}
