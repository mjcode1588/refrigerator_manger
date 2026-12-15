package com.fridge.manager.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

// Phase 89: 파일이 깨지면 빈 설정으로 바꿔(로그아웃 상태) 실행할 때마다 종료되지 않게 한다
private val Context.authDataStore by preferencesDataStore(
    name = "auth_prefs",
    corruptionHandler = resetPreferencesOnCorruption(),
)

interface AuthTokenStore {
    suspend fun getAccessToken(): String?
    suspend fun getRefreshToken(): String?
    suspend fun saveTokens(accessToken: String, refreshToken: String, nickname: String)
    suspend fun clear()
}

@Singleton
class TokenStorage @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tokenCipher: TokenCipher,
) : AuthTokenStore {
    private val keyAccessToken = stringPreferencesKey("access_token")
    private val keyRefreshToken = stringPreferencesKey("refresh_token")
    private val keyHouseholdId = longPreferencesKey("current_household_id")
    private val keyNickname = stringPreferencesKey("user_nickname")

    /**
     * Phase 89: 복호화는 입출력 스레드에서 하고, 같은 암호문이면 다시 복호화하지 않는다.
     * 키 저장소 일시 오류면 null(로그아웃)로 바꾸지 않고 마지막 값을 유지한 채 다시 읽는다.
     */
    val accessTokenFlow: Flow<String?> = context.authDataStore.data
        .map { it[keyAccessToken] }
        .distinctUntilChanged()
        .decryptKeepingLast { stored -> readStored(stored) }
        .flowOn(Dispatchers.IO)
    val currentHouseholdIdFlow: Flow<Long?> = context.authDataStore.data.map { it[keyHouseholdId] }
    val nicknameFlow: Flow<String?> = context.authDataStore.data.map { it[keyNickname] }

    /** Phase 89: 일시 오류가 짧은 재시도 뒤에도 계속되면 [TokenUnavailableException](토큰 없음과 구분). */
    override suspend fun getAccessToken(): String? = readToken(keyAccessToken)

    override suspend fun getRefreshToken(): String? = readToken(keyRefreshToken)

    /**
     * Phase 89: 로그인 여부만 볼 때 쓴다. 일시 오류면 저장된 토큰이 있는 것으로 본다(로그아웃으로 오판하지 않음).
     */
    suspend fun hasAccessToken(): Boolean = withContext(Dispatchers.IO) {
        when (val result = readStored(context.authDataStore.data.first()[keyAccessToken])) {
            is TokenDecryptResult.Value -> !result.token.isNullOrBlank()
            TokenDecryptResult.Invalid -> false
            is TokenDecryptResult.Transient -> true
        }
    }

    private suspend fun readToken(key: Preferences.Key<String>): String? = withContext(Dispatchers.IO) {
        when (val result = readStored(context.authDataStore.data.first()[key])) {
            is TokenDecryptResult.Value -> result.token
            TokenDecryptResult.Invalid -> null
            is TokenDecryptResult.Transient -> throw TokenUnavailableException(result.cause)
        }
    }

    private suspend fun readStored(stored: String?): TokenDecryptResult =
        TokenReadRetry.run { tokenCipher.decryptResult(stored) }

    suspend fun getCurrentHouseholdId(): Long? =
        context.authDataStore.data.first()[keyHouseholdId]

    override suspend fun saveTokens(accessToken: String, refreshToken: String, nickname: String) {
        // Phase 89: 키를 한 번 받아 둘을 함께 암호화한다(따로 하다 키가 바뀌어 먼저 저장한 값을 못 읽는 일 방지)
        val (encryptedAccess, encryptedRefresh) = withContext(Dispatchers.IO) {
            tokenCipher.encryptAll(listOf(accessToken, refreshToken))
        }
        context.authDataStore.edit { prefs ->
            prefs[keyAccessToken] = encryptedAccess
            prefs[keyRefreshToken] = encryptedRefresh
            prefs[keyNickname] = nickname
        }
    }

    suspend fun saveCurrentHouseholdId(householdId: Long) {
        context.authDataStore.edit { prefs ->
            prefs[keyHouseholdId] = householdId
        }
    }

    /** Phase 84: 내보내져 남은 가구가 없으면 현재 가구 선택을 지워 가구 선택 단계로 보낸다. */
    suspend fun clearCurrentHouseholdId() {
        context.authDataStore.edit { prefs ->
            prefs.remove(keyHouseholdId)
        }
    }

    suspend fun saveNickname(nickname: String) {
        context.authDataStore.edit { prefs ->
            prefs[keyNickname] = nickname
        }
    }

    override suspend fun clear() {
        context.authDataStore.edit { it.clear() }
        tokenCipher.clearCache()
    }
}
