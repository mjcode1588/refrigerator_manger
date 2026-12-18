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
import com.fridge.manager.domain.model.MenuRating
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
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
 * Phase 164 — 메뉴 평가 `PUT .../menu-recommendations/{rid}/menus/{index}/feedback` 본문(`null` 포함)·
 * 중복 방지 키, 추천 응답 메뉴별 `feedback` 읽기. 실제 `FridgeRepository` + 메모리 Room + MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase164RepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var repository: FridgeRepository
    private val recorded = CopyOnWriteArrayList<Triple<String, String, String?>>()
    private var responder: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(404).setBody("{}") }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.substringAfter("/api/v1")
                recorded.add(Triple("${request.method} $path", request.body.readUtf8(), request.getHeader("Idempotency-Key")))
                return responder(request)
            }
        }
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

    private fun json(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun putSendsRatingAndIdempotencyKey(): Unit = runBlocking {
        responder = { json("""{"menu_title":"김치찌개","rating":"DISLIKE","updated_at":"2026-12-18T00:00:00Z"}""") }
        val saved = repository.setMenuFeedback(3L, 11L, 2, MenuRating.DISLIKE, "fb-key-1")
        assertEquals(MenuRating.DISLIKE, saved)
        val (line, body, key) = recorded.single()
        assertEquals("PUT /households/3/menu-recommendations/11/menus/2/feedback", line)
        assertEquals("""{"rating":"DISLIKE"}""", body)
        assertEquals("fb-key-1", key)
    }

    @Test
    fun clearSendsExplicitNull(): Unit = runBlocking {
        responder = { json("""{"menu_title":"김치찌개","rating":null,"updated_at":"2026-12-18T00:00:00Z"}""") }
        val saved = repository.setMenuFeedback(3L, 11L, 0, null, "fb-key-2")
        assertNull(saved)
        assertEquals("""{"rating":null}""", recorded.single().second)
    }

    @Test
    fun recommendationMenusCarryFeedback(): Unit = runBlocking {
        responder = {
            json(
                """{"id":11,"household_id":3,"model_name":"m","status":"SUCCEEDED","resolved_region":"서울",
                "fridge_only":false,"selected_item_ids":[],"selected_item_names":[],
                "menus":[{"title":"김치찌개","summary":"s","difficulty":"쉬움","recipe_source":"웹","feedback":"LIKE"},
                {"title":"계란국","summary":"s","difficulty":"쉬움","recipe_source":"웹"},
                {"title":"감자볶음","summary":"s","difficulty":"쉬움","recipe_source":"웹","feedback":"MEH"}],
                "usage_summary":{},"created_at":"2026-12-18T00:00:00Z"}""",
            )
        }
        val rec = repository.getMenuRecommendation(3L, 11L)
        assertEquals(MenuRating.LIKE, rec.menus[0].feedback)
        assertNull(rec.menus[1].feedback)
        assertNull(rec.menus[2].feedback)
    }
}
