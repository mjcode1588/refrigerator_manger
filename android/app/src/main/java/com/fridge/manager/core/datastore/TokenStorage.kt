package com.fridge.manager.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.authDataStore by preferencesDataStore(name = "auth_prefs")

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

    val accessTokenFlow: Flow<String?> =
        context.authDataStore.data.map { tokenCipher.decrypt(it[keyAccessToken]) }
    val currentHouseholdIdFlow: Flow<Long?> = context.authDataStore.data.map { it[keyHouseholdId] }
    val nicknameFlow: Flow<String?> = context.authDataStore.data.map { it[keyNickname] }

    override suspend fun getAccessToken(): String? =
        tokenCipher.decrypt(context.authDataStore.data.first()[keyAccessToken])

    override suspend fun getRefreshToken(): String? =
        tokenCipher.decrypt(context.authDataStore.data.first()[keyRefreshToken])

    suspend fun getCurrentHouseholdId(): Long? =
        context.authDataStore.data.first()[keyHouseholdId]

    override suspend fun saveTokens(accessToken: String, refreshToken: String, nickname: String) {
        val encryptedAccess = tokenCipher.encrypt(accessToken)
        val encryptedRefresh = tokenCipher.encrypt(refreshToken)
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
    }
}
