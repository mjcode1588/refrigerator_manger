package com.fridge.manager.data.repository

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.fridge.manager.core.database.AppDatabase
import com.fridge.manager.core.datastore.InMemoryVaultStore
import com.fridge.manager.core.datastore.PendingPurchaseVault
import com.fridge.manager.core.datastore.SecretKeyProvider
import com.fridge.manager.core.datastore.TokenCipher
import com.fridge.manager.core.datastore.TokenStorage
import com.fridge.manager.core.di.AppModule
import com.fridge.manager.core.network.ApiService
import com.fridge.manager.core.network.TokenRefresher
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Phase 84 — 로그인 반쯤 성공(토큰 저장 뒤 `/users/me` 실패), 내보내진 가구 저장 데이터 삭제,
 * 카테고리 목록 동기화의 가구별 변경 번호.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LoginHouseholdCheckAndCategoryGuardTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var tokenStorage: TokenStorage
    private lateinit var repository: FridgeRepository
    private val routes = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    private val logoutBodies = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val key = "${request.method} ${request.path!!.substringAfter("/api/v1").substringBefore('?')}"
                if (key == "POST /auth/logout") {
                    logoutBodies += request.body.readUtf8()
                    return ok("{}")
                }
                return routes[key]?.invoke(request) ?: MockResponse().setResponseCode(404).setBody("{}")
            }
        }
        server.start()
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        tokenStorage = TokenStorage(
            context,
            TokenCipher(object : SecretKeyProvider {
                override fun getOrCreateKey(): SecretKey = key
                override fun deleteKey() = Unit
            }),
        )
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
            tokenStorage = tokenStorage,
            pendingPurchaseVault = PendingPurchaseVault(InMemoryVaultStore()),
            buildLocationTreeUseCase = BuildLocationTreeUseCase(),
            calculateDDayUseCase = CalculateDDayUseCase(),
            tokenRefresher = TokenRefresher(tokenStorage, Provider { api }),
        )
        runBlocking { tokenStorage.clear() }
    }

    @After
    fun tearDown() {
        db.close()
        runCatching { server.shutdown() }
    }

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    private val tokensJson = """{"access_token":"A1","refresh_token":"R1","token_type":"bearer",
        "expires_in":3600,"user":{"id":1,"nickname":"tester"}}"""

    private fun meJson(vararg householdIds: Long) = """{"id":1,"nickname":"tester","households":[${
        householdIds.joinToString(",") { """{"id":$it,"name":"집$it","role":"OWNER"}""" }
    }]}"""

    private fun categoryJson(id: Long, hh: Long, code: String, name: String) =
        """{"id":$id,"household_id":$hh,"code":"$code","name":"$name","sort_order":$id,"is_default":false}"""

    private fun itemJson(id: Long, hh: Long, name: String) = """
        {"id":$id,"household_id":$hh,"location_id":10,"location_path":"냉장고","name":"$name",
         "category":"VEGETABLE","quantity":1.0,"unit":"개","expiry_date":null,"expiry_type":"USE_BY",
         "expiry_state":"NONE","status":"ACTIVE","updated_at":"2026-12-15T00:00:00Z"}
    """.trimIndent()

    private fun cachedCategoryNames(hh: Long): List<String> = runBlocking {
        repository.observeCategories(hh).first().map { it.name }
    }

    @Test
    fun loginWhenHouseholdCheckFails_clearsSessionRevokesTokenAndReportsError(): Unit = runBlocking {
        routes["POST /auth/login"] = { ok(tokensJson) }
        routes["GET /users/me"] = { MockResponse().setResponseCode(500).setBody("{}") }

        val err = runCatching { repository.login("tester", "pw") }.exceptionOrNull()

        assertTrue("error is surfaced: $err", err is AuthApiException)
        assertEquals(FridgeRepository.LOGIN_HOUSEHOLD_CHECK_FAILED_MESSAGE, err!!.message)
        assertNull("no half session is left", tokenStorage.getAccessToken())
        assertNull(tokenStorage.getRefreshToken())
        assertNull(tokenStorage.getCurrentHouseholdId())
        assertEquals("refresh token is revoked best-effort", 1, logoutBodies.size)
        assertTrue(logoutBodies[0].contains("\"R1\""))
    }

    @Test
    fun loginWithHouseholdCheck_selectsFirstHousehold(): Unit = runBlocking {
        routes["POST /auth/login"] = { ok(tokensJson) }
        routes["GET /users/me"] = { ok(meJson(3, 4)) }

        val households = repository.login("tester", "pw")

        assertEquals(listOf(3L, 4L), households.map { it.id })
        assertEquals("A1", tokenStorage.getAccessToken())
        assertEquals(3L, tokenStorage.getCurrentHouseholdId())
        assertTrue(logoutBodies.isEmpty())
    }

    @Test
    fun householdRecheckWithNoHouseholds_clearsStaleSelection(): Unit = runBlocking {
        tokenStorage.saveTokens("A1", "R1", "tester")
        tokenStorage.saveCurrentHouseholdId(9)
        routes["GET /users/me"] = { ok(meJson()) }

        val households = repository.fetchAndSelectHousehold()

        assertTrue(households.isEmpty())
        assertNull("removed household is not kept as current", tokenStorage.getCurrentHouseholdId())
    }

    @Test
    fun forgetHousehold_removesOnlyThatHouseholdsCache(): Unit = runBlocking {
        routes["GET /households/1/items"] = { ok("[${itemJson(1, 1, "두부")}]") }
        routes["GET /households/2/items"] = { ok("[${itemJson(2, 2, "우유")}]") }
        routes["GET /households/1/categories"] = { ok("[${categoryJson(1, 1, "A", "가")}]") }
        routes["GET /households/2/categories"] = { ok("[${categoryJson(2, 2, "B", "나")}]") }
        repository.syncItems(1)
        repository.syncItems(2)
        repository.getCategories(1)
        repository.getCategories(2)

        repository.forgetHousehold(1)

        assertTrue(repository.observeActiveItems(1).first().isEmpty())
        assertTrue(cachedCategoryNames(1).isEmpty())
        assertEquals(listOf("우유"), repository.observeActiveItems(2).first().map { it.name })
        assertEquals(listOf("나"), cachedCategoryNames(2))
    }

    /** 카테고리 목록 GET 을 붙잡아 둔 사이 새 카테고리를 만들면, 늦게 온 예전 목록이 새 카테고리를 지우지 않는다 */
    @Test
    fun staleCategoryListDoesNotRemoveJustCreatedCategory(): Unit = runBlocking {
        routes["GET /households/1/categories"] = { ok("[${categoryJson(1, 1, "A", "채소")}]") }
        repository.getCategories(1)
        assertEquals(listOf("채소"), cachedCategoryNames(1))

        val getArrived = CompletableDeferred<Unit>()
        val releaseStaleGet = CompletableDeferred<Unit>()
        val gets = AtomicInteger()
        routes["GET /households/1/categories"] = {
            if (gets.incrementAndGet() == 1) {
                getArrived.complete(Unit)
                runBlocking { withTimeout(5_000) { releaseStaleGet.await() } }
                ok("[${categoryJson(1, 1, "A", "채소")}]") // 만들기 전 목록
            } else {
                ok("[${categoryJson(1, 1, "A", "채소")},${categoryJson(2, 1, "B", "간식")}]")
            }
        }
        routes["POST /households/1/categories"] = { ok(categoryJson(2, 1, "B", "간식")) }

        val refresh = async(Dispatchers.IO) { repository.getCategories(1) }
        withTimeout(5_000) { getArrived.await() }
        repository.createCategory(1, name = "간식")
        assertEquals("created category is shown right away", listOf("채소", "간식"), cachedCategoryNames(1))

        releaseStaleGet.complete(Unit)
        withTimeout(5_000) { refresh.await() }

        assertEquals(listOf("채소", "간식"), cachedCategoryNames(1))
        assertEquals("stale response is dropped and fetched once more", 2, gets.get())
    }
}
