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
import com.fridge.manager.ui.main.CookedMenuRecordRequest
import com.fridge.manager.ui.main.CookedMenuRef
import com.fridge.manager.ui.main.CookedRecordOnly
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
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
 * Phase 153 — `재료 처리 없이 기록만`은 고정한 가구 경로로 `POST .../menus/{index}/cooked` 를 보낸다(지금 가구와 상관없이).
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase153RepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var repository: FridgeRepository

    private val routes = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    private val requests = CopyOnWriteArrayList<Triple<String, String?, String>>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val key = "${request.method} ${request.path!!.substringAfter("/api/v1").substringBefore('?')}"
                requests.add(Triple(key, request.getHeader("Idempotency-Key"), request.body.readUtf8()))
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

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code)
        .setHeader("Content-Type", "application/json").setBody(body)

    private fun cookedJson(already: Boolean) = """
        {"id":42,"household_id":7,"recommendation_id":9,"menu_index":2,"menu_title":"두부조림",
         "cooked_by":3,"cooked_by_nickname":"엄마","cooked_at":"2026-12-18T03:00:00Z","already_recorded":$already}
    """.trimIndent()

    @Test
    fun recordOnlyPostsToPinnedHouseholdPath(): Unit = runBlocking {
        routes["POST /households/7/menu-recommendations/9/menus/2/cooked"] = { json(201, cookedJson(already = false)) }
        val request = CookedMenuRecordRequest.create(CookedMenuRef(9, 2)) { "record-only-key" }
        val record = CookedRecordOnly.send(7, request, repository::recordMenuCooked)
        assertFalse(record.alreadyRecorded)
        val sent = requests.single()
        assertEquals("POST /households/7/menu-recommendations/9/menus/2/cooked", sent.first)
        assertEquals("record-only-key", sent.second)
        // Phase 272: 본문은 `expected_title` 뿐(모르면 빈 객체)
        assertEquals("{}", sent.third)
    }

    @Test
    fun recordOnlyAlreadyRecordedIsSuccessWithSameKey(): Unit = runBlocking {
        routes["POST /households/7/menu-recommendations/9/menus/2/cooked"] = { json(200, cookedJson(already = true)) }
        val request = CookedMenuRecordRequest.create(CookedMenuRef(9, 2)) { "record-only-key" }
        assertTrue(CookedRecordOnly.send(7, request, repository::recordMenuCooked).alreadyRecorded)
        assertTrue(CookedRecordOnly.send(7, request, repository::recordMenuCooked).alreadyRecorded)
        assertEquals(listOf("record-only-key", "record-only-key"), requests.map { it.second })
        assertTrue(requests.none { it.first.contains("/households/1/") })
    }

    @Test
    fun recordOnlyOtherHouseholdNotFoundThrows404(): Unit = runBlocking {
        val request = CookedMenuRecordRequest.create(CookedMenuRef(9, 2)) { "k" }
        val err = runCatching { CookedRecordOnly.send(8, request, repository::recordMenuCooked) }.exceptionOrNull()
        assertTrue(err is HttpException && err.code() == 404)
        assertEquals("POST /households/8/menu-recommendations/9/menus/2/cooked", requests.single().first)
    }
}
