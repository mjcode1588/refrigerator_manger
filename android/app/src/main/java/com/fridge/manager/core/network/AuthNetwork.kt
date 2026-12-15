package com.fridge.manager.core.network

import com.fridge.manager.BuildConfig
import com.fridge.manager.core.datastore.AuthTokenStore
import com.fridge.manager.core.datastore.TokenStorage
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import javax.inject.Inject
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

class TokenAuthenticator @Inject constructor(
    // Phase 77: 갱신·저장·세션 지우기는 TokenRefresher 한곳에서(같은 잠금·세션 번호) 처리한다
    private val tokenRefresher: TokenRefresher,
) : Authenticator {

    internal constructor(
        tokenStorage: AuthTokenStore,
        apiServiceProvider: Provider<ApiService>,
        onSessionExpired: () -> Unit = {},
    ) : this(TokenRefresher(tokenStorage, apiServiceProvider, onSessionExpired))

    override fun authenticate(route: Route?, response: Response): Request? {
        if (responseCount(response) >= 2) return null

        val failedToken = response.request.header("Authorization")
            ?.removePrefix("Bearer ")
            ?.trim()

        val token = tokenRefresher.refreshBlocking(failedToken) ?: return null
        return response.request.newBuilder()
            .header("Authorization", "Bearer $token")
            .build()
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
