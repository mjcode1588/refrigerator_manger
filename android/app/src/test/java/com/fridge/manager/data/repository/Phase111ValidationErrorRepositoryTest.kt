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
 * Phase 111 — 서버 입력 검증 오류(`422`, `{"detail":[...]}`)를 실제 `FridgeRepository` 가 한국어 문구로 읽는지.
 * 가입은 `인증에 실패했습니다` 대신 필드 문구, 그 밖의 호출부는 `extractErrorBody` 로 같은 문구를 받는다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase111ValidationErrorRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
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
    }

    @After
    fun tearDown() {
        db.close()
        runCatching { server.shutdown() }
    }

    private fun unprocessable(type: String, field: String, msg: String) = MockResponse()
        .setResponseCode(422)
        .setHeader("Content-Type", "application/json")
        .setBody("""{"detail":[{"type":"$type","loc":["body","$field"],"msg":"$msg"}]}""")

    @Test
    fun registerValidationErrorShowsFieldMessage(): Unit = runBlocking {
        routes["POST /auth/register"] = {
            unprocessable("string_pattern_mismatch", "nickname", "String should match pattern")
        }
        val err = runCatching { repository.register("mjcode", "password1", "남편", "family") }.exceptionOrNull()
        assertTrue("AuthApiException: $err", err is AuthApiException)
        assertEquals("별명에 쓸 수 없는 문자(줄바꿈·제어 문자)가 있어요.", err!!.message)
    }

    @Test
    fun registerUnreadable422AvoidsAuthFailureText(): Unit = runBlocking {
        routes["POST /auth/register"] = {
            MockResponse().setResponseCode(422).setHeader("Content-Type", "application/json").setBody("{}")
        }
        val err = runCatching { repository.register("mjcode", "password1", "남편", "family") }.exceptionOrNull()
        assertTrue("AuthApiException: $err", err is AuthApiException)
        assertTrue(err!!.message!!, !err.message!!.contains("인증에 실패했습니다"))
    }

    @Test
    fun householdCreateValidationErrorReachesScreenMessage(): Unit = runBlocking {
        routes["POST /households"] = {
            unprocessable("string_too_long", "name", "String should have at most 100 characters")
        }
        val err = runCatching { repository.createHousehold("x".repeat(101)) }.exceptionOrNull()
        assertTrue("HttpException: $err", err is HttpException)
        val body = repository.extractErrorBody(err as HttpException)
        assertEquals(
            "이름은 100자 이하로 입력해 주세요.",
            NetworkErrorMessages.userMessage(err, body, "가구 생성 실패"),
        )
    }
}
