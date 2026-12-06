package com.fridge.manager

import com.fridge.manager.core.datastore.AuthTokenStore
import com.fridge.manager.core.network.ApiService
import com.fridge.manager.core.network.AuthInterceptor
import com.fridge.manager.core.network.TokenAuthenticator
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher as MockDispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import javax.inject.Provider

class AuthNetworkTest {
    private lateinit var server: MockWebServer

    private class FakeTokenStore(
        var accessToken: String? = "access-old",
        var refreshToken: String? = "refresh-valid",
        var nickname: String? = "tester",
    ) : AuthTokenStore {
        var cleared = false

        override suspend fun getAccessToken(): String? = accessToken
        override suspend fun getRefreshToken(): String? = refreshToken
        override suspend fun saveTokens(accessToken: String, refreshToken: String, nickname: String) {
            this.accessToken = accessToken
            this.refreshToken = refreshToken
            this.nickname = nickname
        }

        override suspend fun clear() {
            cleared = true
            accessToken = null
            refreshToken = null
        }
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `AuthInterceptor attaches Bearer token only to allowed API host`() {
        val store = FakeTokenStore(accessToken = "secret-jwt")
        val apiHost = server.url("/").host

        // Allowed host -> Authorization header attached
        val allowedClient = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(store, allowedHost = apiHost))
            .build()
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        allowedClient.newCall(
            Request.Builder().url(server.url("/api/v1/households")).build(),
        ).execute().close()
        val firstReq = server.takeRequest()
        assertEquals("Bearer secret-jwt", firstReq.getHeader("Authorization"))

        // External host (e.g. presigned S3/R2 URL) -> Authorization header omitted
        val externalClient = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(store, allowedHost = "myfridges.duckdns.org"))
            .build()
        server.enqueue(MockResponse().setResponseCode(200))
        externalClient.newCall(
            Request.Builder().url(server.url("/presigned-upload/item.webp")).build(),
        ).execute().close()
        val secondReq = server.takeRequest()
        assertNull(secondReq.getHeader("Authorization"))
    }

    @Test
    fun `TokenAuthenticator preserves tokens on 503 transient server error`() {
        val store = FakeTokenStore(accessToken = "expired-access", refreshToken = "valid-refresh")
        val json = Json { ignoreUnknownKeys = true }
        val refreshApi = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)

        val client = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(store, allowedHost = server.url("/").host))
            .authenticator(TokenAuthenticator(store, Provider { refreshApi }))
            .build()

        // Initial API request -> 401; subsequent /auth/refresh -> 503 Service Unavailable
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":"unavailable"}"""))

        val response = client.newCall(
            Request.Builder().url(server.url("/api/v1/households")).build(),
        ).execute()
        response.close()

        assertEquals(401, response.code)
        assertFalse("Transient 503 must NOT wipe tokens", store.cleared)
        assertEquals("valid-refresh", store.refreshToken)
    }

    @Test
    fun `TokenAuthenticator clears tokens on 401 refresh failure`() {
        val store = FakeTokenStore(accessToken = "expired-access", refreshToken = "revoked-refresh")
        val json = Json { ignoreUnknownKeys = true }
        val refreshApi = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)

        val client = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(store, allowedHost = server.url("/").host))
            .authenticator(TokenAuthenticator(store, Provider { refreshApi }))
            .build()

        // Initial API request -> 401; /auth/refresh -> 401 Unauthorized
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"invalid_token"}"""))

        val response = client.newCall(
            Request.Builder().url(server.url("/api/v1/households")).build(),
        ).execute()
        response.close()

        assertEquals(401, response.code)
        assertTrue("401 on /auth/refresh must clear tokens", store.cleared)
        assertNull(store.refreshToken)
    }

    @Test
    fun `TokenAuthenticator handles 5 concurrent 401 requests without Dispatcher deadlock`() = runBlocking {
        val store = FakeTokenStore(accessToken = "expired-access", refreshToken = "valid-refresh")
        val json = Json { ignoreUnknownKeys = true }
        val refreshCallCount = AtomicInteger(0)

        server.dispatcher = object : MockDispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when {
                    request.path == "/api/v1/auth/refresh" -> {
                        refreshCallCount.incrementAndGet()
                        MockResponse()
                            .setResponseCode(200)
                            .setBody(
                                """
                                {
                                  "access_token": "fresh-access",
                                  "refresh_token": "fresh-refresh",
                                  "token_type": "bearer",
                                  "expires_in": 3600,
                                  "user": { "id": 1, "nickname": "tester" }
                                }
                                """.trimIndent(),
                            )
                    }
                    request.getHeader("Authorization") == "Bearer fresh-access" -> {
                        MockResponse().setResponseCode(200).setBody("[]")
                    }
                    else -> {
                        MockResponse().setResponseCode(401).setBody("""{"error":"expired"}""")
                    }
                }
            }
        }

        // Dedicated refresh client (mirrors AppModule @Named("authRefresh"))
        val refreshClient = OkHttpClient.Builder()
            .dispatcher(Dispatcher())
            .build()
        val refreshApi = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
            .client(refreshClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)

        // Even with default maxRequestsPerHost=5, 5 concurrent 401s must NOT deadlock
        val mainClient = OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 5 })
            .addInterceptor(AuthInterceptor(store, allowedHost = server.url("/").host))
            .authenticator(TokenAuthenticator(store, Provider { refreshApi }))
            .build()
        val mainApi = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
            .client(mainClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)

        val results = withTimeout(5_000L) {
            (1..5).map {
                async { mainApi.getHouseholds() }
            }.awaitAll()
        }

        assertEquals(5, results.size)
        assertEquals("Refresh should be deduplicated to a single call", 1, refreshCallCount.get())
        assertEquals("fresh-access", store.accessToken)
        assertEquals("fresh-refresh", store.refreshToken)
    }
}
