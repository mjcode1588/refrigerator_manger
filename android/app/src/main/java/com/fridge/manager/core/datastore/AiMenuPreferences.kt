package com.fridge.manager.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.fridge.manager.domain.menu.AiProviderPreference
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

// Phase 89: 파일이 깨지면 빈 설정(기본값)으로 바꿔 실행할 때마다 종료되지 않게 한다
private val Context.aiMenuDataStore by preferencesDataStore(
    name = "ai_menu_prefs",
    corruptionHandler = resetPreferencesOnCorruption(),
)

/**
 * Phase 24: 마지막으로 선택한 AI 엔진 선호(`provider_preference`)를 기기에 저장합니다.
 * Phase 94: 확인 중인 진행 중 AI 추천(가구 id·추천 id·기억한 시각)도 저장해, 앱이 종료돼도 다시 켰을 때 이어서 확인합니다.
 */
@Singleton
class AiMenuPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    companion object {
        // Phase 265: 저장소 키 이름은 저장소가 갖는다(core 가 화면 정책(ui.main)을 가져다 쓰지 않게 옮김)
        const val MENU_CONDITIONS_KEY_PREFIX = "menu_conditions_"

        /** 설정 저장소 키가 가구별 추천 조건인지(`menu_conditions_12`). AI 엔진 선호 같은 다른 키는 남긴다. */
        fun isMenuConditionsKey(name: String): Boolean = name.startsWith(MENU_CONDITIONS_KEY_PREFIX)
    }

    private val keyProviderPreference = stringPreferencesKey("provider_preference")

    val providerPreferenceFlow: Flow<AiProviderPreference> = context.aiMenuDataStore.data.map { prefs ->
        AiProviderPreference.fromWire(prefs[keyProviderPreference])
    }

    suspend fun setProviderPreference(preference: AiProviderPreference) {
        context.aiMenuDataStore.edit { prefs ->
            prefs[keyProviderPreference] = preference.wire
        }
    }

    /**
     * Phase 143: 가구별 추천 조건(인원수·조리 시간·임박 우선·냉장고 재료만) 원문.
     * 형식은 `MenuConditionDefaults.encode()` — 해석은 화면 정책이 한다. 없으면 `null`.
     */
    fun menuConditionsFlow(householdId: Long): Flow<String?> = context.aiMenuDataStore.data.map { prefs ->
        prefs[menuConditionsKey(householdId)]
    }

    suspend fun setMenuConditions(householdId: Long, encoded: String) {
        context.aiMenuDataStore.edit { prefs ->
            prefs[menuConditionsKey(householdId)] = encoded
        }
    }

    private fun menuConditionsKey(householdId: Long) =
        stringPreferencesKey(MENU_CONDITIONS_KEY_PREFIX + householdId)

    /**
     * Phase 259: 모든 가구의 추천 조건(직접 적은 `스타일` 글 포함)을 지운다 — 직접 로그아웃할 때.
     * AI 엔진 선호는 그대로 둔다. 지운 개수를 돌려준다.
     */
    suspend fun clearAllMenuConditions(): Int {
        var removed = 0
        context.aiMenuDataStore.edit { prefs ->
            val keys = prefs.asMap().keys.filter { isMenuConditionsKey(it.name) }
            keys.forEach { prefs.remove(it) }
            removed = keys.size
        }
        return removed
    }

    /** Phase 94: 진행 중 AI 추천 기억. 없거나 일부만 있으면 `null`. */
    data class PendingRecommendation(val householdId: Long, val recommendationId: Long, val savedAtMs: Long)

    private val keyPendingHouseholdId = longPreferencesKey("pending_menu_household_id")
    private val keyPendingRecommendationId = longPreferencesKey("pending_menu_recommendation_id")
    private val keyPendingSavedAt = longPreferencesKey("pending_menu_saved_at_ms")

    suspend fun readPendingRecommendation(): PendingRecommendation? =
        pendingFrom(context.aiMenuDataStore.data.first())

    suspend fun setPendingRecommendation(householdId: Long, recommendationId: Long, savedAtMs: Long) {
        context.aiMenuDataStore.edit { prefs ->
            prefs[keyPendingHouseholdId] = householdId
            prefs[keyPendingRecommendationId] = recommendationId
            prefs[keyPendingSavedAt] = savedAtMs
        }
    }

    /** 끝났거나(성공·실패) 로그아웃하면 지운다. 엔진 선호는 그대로 둔다. */
    suspend fun clearPendingRecommendation() {
        context.aiMenuDataStore.edit { prefs ->
            prefs.remove(keyPendingHouseholdId)
            prefs.remove(keyPendingRecommendationId)
            prefs.remove(keyPendingSavedAt)
        }
    }

    private fun pendingFrom(prefs: Preferences): PendingRecommendation? {
        val hh = prefs[keyPendingHouseholdId] ?: return null
        val rec = prefs[keyPendingRecommendationId] ?: return null
        return PendingRecommendation(hh, rec, prefs[keyPendingSavedAt] ?: 0L)
    }
}
