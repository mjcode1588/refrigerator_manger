package com.fridge.manager.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.fridge.manager.core.notification.ScheduledAlertTimeStore
import com.fridge.manager.domain.notification.ScheduledAlertTime
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

// Phase 89: 파일이 깨지면 빈 설정(기본값)으로 바꿔 실행할 때마다 종료되지 않게 한다
private val Context.notificationDataStore by preferencesDataStore(
    name = "notification_prefs",
    corruptionHandler = resetPreferencesOnCorruption(),
)

data class NotificationSettings(
    val enabled: Boolean = true,
    val alertDays: Int = 3,
    val hour: Int = 9,
    val minute: Int = 0,
    val includeExpired: Boolean = true,
)

@Singleton
class NotificationPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) : ScheduledAlertTimeStore {
    private val keyEnabled = booleanPreferencesKey("enabled")
    private val keyAlertDays = intPreferencesKey("alert_days")
    private val keyHour = intPreferencesKey("hour")
    private val keyMinute = intPreferencesKey("minute")
    private val keyIncludeExpired = booleanPreferencesKey("include_expired")
    private val keyLastNotifiedDate = stringPreferencesKey("last_notified_date")

    // Phase 52: 마지막으로 WorkManager에 예약한 알림 시각 (설정값과 다르면 다시 예약)
    private val keyScheduledHour = intPreferencesKey("scheduled_hour")
    private val keyScheduledMinute = intPreferencesKey("scheduled_minute")

    val settingsFlow: Flow<NotificationSettings> = context.notificationDataStore.data.map { prefs ->
        NotificationSettings(
            enabled = prefs[keyEnabled] ?: true,
            alertDays = prefs[keyAlertDays] ?: 3,
            hour = prefs[keyHour] ?: 9,
            minute = prefs[keyMinute] ?: 0,
            includeExpired = prefs[keyIncludeExpired] ?: true,
        )
    }

    suspend fun getSettings(): NotificationSettings = settingsFlow.first()

    suspend fun updateSettings(settings: NotificationSettings) {
        updateSettings { settings }
    }

    /**
     * Phase 93: 저장소 `edit` 안에서 지금 저장된 값을 읽어 [transform] 으로 바꾼다.
     * 화면이 들고 있던 이전 값으로 덮어쓰지 않아 연달아 바꿔도 앞의 변경이 사라지지 않는다.
     * 저장 실패(`IOException`)는 호출한 쪽에서 처리한다. 바꾼 뒤 값을 돌려준다.
     */
    suspend fun updateSettings(transform: (NotificationSettings) -> NotificationSettings): NotificationSettings {
        var result = NotificationSettings()
        context.notificationDataStore.edit { prefs ->
            val current = NotificationSettings(
                enabled = prefs[keyEnabled] ?: true,
                alertDays = prefs[keyAlertDays] ?: 3,
                hour = prefs[keyHour] ?: 9,
                minute = prefs[keyMinute] ?: 0,
                includeExpired = prefs[keyIncludeExpired] ?: true,
            )
            val settings = transform(current)
            prefs[keyEnabled] = settings.enabled
            prefs[keyAlertDays] = settings.alertDays
            prefs[keyHour] = settings.hour
            prefs[keyMinute] = settings.minute
            prefs[keyIncludeExpired] = settings.includeExpired
            result = settings
        }
        return result
    }

    suspend fun getLastNotifiedDate(): String? =
        context.notificationDataStore.data.first()[keyLastNotifiedDate]

    suspend fun setLastNotifiedDate(dateIso: String) {
        context.notificationDataStore.edit { prefs ->
            prefs[keyLastNotifiedDate] = dateIso
        }
    }

    /** Phase 75: 로그아웃·세션 만료 때 지워 같은 날 다른 사용자가 로그인해도 그날 알림을 받게 한다. */
    suspend fun clearLastNotifiedDate() {
        context.notificationDataStore.edit { prefs ->
            prefs.remove(keyLastNotifiedDate)
        }
    }

    override suspend fun getScheduledAlertTime(): ScheduledAlertTime? {
        val prefs = context.notificationDataStore.data.first()
        val hour = prefs[keyScheduledHour] ?: return null
        val minute = prefs[keyScheduledMinute] ?: return null
        return ScheduledAlertTime(hour, minute)
    }

    override suspend fun setScheduledAlertTime(time: ScheduledAlertTime) {
        context.notificationDataStore.edit { prefs ->
            prefs[keyScheduledHour] = time.hour
            prefs[keyScheduledMinute] = time.minute
        }
    }

    override suspend fun clearScheduledAlertTime() {
        context.notificationDataStore.edit { prefs ->
            prefs.remove(keyScheduledHour)
            prefs.remove(keyScheduledMinute)
        }
    }
}
