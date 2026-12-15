package com.fridge.manager.core.network

import com.fridge.manager.core.datastore.AuthTokenStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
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
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Provider

/** Phase 77: 갱신과 세션 지우기·로그인 저장이 겹칠 때 늦게 끝난 갱신이 토큰을 저장하지 않는지 검증 */
class TokenRefresherTest {

    private lateinit var server: MockWebServer
    private val recorded = CopyOnWriteArrayList<RecordedRequest>()
    private val refreshArrived = CountDownLatch(1)
    private val releaseRefresh = CountDownLatch(1)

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

    private var refreshCode = 200

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recorded += request
                return when (request.path) {
                    "/api/v1/auth/refresh" -> {
                        refreshArrived.countDown()
                        releaseRefresh.await(5, TimeUnit.SECONDS)
                        if (refreshCode != 200) {
                            MockResponse().setResponseCode(refreshCode)
                        } else {
                            MockResponse().setResponseCode(200).setBody(
                                """{"access_token":"A2","refresh_token":"R2","token_type":"bearer",
                                   "expires_in":3600,"user":{"id":1,"nickname":"tester"}}""",
                            )
                        }
                    }
                    else -> MockResponse().setResponseCode(200).setBody("{}")
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        releaseRefresh.countDown()
        server.shutdown()
    }

    private fun refreshApi(): ApiService = Retrofit.Builder()
        .baseUrl(server.url("/api/v1/"))
        .addConverterFactory(Json { ignoreUnknownKeys = true }.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(ApiService::class.java)

    /** 갱신 요청이 서버에 도착해 멈춘 동안 [whileBlocked] 를 실행하고, 갱신 결과를 돌려준다 */
    private fun refreshWhile(refresher: TokenRefresher, whileBlocked: () -> Unit): String? {
        var result: String? = "unset"
        val worker = Thread { result = refresher.refreshBlocking("expired-access") }
        worker.start()
        assertTrue(refreshArrived.await(5, TimeUnit.SECONDS))
        whileBlocked()
        releaseRefresh.countDown()
        worker.join(5_000)
        return result
    }

    @Test
    fun `refresh finishing after logout clear does not save tokens and revokes the new refresh token`() {
        val store = FakeTokenStore()
        val refresher = TokenRefresher(store, Provider { refreshApi() })

        val result = refreshWhile(refresher) { runBlocking { refresher.clearSession() } }

        assertNull(result)
        assertNull("Logged-out session must stay logged out", store.accessToken)
        assertNull(store.refreshToken)
        val revoke = recorded.single { it.path == "/api/v1/auth/logout" }
        assertEquals("Bearer A2", revoke.getHeader("Authorization"))
        assertTrue(revoke.body.readUtf8().contains("\"R2\""))
    }

    @Test
    fun `refresh from previous session does not overwrite tokens of a new login`() {
        val store = FakeTokenStore()
        val refresher = TokenRefresher(store, Provider { refreshApi() })

        val result = refreshWhile(refresher) {
            runBlocking {
                refresher.clearSession()
                refresher.startSession("login-access", "login-refresh", "other")
            }
        }

        assertNull(result)
        assertEquals("login-access", store.accessToken)
        assertEquals("login-refresh", store.refreshToken)
    }

    @Test
    fun `rejected refresh after logout does not signal session expiry again`() {
        refreshCode = 401
        val store = FakeTokenStore()
        var expired = 0
        val refresher = TokenRefresher(store, Provider { refreshApi() }) { expired++ }

        refreshWhile(refresher) {
            runBlocking {
                refresher.clearSession()
                refresher.startSession("login-access", "login-refresh", "other")
            }
        }

        assertEquals(0, expired)
        assertEquals("New login tokens must not be wiped by a stale rejection", "login-access", store.accessToken)
    }

    @Test
    fun `refresh without interference saves and returns the new access token`() {
        val store = FakeTokenStore()
        val refresher = TokenRefresher(store, Provider { refreshApi() })

        val result = refreshWhile(refresher) {}

        assertEquals("A2", result)
        assertEquals("R2", store.refreshToken)
        assertTrue(recorded.none { it.path == "/api/v1/auth/logout" })
    }
}
