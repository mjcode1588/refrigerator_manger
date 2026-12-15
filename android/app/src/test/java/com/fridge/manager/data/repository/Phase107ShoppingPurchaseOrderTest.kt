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
import java.net.UnknownHostException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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
 * Phase 107 — 장보기 체크는 기기에 바로 반영하고 서버 보내기만 품목별로 차례대로, 대기 체크 보내기도 같은 차례.
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer. 첫 PATCH 를 [gate] 로 붙잡아 느린 네트워크를 흉내 낸다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase107ShoppingPurchaseOrderTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var repository: FridgeRepository

    /** 서버에 닿은 PATCH 의 is_purchased 값(닿은 순서) */
    private val patches = Collections.synchronizedList(mutableListOf<Boolean>())

    /** 첫 PATCH 를 붙잡아 두는 문. null 이면 바로 응답 */
    @Volatile
    private var gate: CountDownLatch? = null

    /** 첫 PATCH 응답 코드(200 이면 보낸 값으로 응답) */
    @Volatile
    private var firstPatchCode = 200

    @Volatile
    private var offline = false

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.substringAfter("/api/v1").substringBefore('?')
                if (request.method == "GET" && path == "/households/1/shopping-items") {
                    return ok("[${shoppingJson(5, purchased = false)}]")
                }
                if (request.method == "PATCH" && path == "/households/1/shopping-items/5") {
                    val purchased = request.body.readUtf8().contains("\"is_purchased\":true")
                    val index = synchronized(patches) { patches += purchased; patches.size }
                    if (index == 1) {
                        gate?.await(5, TimeUnit.SECONDS)
                        if (firstPatchCode != 200) {
                            return MockResponse().setResponseCode(firstPatchCode).setBody("{}")
                        }
                    }
                    return ok(shoppingJson(5, purchased))
                }
                return MockResponse().setResponseCode(404).setBody("{}")
            }
        }
        server.start()
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (offline) throw UnknownHostException("offline")
                chain.proceed(chain.request())
            }
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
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
        runBlocking { repository.getShoppingItems(1) }
    }

    @After
    fun tearDown() {
        gate?.countDown()
        db.close()
        runCatching { server.shutdown() }
    }

    private fun shoppingJson(id: Long, purchased: Boolean) = """
        {"id":$id,"household_id":1,"name":"우유","category":"DAIRY","quantity":1.0,"unit":"개",
         "is_purchased":$purchased,"created_by":1,"created_at":"2026-12-15T00:00:00Z","updated_at":"2026-12-15T00:00:00Z"}
    """.trimIndent()

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    private suspend fun row() = db.shoppingItemDao().getById(5)

    private suspend fun awaitPatches(count: Int) = withTimeout(5_000) {
        while (patches.size < count) delay(10)
    }

    private suspend fun awaitRow(purchased: Boolean) = withTimeout(5_000) {
        while (row()?.isPurchased != purchased) delay(10)
    }

    private fun kotlinx.coroutines.CoroutineScope.tap(shown: Boolean): Deferred<Result<ShoppingPurchaseResult>> =
        async(Dispatchers.IO) { runCatching { repository.toggleShoppingItemPurchased(1, 5, shownPurchased = shown) } }

    /** 첫 요청이 느려도 두 번째 탭은 기기(화면)에 바로 보이고, 서버에는 누른 순서대로 간다 */
    @Test
    fun secondTapShowsImmediatelyWhileFirstRequestIsSlow(): Unit = runBlocking {
        gate = CountDownLatch(1)
        val first = tap(shown = false)
        awaitPatches(1)
        assertTrue(row()!!.isPurchased)

        // 화면은 아직 미체크로 그려졌어도 기기 최신 상태(체크)의 반대인 해제를 보낸다
        val second = tap(shown = false)
        awaitRow(purchased = false)
        assertEquals("앞 요청이 끝나기 전에는 보내지 않는다", listOf(true), patches.toList())

        gate!!.countDown()
        withTimeout(5_000) {
            assertEquals(ShoppingPurchaseResult.SYNCED, first.await().getOrThrow())
            assertEquals(ShoppingPurchaseResult.SYNCED, second.await().getOrThrow())
        }
        assertEquals(listOf(true, false), patches.toList())
        assertFalse(row()!!.isPurchased)
        assertNull(row()!!.pendingPurchased)
    }

    /** 세 번 연타: 각 요청은 누를 때 정한 값(체크·해제·체크)을 보내고 마지막 값이 남는다 */
    @Test
    fun rapidTapsSendValuesDecidedAtTapTime(): Unit = runBlocking {
        gate = CountDownLatch(1)
        val first = tap(shown = false)
        awaitPatches(1)
        val second = tap(shown = false)
        awaitRow(purchased = false)
        val third = tap(shown = false)
        awaitRow(purchased = true)

        gate!!.countDown()
        withTimeout(5_000) { listOf(first, second, third).forEach { it.await().getOrThrow() } }

        assertEquals(listOf(true, false, true), patches.toList())
        assertTrue(row()!!.isPurchased)
        assertNull(row()!!.pendingPurchased)
    }

    /** 첫 요청이 거절돼도 두 번째 탭이 남긴 값은 되돌리지 않는다 */
    @Test
    fun firstRejectionDoesNotOverwriteSecondTap(): Unit = runBlocking {
        gate = CountDownLatch(1)
        firstPatchCode = 500
        val first = tap(shown = false)
        awaitPatches(1)
        val second = tap(shown = false)
        awaitRow(purchased = false)

        gate!!.countDown()
        val firstErr = withTimeout(5_000) { first.await().exceptionOrNull() }
        assertTrue("첫 요청은 거절: $firstErr", firstErr is HttpException)
        withTimeout(5_000) { assertEquals(ShoppingPurchaseResult.SYNCED, second.await().getOrThrow()) }

        assertEquals(listOf(true, false), patches.toList())
        assertFalse(row()!!.isPurchased)
        assertNull(row()!!.pendingPurchased)
    }

    /** 대기 체크를 보내는 중 사용자가 체크를 풀면, 해제는 그 전송이 끝난 뒤에 간다(순서 뒤바뀜 없음) */
    @Test
    fun userToggleWaitsForInFlightPendingFlush(): Unit = runBlocking {
        offline = true
        assertEquals(ShoppingPurchaseResult.QUEUED, repository.setShoppingItemPurchased(1, 5, true))
        offline = false
        gate = CountDownLatch(1)

        val flush = async(Dispatchers.IO) { repository.flushPendingShoppingPurchasesForAllHouseholds() }
        awaitPatches(1)
        val uncheck = tap(shown = true)
        awaitRow(purchased = false)
        delay(100)
        assertEquals("대기 체크 전송이 끝나기 전에는 해제를 보내지 않는다", listOf(true), patches.toList())

        gate!!.countDown()
        withTimeout(5_000) {
            flush.await() // 끝난 때 남은 건수에는 아직 보내는 중인 해제가 들어갈 수 있다
            assertEquals(ShoppingPurchaseResult.SYNCED, uncheck.await().getOrThrow())
        }
        assertEquals(listOf(true, false), patches.toList())
        assertEquals(0, repository.countPendingShoppingPurchases())
        assertFalse(row()!!.isPurchased)
        assertNull(row()!!.pendingPurchased)
    }

    /** 사용자 체크가 보내지는 중 대기 체크 보내기가 오면 차례를 기다린 뒤 대기 값을 다시 읽고, 없으면 건너뛴다 */
    @Test
    fun pendingFlushWaitsForUserToggleAndSkipsWhenNothingPending(): Unit = runBlocking {
        gate = CountDownLatch(1)
        val check = tap(shown = false)
        awaitPatches(1)
        assertEquals("보내는 중인 체크는 대기 값으로 보인다", true, row()!!.pendingPurchased)

        val flush = async(Dispatchers.IO) { repository.flushPendingShoppingPurchases(1) }
        delay(100)
        assertEquals("앞선 체크 요청이 끝나기 전에는 보내지 않는다", listOf(true), patches.toList())

        gate!!.countDown()
        withTimeout(5_000) {
            assertEquals(ShoppingPurchaseResult.SYNCED, check.await().getOrThrow())
            assertEquals("대기가 풀렸으므로 다시 보내지 않는다", 0, flush.await())
        }
        assertEquals(listOf(true), patches.toList())
        assertTrue(row()!!.isPurchased)
        assertNull(row()!!.pendingPurchased)
    }
}
