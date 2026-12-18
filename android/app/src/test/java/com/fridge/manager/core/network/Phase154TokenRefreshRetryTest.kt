package com.fridge.manager.core.network

import com.fridge.manager.core.datastore.AuthTokenStore
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import javax.inject.Provider

/** Phase 154: 갱신 응답이 네트워크에서 사라지면(IOException) 같은 리프레시 토큰으로 바로 다시 시도, 4xx 는 다시 보내지 않음. */
class Phase154TokenRefreshRetryTest {

    private lateinit var server: MockWebServer
    private val refreshCalls = AtomicInteger(0)
    private val sentTokens = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** 앞에서부터 이 수만큼 연결을 끊고, 그다음은 [code] 로 답한다 */
    @Volatile
    private var disconnects = 0

    @Volatile
    private var code = 200

    private class FakeTokenStore(
        var accessToken: String? = "expired-access",
        var refreshToken: String? = "R1",
    ) : AuthTokenStore {
        override suspend fun getAccessToken(): String? = accessToken
        override suspend fun getRefreshToken(): String? = refreshToken
        override suspend fun saveTokens(accessToken: String, refreshToken: String, nickname: String) {
            this.accessToken = accessToken
            this.refreshToken = refreshToken
        }

        override suspend fun clear() {
            accessToken = null
            refreshToken = null
        }
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/api/v1/auth/refresh") return MockResponse().setResponseCode(200).setBody("{}")
                val n = refreshCalls.incrementAndGet()
                sentTokens += request.body.readUtf8()
                if (n <= disconnects) {
                    // 서버는 받았지만 응답이 사라짐
                    return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                }
                return if (code != 200) {
                    MockResponse().setResponseCode(code).setBody("{}")
                } else {
                    MockResponse().setResponseCode(200).setBody(
                        """{"access_token":"A2","refresh_token":"R2","token_type":"bearer",
                           "expires_in":3600,"user":{"id":1,"nickname":"tester"}}""",
                    )
                }
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun api(): ApiService = Retrofit.Builder()
        .baseUrl("http://127.0.0.1:${server.port}/api/v1/")
        .client(
            OkHttpClient.Builder()
                .connectTimeout(1, TimeUnit.SECONDS)
                .readTimeout(3, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build(),
        )
        .addConverterFactory(Json { ignoreUnknownKeys = true }.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(ApiService::class.java)

    private fun refresher(store: FakeTokenStore, expired: () -> Unit = {}) =
        TokenRefresher(store, Provider { api() }, onSessionExpired = expired, retryDelaysMs = listOf(10L, 20L))

    @Test
    fun ioExceptionThenSuccessRetriesWithSameToken() {
        disconnects = 1
        val store = FakeTokenStore()
        val result = refresher(store).refreshBlocking("expired-access")
        assertEquals("A2", result)
        assertEquals(2, refreshCalls.get())
        sentTokens.forEach { assertEquals(true, it.contains("\"R1\"")) }
        assertEquals("R2", store.refreshToken)
    }

    @Test
    fun givesUpAfterTwoRetriesAndKeepsTokens() {
        disconnects = 5
        val store = FakeTokenStore()
        val result = refresher(store).refreshBlocking("expired-access")
        assertNull(result)
        assertEquals(3, refreshCalls.get())
        // 네트워크 오류는 세션을 지우지 않는다
        assertEquals("R1", store.refreshToken)
    }

    @Test
    fun unauthorizedIsNotRetried() {
        code = 401
        var expired = 0
        val store = FakeTokenStore()
        val result = refresher(store) { expired++ }.refreshBlocking("expired-access")
        assertNull(result)
        assertEquals(1, refreshCalls.get())
        assertEquals(1, expired)
        assertNull(store.refreshToken)
    }
}
