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
import com.fridge.manager.core.network.AuthInterceptor
import com.fridge.manager.core.network.TokenAuthenticator
import com.fridge.manager.core.network.TokenRefresher
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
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
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

/**
 * Phase 77 — 액세스 토큰이 만료된 상태의 로그아웃: 401 → 갱신(R1→R2)을 타면 새 리프레시 토큰(R2)도
 * 서버에 폐기 요청을 보내고, 로그아웃 뒤에는 토큰이 남지 않는다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LogoutTokenRefreshTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var tokenStorage: TokenStorage
    private lateinit var repository: FridgeRepository
    private val logoutRequests = CopyOnWriteArrayList<Pair<String?, String>>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val auth = request.getHeader("Authorization")
                return when (request.path) {
                    "/api/v1/auth/refresh" -> MockResponse().setResponseCode(200).setBody(
                        """{"access_token":"A2","refresh_token":"R2","token_type":"bearer",
                           "expires_in":3600,"user":{"id":1,"nickname":"tester"}}""",
                    )
                    "/api/v1/auth/logout" -> {
                        if (auth != "Bearer A2") {
                            MockResponse().setResponseCode(401)
                        } else {
                            logoutRequests += auth to request.body.readUtf8()
                            MockResponse().setResponseCode(200).setBody("{}")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        // Robolectric 에는 Android Keystore 가 없어 메모리 AES 키를 쓴다
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        tokenStorage = TokenStorage(
            context,
            TokenCipher(object : SecretKeyProvider {
                override fun getOrCreateKey(): SecretKey = key
                override fun deleteKey() = Unit
            }),
        )
        val converter = AppModule.provideJson().asConverterFactory("application/json".toMediaType())
        val refreshApi = Retrofit.Builder().baseUrl(server.url("/api/v1/"))
            .addConverterFactory(converter).build().create(ApiService::class.java)
        val refresher = TokenRefresher(tokenStorage, Provider { refreshApi })
        val client = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(tokenStorage, allowedHost = server.url("/").host))
            .authenticator(TokenAuthenticator(refresher))
            .build()
        val api = Retrofit.Builder().baseUrl(server.url("/api/v1/")).client(client)
            .addConverterFactory(converter).build().create(ApiService::class.java)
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
            tokenRefresher = refresher,
        )
    }

    @After
    fun tearDown() {
        db.close()
        runCatching { server.shutdown() }
    }

    @Test
    fun logoutWithExpiredAccessRevokesRotatedRefreshTokenAndClearsTokens(): Unit = runBlocking {
        tokenStorage.saveTokens("expired-access", "R1", "tester")

        repository.logout()

        // 401 → 갱신 → 재시도(본문 R1, 서버는 이미 회전된 토큰이라 영향 없음) → 새 R2 로 한 번 더
        val bodies = logoutRequests.map { it.second }
        assertEquals(2, bodies.size)
        assertTrue(bodies[0].contains("\"R1\""))
        assertTrue(bodies[1].contains("\"R2\""))
        assertNull(tokenStorage.getAccessToken())
        assertNull(tokenStorage.getRefreshToken())
    }
}
