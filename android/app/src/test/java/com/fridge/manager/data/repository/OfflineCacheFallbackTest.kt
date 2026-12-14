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
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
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

/**
 * Phase 43 — 네트워크 오프라인/지연 상황의 Room 캐시 폴백 검증.
 *
 * 실제 `FridgeRepository` + 실제 Room(메모리 DB) + 앱과 같은 Retrofit/Json 설정을 쓰고,
 * 서버는 MockWebServer 로 끊김·지연·오류를 흉내 냅니다.
 * 계약: 동기화가 어떤 식으로 실패해도 이미 받아 둔 캐시는 지워지지 않고 화면 Flow 로 계속 나온다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OfflineCacheFallbackTest {

    private val hh = 1L
    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var repository: FridgeRepository

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        // 테스트가 오래 걸리지 않도록 타임아웃만 짧게 둔다 (운영: connect 12초 / read 30초)
        val client = OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(500, TimeUnit.MILLISECONDS)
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

    // ------------------------------------------------------------------
    // 응답 본문
    // ------------------------------------------------------------------

    private fun itemJson(id: Long, name: String, quantity: Double = 1.0) = """
        {"id":$id,"household_id":$hh,"location_id":10,"location_path":"냉장고 > 냉장실","name":"$name",
         "category":"VEGETABLE","quantity":$quantity,"unit":"개","expiry_date":null,"expiry_type":"USE_BY",
         "expiry_state":"NONE","status":"ACTIVE","updated_at":"2026-12-14T00:00:00Z"}
    """.trimIndent()

    private fun itemsJson(vararg items: String) = items.joinToString(",", "[", "]")

    private val locationsJson = """
        [{"id":10,"household_id":$hh,"parent_id":null,"name":"냉장고","storage_type":"FRIDGE","full_path":"냉장고"},
         {"id":11,"household_id":$hh,"parent_id":10,"name":"냉장실","storage_type":"FRIDGE","depth":1,"full_path":"냉장고 > 냉장실"}]
    """.trimIndent()

    private val shoppingJson = """
        [{"id":5,"household_id":$hh,"name":"우유","category":"DAIRY","quantity":1.0,"unit":"개","is_purchased":false,
          "created_by":1,"created_at":"2026-12-14T00:00:00Z","updated_at":"2026-12-14T00:00:00Z"}]
    """.trimIndent()

    private val categoriesJson = """
        [{"id":1,"household_id":$hh,"code":"VEGETABLE","name":"채소","sort_order":1,"is_default":true}]
    """.trimIndent()

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    private fun cachedItemNames(): List<String> = runBlocking {
        repository.observeActiveItems(hh).first().map { it.name }
    }

    private fun seedItems() = runBlocking {
        server.enqueue(ok(itemsJson(itemJson(1, "두부"), itemJson(2, "김치", 2.0))))
        repository.syncItems(hh)
        assertEquals(listOf("두부", "김치"), cachedItemNames())
    }

    private inline fun <reified T : Throwable> assertFailsWith(block: () -> Unit): T {
        try {
            block()
        } catch (err: Throwable) {
            if (err is T) return err
            throw AssertionError("Expected ${T::class.simpleName} but got $err", err)
        }
        fail("Expected ${T::class.simpleName} but nothing was thrown")
        throw IllegalStateException()
    }

    // ------------------------------------------------------------------
    // 오프라인 (서버에 닿지 않음)
    // ------------------------------------------------------------------

    @Test
    fun serverUnreachable_syncFails_butCachedItemsRemain() {
        seedItems()
        server.shutdown()

        assertFailsWith<IOException> { runBlocking { repository.syncItems(hh) } }

        assertEquals(listOf("두부", "김치"), cachedItemNames())
    }

    @Test
    fun serverUnreachable_allCachedListsRemainObservable() = runBlocking {
        server.enqueue(ok(locationsJson))
        server.enqueue(ok(itemsJson(itemJson(1, "두부"))))
        server.enqueue(ok(shoppingJson))
        server.enqueue(ok(categoriesJson))
        repository.syncLocations(hh)
        repository.syncItems(hh)
        repository.getShoppingItems(hh)
        repository.getCategories(hh)
        server.shutdown()

        assertFailsWith<IOException> { runBlocking { repository.syncLocations(hh) } }
        assertFailsWith<IOException> { runBlocking { repository.getShoppingItems(hh) } }
        assertFailsWith<IOException> { runBlocking { repository.getCategories(hh) } }

        assertEquals(listOf("냉장고", "냉장실"), repository.observeFlatLocations(hh).first().map { it.name })
        assertEquals(listOf("냉장고"), repository.observeLocationTree(hh).first().map { it.name })
        assertEquals(listOf("두부"), repository.observeActiveItems(hh).first().map { it.name })
        assertEquals(listOf("우유"), repository.observeShoppingItems(hh).first().map { it.name })
        assertEquals(listOf("채소"), repository.observeCategories(hh).first().map { it.name })
    }

    @Test
    fun coldStartOffline_emptyCacheEmitsEmptyListsInsteadOfFailing() = runBlocking {
        server.shutdown()

        assertFailsWith<IOException> { runBlocking { repository.syncItems(hh) } }

        assertTrue(repository.observeActiveItems(hh).first().isEmpty())
        assertTrue(repository.observeFlatLocations(hh).first().isEmpty())
        assertTrue(repository.observeShoppingItems(hh).first().isEmpty())
    }

    // ------------------------------------------------------------------
    // 지연·중간 끊김
    // ------------------------------------------------------------------

    @Test
    fun slowResponse_timesOut_andCacheIsKept() {
        seedItems()
        server.enqueue(ok(itemsJson(itemJson(9, "지연 응답"))).setHeadersDelay(1, TimeUnit.SECONDS))

        assertFailsWith<SocketTimeoutException> { runBlocking { repository.syncItems(hh) } }

        assertEquals(listOf("두부", "김치"), cachedItemNames())
    }

    @Test
    fun connectionDroppedMidBody_cacheIsKept() {
        seedItems()
        server.enqueue(
            ok(itemsJson(itemJson(9, "끊긴 응답"), itemJson(8, "끊긴 응답2")))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )

        assertFailsWith<Exception> { runBlocking { repository.syncItems(hh) } }

        assertEquals(listOf("두부", "김치"), cachedItemNames())
    }

    // ------------------------------------------------------------------
    // 서버 오류·깨진 응답
    // ------------------------------------------------------------------

    @Test
    fun serverError_cacheIsKept() {
        seedItems()
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"MAINTENANCE","message":"점검 중"}}"""))

        val err = assertFailsWith<HttpException> { runBlocking { repository.syncItems(hh) } }

        assertEquals(503, err.code())
        assertEquals(listOf("두부", "김치"), cachedItemNames())
    }

    @Test
    fun malformedBody_cacheIsKept() {
        seedItems()
        // 필수 필드(name 등)가 빠진 응답: 파싱 단계에서 실패해야 하고, 캐시 교체는 시작되지 않아야 한다
        server.enqueue(ok("""[{"id":9,"household_id":$hh}]"""))

        assertFailsWith<Exception> { runBlocking { repository.syncItems(hh) } }

        assertEquals(listOf("두부", "김치"), cachedItemNames())
    }

    // ------------------------------------------------------------------
    // 오프라인 중 변경 시도, 복구
    // ------------------------------------------------------------------

    @Test
    fun offlineMutation_fails_andCachedValueIsUnchanged() = runBlocking {
        seedItems()
        server.shutdown()

        assertFailsWith<IOException> { runBlocking { repository.updateQuantity(hh, itemId = 2, newQuantity = 0.5) } }

        val kimchi = repository.observeActiveItems(hh).first().single { it.id == 2L }
        assertEquals(2.0, kimchi.quantity, 0.0)
    }

    @Test
    fun afterFailure_nextSuccessfulSyncReplacesCache() {
        seedItems()
        server.enqueue(MockResponse().setResponseCode(500))
        assertFailsWith<HttpException> { runBlocking { repository.syncItems(hh) } }
        assertEquals(listOf("두부", "김치"), cachedItemNames())

        // 서버 복구: 김치는 다 먹어서 빠지고 대파가 새로 들어옴
        server.enqueue(ok(itemsJson(itemJson(1, "두부"), itemJson(3, "대파"))))
        runBlocking { repository.syncItems(hh) }

        assertEquals(listOf("두부", "대파"), cachedItemNames())
    }

    @Test
    fun failedSyncOfOneHousehold_doesNotTouchAnotherHouseholdsCache() = runBlocking {
        seedItems()
        val other = 2L
        server.enqueue(ok("""[${itemJson(50, "별장 사과").replace("\"household_id\":$hh", "\"household_id\":$other")}]"""))
        repository.syncItems(other)
        server.shutdown()

        assertFailsWith<IOException> { runBlocking { repository.syncItems(other) } }

        assertEquals(listOf("두부", "김치"), cachedItemNames())
        assertEquals(listOf("별장 사과"), repository.observeActiveItems(other).first().map { it.name })
    }

    // ------------------------------------------------------------------
    // Phase 53: 자정이 지나면 캐시 품목의 D-day 를 새 날짜로 다시 계산
    // ------------------------------------------------------------------

    @Test
    fun cachedItemDDay_isRecalculatedForGivenToday() = runBlocking {
        server.enqueue(ok(itemsJson(itemJson(1, "두부").replace("\"expiry_date\":null", "\"expiry_date\":\"2026-12-15\""))))
        repository.syncItems(hh)

        val before = repository.observeActiveItems(hh, alertDays = 3, today = LocalDate.of(2026, 12, 14)).first().single()
        val after = repository.observeActiveItems(hh, alertDays = 3, today = LocalDate.of(2026, 12, 15)).first().single()

        assertEquals(1, before.dDay)
        assertEquals(ExpiryState.EXPIRING_SOON, before.expiryState)
        assertEquals(0, after.dDay)
        assertEquals(ExpiryState.TODAY, after.expiryState)
    }
}
