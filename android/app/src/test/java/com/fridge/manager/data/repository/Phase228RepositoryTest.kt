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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Phase 228 — 소비·묶음 소비 요청에 중복 방지 키(`Idempotency-Key`)를 그대로 싣고, 키가 없으면 머리글을 보내지 않는다.
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase228RepositoryTest {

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
    fun consumeItemSendsTheActionKeyAndBody(): Unit = runBlocking {
        routes["POST /households/1/items/5/consume"] = { ok(itemJson(5, "우유", 1.0)) }

        val status = repository.consumeItem(hh, 5, amount = 1.0, idempotencyKey = "consume-key-1")

        assertEquals("ACTIVE", status)
        val sent = recorded.single { it.path!!.endsWith("/items/5/consume") }
        assertEquals("POST", sent.method)
        assertEquals("consume-key-1", sent.getHeader("Idempotency-Key"))
        assertEquals(listOf("우유"), cachedNames())
    }

    @Test
    fun consumeItemLotSendsTheActionKey(): Unit = runBlocking {
        routes["POST /households/1/items/5/lots/9/consume"] = { ok(itemJson(5, "우유", 1.0)) }

        repository.consumeItemLot(hh, 5, 9, remainingQuantity = 0.5, idempotencyKey = "lot-key-1")

        val sent = recorded.single { it.path!!.endsWith("/items/5/lots/9/consume") }
        assertEquals("lot-key-1", sent.getHeader("Idempotency-Key"))
    }

    @Test
    fun consumeWithoutKeySendsNoHeader(): Unit = runBlocking {
        routes["POST /households/1/items/5/consume"] = { ok(itemJson(5, "우유", 1.0)) }
        routes["POST /households/1/items/5/lots/9/consume"] = { ok(itemJson(5, "우유", 1.0)) }

        repository.consumeItem(hh, 5)
        repository.consumeItemLot(hh, 5, 9)

        assertEquals(2, recorded.size)
        recorded.forEach { assertNull(it.getHeader("Idempotency-Key")) }
    }

    @Test
    fun twoActionsWithDifferentKeysSendDifferentHeaders(): Unit = runBlocking {
        routes["POST /households/1/items/5/consume"] = { ok(itemJson(5, "우유", 1.0)) }

        repository.consumeItem(hh, 5, amount = 1.0, idempotencyKey = "tap-1")
        repository.consumeItem(hh, 5, amount = 1.0, idempotencyKey = "tap-2")

        assertEquals(listOf("tap-1", "tap-2"), recorded.map { it.getHeader("Idempotency-Key") })
    }
}
