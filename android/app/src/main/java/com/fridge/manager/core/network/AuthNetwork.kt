package com.fridge.manager.core.network

import com.fridge.manager.BuildConfig
import com.fridge.manager.core.datastore.AuthTokenStore
import com.fridge.manager.core.datastore.SessionEvents
import com.fridge.manager.core.datastore.TokenStorage
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Provider

class AuthInterceptor internal constructor(
    private val tokenStorage: AuthTokenStore,
    private val allowedHost: String?,
) : Interceptor {

    @Inject
    constructor(tokenStorage: TokenStorage) : this(
        tokenStorage = tokenStorage as AuthTokenStore,
        allowedHost = BuildConfig.API_BASE_URL.toHttpUrlOrNull()?.host,
    )

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val host = original.url.host
        if (!allowedHost.isNullOrBlank() && !host.equals(allowedHost, ignoreCase = true)) {
            // 외부 호스트(Pre-signed S3/R2 URL 등)에는 자체 JWT를 절대 첨부하지 않음
            return chain.proceed(original)
        }
        val path = original.url.encodedPath
        if (
            path.endsWith("/auth/refresh") ||
            path.endsWith("/auth/login") ||
            path.endsWith("/auth/register") ||
            path.endsWith("/auth/dev-login")
        ) {
            return chain.proceed(original)
        }
        val token = runBlocking { tokenStorage.getAccessToken() }
        val request = if (!token.isNullOrBlank()) {
            original.newBuilder()
                .header("Authorization", "Bearer $token")
                .build()
        } else {
            original
        }
        return chain.proceed(request)
    }
}

class TokenAuthenticator internal constructor(
    private val tokenStorage: AuthTokenStore,
    private val apiServiceProvider: Provider<ApiService>,
    // Phase 53: 갱신이 거절되어 토큰을 지운 뒤 화면 쪽 정리(로그아웃과 같은 절차)를 요청한다
    private val onSessionExpired: () -> Unit = {},
) : Authenticator {

    @Inject
    constructor(
        tokenStorage: TokenStorage,
        @Named("authRefresh") apiServiceProvider: Provider<ApiService>,
        sessionEvents: SessionEvents,
    ) : this(
        tokenStorage = tokenStorage as AuthTokenStore,
        apiServiceProvider = apiServiceProvider,
        onSessionExpired = sessionEvents::notifyExpired,
    )
    override fun authenticate(route: Route?, response: Response): Request? {
        if (responseCount(response) >= 2) return null

        val failedToken = response.request.header("Authorization")
            ?.removePrefix("Bearer ")
            ?.trim()

        synchronized(this) {
            val latestToken = runBlocking { tokenStorage.getAccessToken() }
            if (!latestToken.isNullOrBlank() && latestToken != failedToken) {
                return response.request.newBuilder()
                    .header("Authorization", "Bearer $latestToken")
                    .build()
            }

            val refreshToken = runBlocking { tokenStorage.getRefreshToken() } ?: return null
            val refreshOutcome = runBlocking {
                runCatching {
                    apiServiceProvider.get().refreshTokens(RefreshRequest(refreshToken))
                }
            }

            val refreshResponse = refreshOutcome.getOrNull() ?: return null
            if (!refreshResponse.isSuccessful) {
                // 401/403 등 실제 인증 만료·폐기일 때만 세션을 정리하고, 일시 5xx/네트워크 오류에서는 토큰 유지
                if (refreshResponse.code() == 401 || refreshResponse.code() == 403) {
                    runBlocking { tokenStorage.clear() }
                    onSessionExpired()
                }
                return null
            }

            val newTokens = refreshResponse.body() ?: return null

            val saved = runBlocking {
                runCatching {
                    tokenStorage.saveTokens(
                        accessToken = newTokens.accessToken,
                        refreshToken = newTokens.refreshToken,
                        nickname = newTokens.user.nickname,
                    )
                }.onFailure {
                    runCatching { tokenStorage.clear() }
                }
            }
            if (saved.isFailure) {
                // 새 토큰을 저장하지 못해 토큰을 지웠으므로 세션 만료와 같이 정리한다
                onSessionExpired()
                return null
            }

            return response.request.newBuilder()
                .header("Authorization", "Bearer ${newTokens.accessToken}")
                .build()
        }
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }
}
