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
import com.fridge.manager.ui.main.StatsMonthNavigation
import java.time.YearMonth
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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Phase 155 — 월간 리포트 지난 달은 `GET .../items/stats?month=YYYY-MM` 으로 묻고, 이번 달은 `month` 없이 묻는다.
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase155RepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var repository: FridgeRepository

    private val routes = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    private val requests = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val key = "${request.method} ${request.path!!.substringAfter("/api/v1").substringBefore('?')}"
                requests.add(request.requestUrl!!.query.orEmpty().let { q -> "$key?$q" })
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

    @Test
    fun pastMonthStatsRequestCarriesMonthParam(): Unit = runBlocking {
        routes["GET /households/7/items/stats"] = { req ->
            val month = req.requestUrl!!.queryParameter("month") ?: "2026-12"
            json(200, """{"month":"$month","consumed_count":4,"discarded_count":1,"consumption_rate_percent":80}""")
        }
        val month = StatsMonthNavigation.queryParam(YearMonth.of(2026, 11))
        val stats = repository.getMonthlyItemStats(7L, month)
        assertEquals("2026-11", stats.month)
        assertEquals(4, stats.consumedCount)
        assertEquals("GET /households/7/items/stats?month=2026-11", requests.single())
    }

    @Test
    fun currentMonthStatsRequestHasNoMonthParam(): Unit = runBlocking {
        routes["GET /households/7/items/stats"] = { req ->
            assertNull(req.requestUrl!!.queryParameter("month"))
            json(200, """{"month":"2026-12","consumed_count":0,"discarded_count":0}""")
        }
        val stats = repository.getMonthlyItemStats(7L)
        assertEquals("2026-12", stats.month)
        assertNull(stats.consumptionRatePercent)
        assertEquals("GET /households/7/items/stats?", requests.single())
    }
}
