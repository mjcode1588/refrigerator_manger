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
        if (!TokenAttachPolicy.isAllowedHost(host, allowedHost)) {
            // 외부 호스트(Pre-signed S3/R2 URL 등)에는 자체 JWT를 절대 첨부하지 않음
            // Phase 89: 기본 주소를 해석하지 못해 허용 호스트를 모르면 어느 호스트에도 붙이지 않는다(fail closed)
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
        // Phase 89: TokenStorage 는 같은 암호문의 복호화 결과를 캐시하므로 요청마다 키 저장소를 거치지 않는다.
        // 키 저장소 일시 오류가 계속되면 TokenUnavailableException(IOException)으로 요청이 실패한다(토큰 없이 보내지 않음).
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

/** Phase 89: 자체 JWT 를 붙일 호스트 판단. 허용 호스트를 모르면(null·빈 값) 붙이지 않는다. */
internal object TokenAttachPolicy {
    fun isAllowedHost(requestHost: String, allowedHost: String?): Boolean =
        !allowedHost.isNullOrBlank() && requestHost.equals(allowedHost, ignoreCase = true)
}

class TokenAuthenticator @Inject constructor(
    // Phase 77: 갱신·저장·세션 지우기는 TokenRefresher 한곳에서(같은 잠금·세션 번호) 처리한다
    private val tokenRefresher: TokenRefresher,
) : Authenticator {

    internal constructor(
        tokenStorage: AuthTokenStore,
        apiServiceProvider: Provider<ApiService>,
        onSessionExpired: () -> Unit = {},
    ) : this(TokenRefresher(tokenStorage, apiServiceProvider, onSessionExpired = onSessionExpired))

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
