package com.fridge.manager.core.datastore

import android.app.Application
import androidx.datastore.core.CorruptionException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.fridge.manager.core.database.AppDatabase
import com.fridge.manager.core.di.AppModule
import com.fridge.manager.core.network.ApiService
import com.fridge.manager.core.network.AuthInterceptor
import com.fridge.manager.core.network.TokenAuthenticator
import com.fridge.manager.core.network.TokenRefresher
import com.fridge.manager.data.repository.FridgeRepository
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
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.security.KeyStoreException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

/**
 * Phase 89 — 키 저장소 일시 오류를 로그아웃(토큰 없음)으로 보지 않는다:
 * 로그인 여부는 유지, 토큰 읽기는 [TokenUnavailableException], 로그아웃은 다시 읽어 서버 폐기를 보낸다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase89TokenStorageTest {

    private class FlakyKeyProvider : SecretKeyProvider {
        val failNext = AtomicInteger(0)
        var deleteCount = 0
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        override fun getOrCreateKey(): SecretKey {
            if (failNext.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) throw KeyStoreException("일시 오류")
            return key
        }

        override fun deleteKey() {
            deleteCount++
        }
    }

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var provider: FlakyKeyProvider
    private lateinit var cipher: TokenCipher
    private lateinit var tokenStorage: TokenStorage
    private lateinit var repository: FridgeRepository
    private val logoutRequests = CopyOnWriteArrayList<Pair<String?, String>>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/v1/auth/logout" -> {
                    logoutRequests += request.getHeader("Authorization") to request.body.readUtf8()
                    MockResponse().setResponseCode(200).setBody("{}")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        provider = FlakyKeyProvider()
        cipher = TokenCipher(provider, sleeper = {})
        tokenStorage = TokenStorage(context, cipher)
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
    fun saveTokensSurvivesTransientKeystoreErrorWithoutDeletingKey(): Unit = runBlocking {
        provider.failNext.set(1)
        tokenStorage.saveTokens("A1", "R1", "tester")
        cipher.clearCache()

        assertEquals(0, provider.deleteCount)
        assertEquals("A1", tokenStorage.getAccessToken())
        assertEquals("R1", tokenStorage.getRefreshToken())
    }

    @Test
    fun transientDecryptFailureIsNotTreatedAsLoggedOut(): Unit = runBlocking {
        tokenStorage.saveTokens("A1", "R1", "tester")
        cipher.clearCache()

        provider.failNext.set(100)
        assertTrue("일시 오류면 로그인 상태 유지", tokenStorage.hasAccessToken())
        try {
            tokenStorage.getAccessToken()
            fail("일시 오류는 null 이 아니라 예외로 알린다")
        } catch (_: TokenUnavailableException) {
        }

        provider.failNext.set(0)
        assertEquals("A1", tokenStorage.getAccessToken())
    }

    @Test
    fun logoutRetriesReadingRefreshTokenAndStillRevokesOnServer(): Unit = runBlocking {
        tokenStorage.saveTokens("A1", "R1", "tester")
        cipher.clearCache()
        // 첫 읽기(처음 + 짧은 재시도 2번)는 모두 실패, 잠시 뒤 다시 읽으면 성공
        provider.failNext.set(3)

        repository.logout()

        assertEquals(1, logoutRequests.size)
        assertEquals("Bearer A1", logoutRequests[0].first)
        assertTrue(logoutRequests[0].second.contains("\"R1\""))
        assertEquals(null, tokenStorage.getRefreshToken())
    }

    @Test
    fun corruptedPreferencesFileIsReplacedWithEmptyPreferences(): Unit = runBlocking {
        val replaced = resetPreferencesOnCorruption().handleCorruption(CorruptionException("깨짐"))
        assertTrue(replaced.asMap().isEmpty())
    }
}
