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
import com.fridge.manager.core.network.NetworkErrorMessages
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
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
 * Phase 149 — 못 먹는 재료 `GET/PUT /menu-preferences`, `요리했어요` 기록 `POST .../menus/{index}/cooked`(201/200·중복 방지 키).
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase149RepositoryTest {

    private val hh = 1L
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
        {"id":42,"household_id":$hh,"recommendation_id":9,"menu_index":2,"menu_title":"두부조림",
         "cooked_by":3,"cooked_by_nickname":"엄마","cooked_at":"2026-12-18T03:00:00Z","already_recorded":$already}
    """.trimIndent()

    @Test
    fun getMenuPreferencesReadsListAndUpdatedAt(): Unit = runBlocking {
        routes["GET /households/1/menu-preferences"] = {
            json(200, """{"avoid_ingredients":["새우","땅콩"],"updated_at":"2026-12-18T03:00:00Z"}""")
        }
        val prefs = repository.getMenuPreferences(hh)
        assertEquals(listOf("새우", "땅콩"), prefs.avoidIngredients)
        assertEquals("2026-12-18T03:00:00Z", prefs.updatedAt)
    }

    @Test
    fun getMenuPreferencesNeverSaved(): Unit = runBlocking {
        routes["GET /households/1/menu-preferences"] = { json(200, """{"avoid_ingredients":[],"updated_at":null}""") }
        val prefs = repository.getMenuPreferences(hh)
        assertTrue(prefs.avoidIngredients.isEmpty())
        assertNull(prefs.updatedAt)
    }

    @Test
    fun putMenuPreferencesSendsListAndReturnsServerCleanedList(): Unit = runBlocking {
        routes["PUT /households/1/menu-preferences"] = {
            json(200, """{"avoid_ingredients":["새우","Milk"],"updated_at":"2026-12-18T03:00:00Z"}""")
        }
        val prefs = repository.updateMenuPreferences(hh, listOf("새우", "Milk"))
        assertEquals(listOf("새우", "Milk"), prefs.avoidIngredients)
        val sent = requests.single { it.first == "PUT /households/1/menu-preferences" }
        assertEquals("""{"avoid_ingredients":["새우","Milk"]}""", sent.third)
    }

    @Test
    fun putMenuPreferences422KeepsValidationMessage(): Unit = runBlocking {
        routes["PUT /households/1/menu-preferences"] = {
            json(
                422,
                """{"detail":[{"type":"too_long","loc":["body","avoid_ingredients"],"msg":"List should have at most 20 items"}]}""",
            )
        }
        val err = runCatching { repository.updateMenuPreferences(hh, listOf("새우")) }.exceptionOrNull() as HttpException
        assertEquals(422, err.code())
        val message = NetworkErrorMessages.userMessage(err, repository.extractErrorBody(err), "x")
        assertEquals("못 먹는 재료는 한 번에 최대 20개까지 보낼 수 있어요.", message)
    }

    @Test
    fun cookedNewRecord201SendsIdempotencyKey(): Unit = runBlocking {
        routes["POST /households/1/menu-recommendations/9/menus/2/cooked"] = { json(201, cookedJson(already = false)) }
        val record = repository.recordMenuCooked(hh, 9, 2, "cook-key-1")
        assertFalse(record.alreadyRecorded)
        assertEquals(42L, record.id)
        assertEquals(2, record.menuIndex)
        assertEquals("두부조림", record.menuTitle)
        val sent = requests.single { it.first == "POST /households/1/menu-recommendations/9/menus/2/cooked" }
        assertEquals("cook-key-1", sent.second)
        // Phase 272: 본문은 `expected_title` 뿐(모르면 빈 객체)
        assertEquals("{}", sent.third)
    }

    // Phase 237: 오래된 추천이 정리되면 서버가 `recommendation_id` 를 `null` 로(또는 빼고) 보낸다 — 요청한 번호로 채운다
    @Test
    fun cookedNullRecommendationIdFallsBackToRequestedId(): Unit = runBlocking {
        routes["POST /households/1/menu-recommendations/9/menus/2/cooked"] = {
            json(200, cookedJson(already = true).replace("\"recommendation_id\":9", "\"recommendation_id\":null"))
        }
        val record = repository.recordMenuCooked(hh, 9, 2, "cook-key-3")
        assertEquals(9L, record.recommendationId)
        assertEquals(42L, record.id)
        assertTrue(record.alreadyRecorded)

        routes["POST /households/1/menu-recommendations/9/menus/2/cooked"] = {
            json(201, cookedJson(already = false).replace("\"recommendation_id\":9,", ""))
        }
        val missing = repository.recordMenuCooked(hh, 9, 2, "cook-key-4")
        assertEquals(9L, missing.recommendationId)
        assertFalse(missing.alreadyRecorded)
    }

    @Test
    fun cookedAlreadyRecorded200IsSuccess(): Unit = runBlocking {
        routes["POST /households/1/menu-recommendations/9/menus/2/cooked"] = {
            json(200, cookedJson(already = true)).setHeader("Idempotent-Replayed", "true")
        }
        val record = repository.recordMenuCooked(hh, 9, 2, "cook-key-2")
        assertTrue(record.alreadyRecorded)
        val first = repository.recordMenuCooked(hh, 9, 2, "cook-key-2")
        assertTrue(first.alreadyRecorded)
        val keys = requests.filter { it.first.endsWith("/cooked") }.map { it.second }
        assertEquals(listOf("cook-key-2", "cook-key-2"), keys)
    }

    @Test
    fun cookedMenuNotFoundThrows(): Unit = runBlocking {
        routes["POST /households/1/menu-recommendations/9/menus/5/cooked"] = {
            json(404, """{"error":{"code":"MENU_NOT_FOUND","message":"menu not found"}}""")
        }
        val err = runCatching { repository.recordMenuCooked(hh, 9, 5, "k") }.exceptionOrNull()
        assertTrue(err is HttpException && err.code() == 404)
    }
}
