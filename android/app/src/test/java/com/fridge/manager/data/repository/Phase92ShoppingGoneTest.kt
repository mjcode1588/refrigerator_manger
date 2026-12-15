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
import com.fridge.manager.core.network.UpdateShoppingItemRequest
import com.fridge.manager.domain.shopping.ShoppingItemGone
import com.fridge.manager.domain.shopping.ShoppingItemGoneException
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Phase 92 — 이미 지워진 장보기 항목(`404`)의 삭제·수정.
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase92ShoppingGoneTest {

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
        val api = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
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
        server.enqueue(ok("[${shoppingJson(5, "우유")},${shoppingJson(6, "두부")}]"))
        runBlocking { repository.getShoppingItems(hh) }
        server.takeRequest()
    }

    @After
    fun tearDown() {
        db.close()
        runCatching { server.shutdown() }
    }

    private fun shoppingJson(id: Long, name: String) = """
        {"id":$id,"household_id":$hh,"name":"$name","category":"DAIRY","quantity":1.0,"unit":"개",
         "is_purchased":false,"created_by":1,"created_at":"2026-12-14T00:00:00Z","updated_at":"2026-12-14T00:00:00Z"}
    """.trimIndent()

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(body)

    private fun notFound() = MockResponse().setResponseCode(404)
        .setHeader("Content-Type", "application/json")
        .setBody("""{"code":"NOT_FOUND","message":"not found"}""")

    private fun cachedIds(): Set<Long> = runBlocking {
        repository.observeShoppingItems(hh).first().map { it.id }.toSet()
    }

    @Test
    fun deleteOfAlreadyDeletedItemSucceedsAndRemovesFromCache(): Unit = runBlocking {
        server.enqueue(notFound())

        repository.deleteShoppingItem(hh, 5)

        assertEquals(setOf(6L), cachedIds())
    }

    @Test
    fun deleteServerErrorStillFailsAndKeepsCache(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))

        try {
            repository.deleteShoppingItem(hh, 5)
            fail("500 은 실패로 남아야 한다")
        } catch (err: HttpException) {
            assertEquals(500, err.code())
        }
        assertEquals(setOf(5L, 6L), cachedIds())
    }

    @Test
    fun updateOfAlreadyDeletedItemRemovesFromCacheWithMessage(): Unit = runBlocking {
        server.enqueue(notFound())

        try {
            repository.updateShoppingItem(hh, 5, UpdateShoppingItemRequest(quantity = 2.0))
            fail("404 는 이미 삭제된 항목으로 알려야 한다")
        } catch (err: ShoppingItemGoneException) {
            assertEquals(ShoppingItemGone.MESSAGE, err.message)
        }
        assertEquals(setOf(6L), cachedIds())
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertTrue(patch.body.readUtf8().contains("\"quantity\":2.0"))
    }
}
