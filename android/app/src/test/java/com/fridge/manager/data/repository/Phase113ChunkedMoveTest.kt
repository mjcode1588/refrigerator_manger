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
import com.fridge.manager.core.network.MoveShoppingItemEntryDto
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import com.fridge.manager.ui.main.MergeUnitMismatch
import com.fridge.manager.ui.main.ShoppingMoveChunks
import java.util.Collections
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
 * Phase 113 — 50개 넘는 `냉장고에 넣기`를 50개씩 나눠 보내고, 실패한 묶음에서 멈춘다.
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase113ChunkedMoveTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var repository: FridgeRepository

    /** 이동 요청마다 보낸 항목 수 */
    private val moveSizes = Collections.synchronizedList(mutableListOf<Int>())

    /** 이 순번(0부터)의 이동 요청은 409 단위 불일치로 거절 */
    @Volatile
    private var failMoveAt: Int = -1

    private val total = 120

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.substringAfter("/api/v1").substringBefore('?')
                return when {
                    request.method == "GET" && path == "/households/1/shopping-items" -> ok(shoppingList())
                    request.method == "POST" && path == "/households/1/shopping-items/move-to-inventory" -> {
                        val body = request.body.readUtf8()
                        val count = Regex("\"shopping_item_id\"").findAll(body).count()
                        val index = moveSizes.size
                        moveSizes += count
                        if (index == failMoveAt) {
                            val firstId = Regex("\"shopping_item_id\":(\\d+)").find(body)!!.groupValues[1]
                            MockResponse().setResponseCode(409).setBody(
                                """{"error":{"code":"MERGE_UNIT_MISMATCH","message":"단위가 달라 기존 품목에 합칠 수 없습니다.",""" +
                                    """"details":{"item_id":900,"shopping_item_id":$firstId,"item_unit":"팩","shopping_unit":"개"}}}""",
                            )
                        } else {
                            ok("""{"moved_count":$count,"created_item_ids":[],"merged_item_ids":[]}""")
                        }
                    }
                    else -> MockResponse().setResponseCode(404).setBody("{}")
                }
            }
        }
        server.start()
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
        db.close()
        runCatching { server.shutdown() }
    }

    /** 서버 목록: 아직 기기에 남은(이동하지 않은) 구매 완료 항목 */
    @Volatile
    private var serverIds: List<Long> = (1L..total).toList()

    private fun shoppingList(): String = serverIds.joinToString(",", "[", "]") { id ->
        """{"id":$id,"household_id":1,"name":"품목$id","category":"DAIRY","quantity":1.0,"unit":"개",""" +
            """"is_purchased":true,"created_by":1,"created_at":"2026-12-15T00:00:00Z","updated_at":"2026-12-15T00:00:00Z"}"""
    }

    private fun ok(body: String) = MockResponse().setResponseCode(200).setBody(body)

    private fun entries(): List<MoveShoppingItemEntryDto> =
        (1L..total).map { MoveShoppingItemEntryDto(shoppingItemId = it, locationId = 10) }

    private fun cachedIds(): Set<Long> = runBlocking {
        repository.observeShoppingItems(1).first().map { it.id }.toSet()
    }

    @Test
    fun movesMoreThanFiftyItemsInChunksOfFifty(): Unit = runBlocking {
        assertEquals(total, cachedIds().size)
        val result = ShoppingMoveChunks.run(entries()) { chunk ->
            repository.moveShoppingItemsToInventory(1, chunk, syncAfter = false).also {
                serverIds = serverIds - chunk.map { e -> e.shoppingItemId }.toSet()
            }
        }
        assertTrue(result.succeeded)
        assertEquals(listOf(50, 50, 20), moveSizes.toList())
        assertEquals(total, result.responses.sumOf { it.movedCount })
        repository.syncAfterInventoryMove(1)
        assertTrue(cachedIds().isEmpty())
    }

    @Test
    fun failedChunkStopsAndKeepsRemainingRowsWithMismatchItem(): Unit = runBlocking {
        failMoveAt = 1
        val result = ShoppingMoveChunks.run(entries()) { chunk ->
            repository.moveShoppingItemsToInventory(1, chunk, syncAfter = false).also {
                serverIds = serverIds - chunk.map { e -> e.shoppingItemId }.toSet()
            }
        }
        // 두 번째 묶음에서 멈춤: 세 번째 묶음은 보내지 않는다
        assertEquals(listOf(50, 50), moveSizes.toList())
        assertEquals(50, result.sent.size)
        assertEquals(70, result.failed.size)
        // 성공한 묶음의 기기 행만 지워졌다
        assertEquals((51L..total).toSet(), cachedIds())
        val body = repository.extractErrorBody(result.error as HttpException)
        assertEquals(51L, MergeUnitMismatch.shoppingItemId(body))
        assertEquals(
            "50개 넣었고, 나머지 70개는 넣지 못했어요. '우유'는 단위가 달라 기존 품목에 합칠 수 없어요. " +
                "이 품목의 '기존 품목에 묶음으로 추가'를 껐으니 다시 넣어 주세요.",
            ShoppingMoveChunks.partialFailureMessage(result.sent.size, result.failed.size, MergeUnitMismatch.message("우유")),
        )
        assertNull(MergeUnitMismatch.shoppingItemId(null))
    }
}
