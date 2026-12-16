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
import com.fridge.manager.core.network.CallTimeoutTag
import com.fridge.manager.core.network.CreateItemRequest
import com.fridge.manager.core.network.CreateShoppingItemRequest
import com.fridge.manager.core.network.PerCallTimeout
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
 * Phase 139 — 재생된 생성 응답(`Idempotent-Replayed: true`)은 넣지 않고 목록을 다시 받음,
 * 사진 올리기만 긴 호출 시간 제한. 실제 `FridgeRepository` + 메모리 Room + MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase139RepositoryTest {

    private val hh = 1L
    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var api: ApiService
    private lateinit var repository: FridgeRepository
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
        // 시간 초과 뒤 OkHttp가 localhost의 다른 주소(::1)로 재시도하면 CI에서 연결이 거절되므로 127.0.0.1에만 묶는다
        server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            // 메인 클라이언트의 45초 대신 짧은 전체 시간 제한으로 흉내 낸다
            .callTimeout(1, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        api = Retrofit.Builder()
            .baseUrl("http://127.0.0.1:${server.port}/api/v1/")
            .callFactory(PerCallTimeout.callFactory(client))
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

    private fun itemJson(id: Long, name: String) = """
        {"id":$id,"household_id":$hh,"location_id":10,"location_path":"냉장고","name":"$name",
         "category":"VEGETABLE","quantity":1.0,"unit":"개","expiry_date":null,"expiry_type":"USE_BY",
         "expiry_state":"NONE","status":"ACTIVE","updated_at":"2026-12-15T00:00:00Z"}
    """.trimIndent()

    private fun shoppingJson(id: Long, name: String) = """
        {"id":$id,"household_id":$hh,"name":"$name","category":"DAIRY","quantity":1.0,"unit":"개",
         "is_purchased":false,"created_by":1,"created_at":"2026-12-15T00:00:00Z","updated_at":"2026-12-15T00:00:00Z"}
    """.trimIndent()

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    private fun shoppingNames(): List<String> = runBlocking { repository.observeShoppingItems(hh).first().map { it.name } }
    private fun itemNames(): List<String> = runBlocking { repository.observeActiveItems(hh).first().map { it.name } }

    @Test
    fun replayedShoppingCreateSyncsListInsteadOfInsertingStaleRow(): Unit = runBlocking {
        val lists = AtomicInteger()
        // 예전 응답의 항목(5)은 그사이 다른 가족이 지웠다
        routes["POST /households/1/shopping-items"] = { ok(shoppingJson(5, "계란")).setHeader("Idempotent-Replayed", "true") }
        routes["GET /households/1/shopping-items"] = {
            lists.incrementAndGet()
            ok("[${shoppingJson(6, "우유")}]")
        }
        repository.createShoppingItem(hh, CreateShoppingItemRequest(name = "계란"), "k1")
        assertEquals(1, lists.get())
        assertEquals("no phantom row from the replayed response", listOf("우유"), shoppingNames())
    }

    @Test
    fun freshShoppingCreateInsertsResponseWithoutListFetch(): Unit = runBlocking {
        val lists = AtomicInteger()
        routes["POST /households/1/shopping-items"] = { ok(shoppingJson(5, "계란")) }
        routes["GET /households/1/shopping-items"] = {
            lists.incrementAndGet()
            ok("[]")
        }
        repository.createShoppingItem(hh, CreateShoppingItemRequest(name = "계란"), "k1")
        assertEquals(0, lists.get())
        assertEquals(listOf("계란"), shoppingNames())
    }

    @Test
    fun replayedItemCreateSyncsItems(): Unit = runBlocking {
        routes["POST /households/1/items"] = { ok(itemJson(7, "두부")).setHeader("Idempotent-Replayed", "true") }
        routes["GET /households/1/items"] = { ok("[]") }
        repository.createItem(hh, CreateItemRequest(locationId = 10, name = "두부"), "k1")
        assertTrue("deleted item from replayed response is not shown", itemNames().isEmpty())
    }

    @Test
    fun replayedItemCreateFallsBackToResponseWhenSyncFails(): Unit = runBlocking {
        routes["POST /households/1/items"] = { ok(itemJson(7, "두부")).setHeader("Idempotent-Replayed", "true") }
        routes["GET /households/1/items"] = { MockResponse().setResponseCode(503).setBody("") }
        repository.createItem(hh, CreateItemRequest(locationId = 10, name = "두부"), "k1")
        assertEquals(listOf("두부"), itemNames())
    }

    @Test
    fun taggedUploadOutlivesClientCallTimeout(): Unit = runBlocking {
        routes["PUT /upload"] = { MockResponse().setResponseCode(200).setBodyDelay(1500, TimeUnit.MILLISECONDS).setBody("") }
        routes["GET /health"] = {
            MockResponse().setResponseCode(200).setBodyDelay(1500, TimeUnit.MILLISECONDS)
                .setHeader("Content-Type", "application/json").setBody("""{"status":"ok"}""")
        }
        val body = ByteArray(16).toRequestBody("image/webp".toMediaType())
        // 업로드는 늘린 시간 제한(여기서는 5초) 안에 끝난다
        api.uploadMediaBytes("http://127.0.0.1:${server.port}/api/v1/upload", body, CallTimeoutTag(5))
        // 태그 없는 요청은 클라이언트 전체 시간 제한(1초)에 걸린다
        val err = runCatching { api.getHealth() }.exceptionOrNull()
        assertTrue("untagged call times out: $err", err is IOException)
    }
}
