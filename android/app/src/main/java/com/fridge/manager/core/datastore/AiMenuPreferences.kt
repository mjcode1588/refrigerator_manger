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

private val Context.aiMenuDataStore by preferencesDataStore(name = "ai_menu_prefs")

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
