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
import com.fridge.manager.core.network.CreateItemRequest
import com.fridge.manager.core.network.CreateShoppingItemRequest
import com.fridge.manager.core.network.NetworkErrorMessages
import com.fridge.manager.domain.item.LotInput
import com.fridge.manager.domain.item.OpenLotInput
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import com.fridge.manager.ui.main.IdempotencyKeyHolder
import com.fridge.manager.ui.main.IdempotencyKeys
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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
import org.junit.Assert.assertNotNull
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
 * Phase 138 — 생성 요청 `Idempotency-Key` 전송·다시 시도 때 같은 키, 카테고리·장소 삭제 `404` 성공, `5xx` 문구.
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase138RepositoryTest {

    private val hh = 1L
    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var repository: FridgeRepository

    private val routes = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    private val keysByRoute = ConcurrentHashMap<String, MutableList<String?>>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val key = "${request.method} ${request.path!!.substringAfter("/api/v1").substringBefore('?')}"
                keysByRoute.getOrPut(key) { CopyOnWriteArrayList() }.add(request.getHeader("Idempotency-Key"))
                return routes[key]?.invoke(request) ?: MockResponse().setResponseCode(404).setBody("{}")
            }
        }
        // 시간 초과 뒤 OkHttp가 localhost의 다른 주소(::1)로 재시도하면 CI에서 연결이 거절되므로 127.0.0.1에만 묶는다
        server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val client = OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(1, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        val api = Retrofit.Builder()
            .baseUrl("http://127.0.0.1:${server.port}/api/v1/")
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

    private fun shoppingJson(id: Long, name: String) = """
        {"id":$id,"household_id":$hh,"name":"$name","category":"DAIRY","quantity":1.0,"unit":"개",
         "is_purchased":false,"created_by":1,"created_at":"2026-12-15T00:00:00Z","updated_at":"2026-12-15T00:00:00Z"}
    """.trimIndent()

    private fun locationJson(id: Long, name: String) =
        """{"id":$id,"household_id":$hh,"parent_id":null,"name":"$name","storage_type":"CUSTOM","full_path":"$name"}"""

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    private fun cachedItemNames(): List<String> = runBlocking {
        repository.observeActiveItems(hh).first().map { it.name }
    }

    @Test
    fun createItemRetryAfterTimeoutReusesSameKey(): Unit = runBlocking {
        val calls = AtomicInteger()
        routes["POST /households/1/items"] = {
            if (calls.incrementAndGet() == 1) {
                // 서버는 저장했지만 응답이 늦어 시간 초과(읽기 제한 1초보다 긴 헤더 지연).
                // NO_RESPONSE는 모의 서버의 연결 스레드를 붙잡아 느린 CI에서 다음 연결이 거절될 수 있어 쓰지 않는다.
                ok(itemJson(7, "우유", 1.0)).setHeadersDelay(3, TimeUnit.SECONDS)
            } else {
                ok(itemJson(7, "우유", 1.0)).setHeader("Idempotent-Replayed", "true")
            }
        }
        val holder = IdempotencyKeyHolder()
        val request = CreateItemRequest(locationId = 10, name = "우유")
        val first = runCatching {
            repository.createItem(hh, request, holder.keyFor(IdempotencyKeys.fingerprint(request)))
        }.exceptionOrNull()
        assertTrue("first attempt times out: $first", first is InterruptedIOException)
        repository.createItem(hh, request, holder.keyFor(IdempotencyKeys.fingerprint(request)))

        val sent = keysByRoute.getValue("POST /households/1/items")
        assertEquals(2, sent.size)
        assertNotNull(sent[0])
        assertTrue(IdempotencyKeys.isValid(sent[0]!!))
        assertEquals("retry sends the same key", sent[0], sent[1])
        assertEquals(listOf("우유"), cachedItemNames())
    }

    @Test
    fun changedRequestGetsNewKey(): Unit = runBlocking {
        routes["POST /households/1/items"] = { ok(itemJson(7, "우유", 1.0)) }
        val holder = IdempotencyKeyHolder()
        val a = CreateItemRequest(locationId = 10, name = "우유")
        val b = a.copy(name = "두유")
        repository.createItem(hh, a, holder.keyFor(IdempotencyKeys.fingerprint(a)))
        repository.createItem(hh, b, holder.keyFor(IdempotencyKeys.fingerprint(b)))
        val sent = keysByRoute.getValue("POST /households/1/items")
        assertTrue(sent[0] != sent[1])
    }

    @Test
    fun otherCreateEndpointsSendKeyAndOmitWhenNull(): Unit = runBlocking {
        routes["POST /households/1/shopping-items"] = { ok(shoppingJson(5, "계란")) }
        routes["POST /households/1/locations"] = { ok(locationJson(20, "베란다")) }
        routes["GET /households/1/locations"] = { ok("[${locationJson(20, "베란다")}]") }
        routes["POST /households/1/items/7/lots"] = { ok(itemJson(7, "우유", 2.0)) }
        routes["POST /households/1/items/7/lots/3/open"] = { ok(itemJson(7, "우유", 2.0)) }

        repository.createShoppingItem(hh, CreateShoppingItemRequest(name = "계란"), "shop-key")
        repository.createLocation(hh, null, "베란다", idempotencyKey = "loc-key")
        repository.addItemLot(hh, 7, LotInput(1.0, null), "lot-key")
        repository.openItemLot(hh, 7, 3, OpenLotInput(1.0, null), "open-key")
        repository.createShoppingItem(hh, CreateShoppingItemRequest(name = "계란"))

        assertEquals(listOf("shop-key", null), keysByRoute.getValue("POST /households/1/shopping-items"))
        assertEquals(listOf("loc-key"), keysByRoute.getValue("POST /households/1/locations"))
        assertEquals(listOf("lot-key"), keysByRoute.getValue("POST /households/1/items/7/lots"))
        assertEquals(listOf("open-key"), keysByRoute.getValue("POST /households/1/items/7/lots/3/open"))
    }

    @Test
    fun inProgressConflictShowsWaitMessage(): Unit = runBlocking {
        routes["POST /households/1/shopping-items"] = {
            MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json")
                .setBody("""{"error":{"code":"IDEMPOTENCY_IN_PROGRESS","message":"in progress"}}""")
        }
        val err = runCatching {
            repository.createShoppingItem(hh, CreateShoppingItemRequest(name = "계란"), "k1")
        }.exceptionOrNull() as HttpException
        val body = repository.extractErrorBody(err)
        assertEquals(
            NetworkErrorMessages.IDEMPOTENCY_IN_PROGRESS,
            NetworkErrorMessages.userMessage(err, body, "장보기 품목 추가 실패", isCreate = true),
        )
    }

    @Test
    fun proxyGatewayErrorsUseServerUnavailableText(): Unit = runBlocking {
        routes["POST /households/1/items"] = { MockResponse().setResponseCode(504).setBody("<html>Gateway Timeout</html>") }
        routes["POST /households/1/shopping-items"] = { MockResponse().setResponseCode(502).setBody("") }
        val createErr = runCatching {
            repository.createItem(hh, CreateItemRequest(locationId = 10, name = "우유"), "k")
        }.exceptionOrNull() as HttpException
        assertEquals(
            NetworkErrorMessages.MAYBE_SAVED,
            NetworkErrorMessages.userMessage(createErr, repository.extractErrorBody(createErr), "품목 등록에 실패했습니다.", isCreate = true),
        )
        val shopErr = runCatching {
            repository.createShoppingItem(hh, CreateShoppingItemRequest(name = "계란"), "k")
        }.exceptionOrNull() as HttpException
        assertEquals(
            NetworkErrorMessages.SERVER_UNAVAILABLE,
            NetworkErrorMessages.userMessage(shopErr, repository.extractErrorBody(shopErr), "x", isCreate = true),
        )
    }

    @Test
    fun deleteCategoryAndLocation404AreSuccessAndResync(): Unit = runBlocking {
        val locationLists = AtomicInteger()
        routes["DELETE /households/1/categories/4"] = { MockResponse().setResponseCode(404).setBody("{}") }
        routes["DELETE /households/1/locations/20"] = { MockResponse().setResponseCode(404).setBody("{}") }
        routes["GET /households/1/items"] = { ok("[]") }
        routes["GET /households/1/locations"] = {
            locationLists.incrementAndGet()
            ok("[${locationJson(10, "냉장고")}]")
        }
        repository.deleteCategory(hh, 4)
        repository.deleteLocation(hh, 20)
        assertEquals("location list is fetched again after 404", 1, locationLists.get())
        assertTrue(keysByRoute.containsKey("GET /households/1/items"))
    }

    @Test
    fun deleteCategoryOtherErrorsStillThrow(): Unit = runBlocking {
        routes["DELETE /households/1/categories/4"] = { MockResponse().setResponseCode(409).setBody("{}") }
        val err = runCatching { repository.deleteCategory(hh, 4) }.exceptionOrNull()
        assertTrue(err is HttpException && err.code() == 409)
        assertNull(keysByRoute["GET /households/1/items"])
    }
}
