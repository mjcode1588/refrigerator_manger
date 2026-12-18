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
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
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
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Phase 154 — 되돌리기(`POST .../restore`, 처리한 가구·중복 방지 키·목록 다시 받기)와 잘못 등록 삭제(`DELETE`, 기기 목록에서 제거).
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase154RepositoryTest {

    private val hh = 1L
    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var repository: FridgeRepository
    private val routes = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    private val recorded = CopyOnWriteArrayList<RecordedRequest>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recorded += request
                val key = "${request.method} ${request.path!!.substringAfter("/api/v1").substringBefore('?')}"
                return routes[key]?.invoke(request) ?: MockResponse().setResponseCode(404).setBody("{}")
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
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

    private fun itemJson(id: Long, name: String, quantity: Double, status: String = "ACTIVE") = """
        {"id":$id,"household_id":$hh,"location_id":10,"location_path":"냉장고","name":"$name",
         "category":"DAIRY","quantity":$quantity,"unit":"개","expiry_date":null,"expiry_type":"USE_BY",
         "expiry_state":"NONE","status":"$status","updated_at":"2026-12-18T00:00:00Z"}
    """.trimIndent()

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    private fun cachedNames(): List<String> = runBlocking {
        repository.observeActiveItems(hh).first().map { it.name }
    }

    @Test
    fun restoreSendsKeyToCapturedHouseholdAndResyncs(): Unit = runBlocking {
        routes["GET /households/1/items"] = { ok("[]") }
        repository.syncItems(hh)
        assertTrue(cachedNames().isEmpty())
        routes["POST /households/1/items/5/restore"] = { ok(itemJson(5, "우유", 2.0)) }
        routes["GET /households/1/items"] = { ok("[${itemJson(5, "우유", 2.0)}]") }

        repository.restoreItem(hh, 5, "restore-key-1")

        val restore = recorded.single { it.path!!.endsWith("/items/5/restore") }
        assertEquals("POST", restore.method)
        assertEquals("/api/v1/households/1/items/5/restore", restore.path)
        assertEquals("restore-key-1", restore.getHeader("Idempotency-Key"))
        // 되돌린 뒤 목록 다시 받기
        val lastGet = recorded.last()
        assertEquals("GET", lastGet.method)
        assertEquals(listOf("우유"), cachedNames())
    }

    @Test
    fun restoreNotRestorableThrowsAndResyncs(): Unit = runBlocking {
        routes["POST /households/1/items/5/restore"] = {
            MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json")
                .setBody("""{"error":{"code":"ITEM_NOT_RESTORABLE","message":"끝낸 지 24시간이 지나 되돌릴 수 없습니다."}}""")
        }
        routes["GET /households/1/items"] = { ok("[]") }
        try {
            repository.restoreItem(hh, 5, "k")
            fail("expected 409")
        } catch (err: HttpException) {
            assertEquals(409, err.code())
        }
        assertTrue(recorded.any { it.method == "GET" && it.path!!.contains("/households/1/items") })
    }

    @Test
    fun deleteRemovesFromRoom(): Unit = runBlocking {
        routes["GET /households/1/items"] = { ok("[${itemJson(5, "우유", 1.0)},${itemJson(6, "두부", 1.0)}]") }
        repository.syncItems(hh)
        assertEquals(setOf("우유", "두부"), cachedNames().toSet())
        routes["DELETE /households/1/items/5"] = { ok("""{"status":"ok"}""") }

        repository.deleteItem(hh, 5)

        assertEquals("DELETE", recorded.last().method)
        assertEquals(listOf("두부"), cachedNames())
    }

    @Test
    fun deleteAlreadyGoneIsSuccessButForbiddenThrows(): Unit = runBlocking {
        routes["GET /households/1/items"] = { ok("[${itemJson(5, "우유", 1.0)}]") }
        repository.syncItems(hh)
        // 404(이미 지워짐)는 성공으로 보고 기기 목록에서도 지운다
        repository.deleteItem(hh, 5)
        assertTrue(cachedNames().isEmpty())

        routes["GET /households/1/items"] = { ok("[${itemJson(6, "두부", 1.0)}]") }
        repository.syncItems(hh)
        routes["DELETE /households/1/items/6"] = { MockResponse().setResponseCode(403).setBody("{}") }
        try {
            repository.deleteItem(hh, 6)
            fail("expected 403")
        } catch (err: HttpException) {
            assertEquals(403, err.code())
        }
        assertEquals(listOf("두부"), cachedNames())
    }
}
