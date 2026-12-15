package com.fridge.manager.core.network

import com.fridge.manager.core.datastore.AuthTokenStore
import com.fridge.manager.core.datastore.SessionEvents
import com.fridge.manager.core.datastore.TokenStorage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Phase 77: 토큰 갱신·세션 시작·세션 지우기를 한곳에서 맡는다.
 *
 * - 갱신은 [refreshLock] 으로 한 번에 하나만 한다(API 클라이언트의 [TokenAuthenticator] 와
 *   APK 다운로드([com.fridge.manager.core.update.InAppApkUpdater])가 같은 경로를 쓴다).
 * - 토큰 저장소를 바꾸는 일(갱신 결과 저장, 로그인 저장, 지우기)은 [sessionMutex] 안에서 하고,
 *   로그인·로그아웃마다 [generation] 을 올린다. 갱신은 시작할 때의 번호를 기억했다가 저장 직전에 다시 확인해,
 *   그 사이 로그아웃(또는 다른 로그인)이 있었으면 새 토큰을 저장하지 않고 서버에서 폐기만 시도한다.
 *   그래서 로그아웃이 4초 제한으로 먼저 끝나도 늦게 끝난 갱신이 다시 로그인시키지 않는다.
 */
@Singleton
class TokenRefresher internal constructor(
    private val tokenStorage: AuthTokenStore,
    private val apiServiceProvider: Provider<ApiService>,
    // Phase 53: 갱신이 거절되어 토큰을 지운 뒤 화면 쪽 정리(로그아웃과 같은 절차)를 요청한다
    private val onSessionExpired: () -> Unit = {},
) {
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

    private val refreshLock = Any()
    private val sessionMutex = Mutex()

    @Volatile
    private var generation = 0L

    /**
     * [failedAccessToken] 으로 401 을 받은 뒤 쓸 액세스 토큰을 돌려준다(없으면 null).
     * 다른 요청이 이미 갱신했으면 그 토큰을, 아니면 리프레시 토큰으로 한 번 갱신한다.
     * OkHttp 스레드처럼 막혀도 되는 곳에서만 부른다.
     */
    fun refreshBlocking(failedAccessToken: String?): String? = synchronized(refreshLock) {
        val (startGeneration, latestAccess, refreshToken) = runBlocking {
            sessionMutex.withLock {
                Triple(generation, tokenStorage.getAccessToken(), tokenStorage.getRefreshToken())
            }
        }
        if (!latestAccess.isNullOrBlank() && latestAccess != failedAccessToken) {
            return latestAccess
        }
        if (refreshToken.isNullOrBlank()) return null

        val refreshResponse = runBlocking {
            runCatching { apiServiceProvider.get().refreshTokens(RefreshRequest(refreshToken)) }
        }.getOrNull() ?: return null

        if (!refreshResponse.isSuccessful) {
            // 401/403 등 실제 인증 만료·폐기일 때만 세션을 정리하고, 일시 5xx/네트워크 오류에서는 토큰 유지
            if (refreshResponse.code() == 401 || refreshResponse.code() == 403) {
                val clearedHere = runBlocking {
                    sessionMutex.withLock {
                        if (generation != startGeneration) return@withLock false
                        generation++
                        runCatching { tokenStorage.clear() }
                        true
                    }
                }
                if (clearedHere) onSessionExpired()
            }
            return null
        }
        val newTokens = refreshResponse.body() ?: return null

        val outcome = runBlocking {
            sessionMutex.withLock {
                if (generation != startGeneration) return@withLock SaveOutcome.STALE
                val saved = runCatching {
                    tokenStorage.saveTokens(
                        accessToken = newTokens.accessToken,
                        refreshToken = newTokens.refreshToken,
                        nickname = newTokens.user.nickname,
                    )
                }
                if (saved.isSuccess) {
                    SaveOutcome.SAVED
                } else {
                    generation++
                    runCatching { tokenStorage.clear() }
                    SaveOutcome.FAILED
                }
            }
        }
        when (outcome) {
            SaveOutcome.SAVED -> newTokens.accessToken
            SaveOutcome.FAILED -> {
                // 새 토큰을 저장하지 못해 토큰을 지웠으므로 세션 만료와 같이 정리한다
                onSessionExpired()
                null
            }
            SaveOutcome.STALE -> {
                // 갱신 중 로그아웃됨: 새 토큰은 저장하지 않고 서버에서 폐기만 시도한다(실패해도 무시)
                runBlocking {
                    runCatching {
                        apiServiceProvider.get().logoutWithAccessToken(
                            authorization = "Bearer ${newTokens.accessToken}",
                            body = RefreshRequest(newTokens.refreshToken),
                        )
                    }
                }
                null
            }
        }
    }

    /** 로그아웃·세션 만료 정리: 진행 중인 갱신이 이 뒤에 토큰을 저장하지 못하게 하고 토큰을 지운다. */
    suspend fun clearSession() {
        sessionMutex.withLock {
            generation++
            tokenStorage.clear()
        }
    }

    /** 로그인 성공 토큰 저장: 이전 세션에서 시작한 갱신이 새 로그인 토큰을 덮어쓰지 못하게 한다. */
    suspend fun startSession(accessToken: String, refreshToken: String, nickname: String) {
        sessionMutex.withLock {
            generation++
            tokenStorage.saveTokens(accessToken, refreshToken, nickname)
        }
    }

    private enum class SaveOutcome { SAVED, FAILED, STALE }
}
