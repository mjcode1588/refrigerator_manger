package com.fridge.manager.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.fridge.manager.domain.menu.AiProviderPreference
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

// Phase 89: 파일이 깨지면 빈 설정(기본값)으로 바꿔 실행할 때마다 종료되지 않게 한다
private val Context.aiMenuDataStore by preferencesDataStore(
    name = "ai_menu_prefs",
    corruptionHandler = resetPreferencesOnCorruption(),
)

/** Phase 24: 마지막으로 선택한 AI 엔진 선호(`provider_preference`)를 기기에 저장합니다. */
@Singleton
class AiMenuPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val keyProviderPreference = stringPreferencesKey("provider_preference")

    val providerPreferenceFlow: Flow<AiProviderPreference> = context.aiMenuDataStore.data.map { prefs ->
        AiProviderPreference.fromWire(prefs[keyProviderPreference])
    }

    suspend fun setProviderPreference(preference: AiProviderPreference) {
        context.aiMenuDataStore.edit { prefs ->
            prefs[keyProviderPreference] = preference.wire
        }
    }
}
