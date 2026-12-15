package com.fridge.manager.core.datastore

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences

/**
 * Phase 89: DataStore 설정 파일이 깨졌을 때(`CorruptionException`) 빈 설정으로 바꾼다.
 * 처리기가 없으면 읽을 때마다 예외가 나 앱이 실행할 때마다 종료될 수 있다.
 */
internal fun resetPreferencesOnCorruption(): ReplaceFileCorruptionHandler<Preferences> =
    ReplaceFileCorruptionHandler { emptyPreferences() }
