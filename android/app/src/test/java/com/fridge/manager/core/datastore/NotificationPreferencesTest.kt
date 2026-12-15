package com.fridge.manager.core.datastore

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 75 — 로그아웃 때 마지막 알림 날짜를 지워 같은 날 다른 사용자도 알림을 받게 한다.
 * (코루틴 람다가 클래스 파일 이름에 메서드 이름을 쓰므로 테스트 이름은 ASCII로 둔다.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NotificationPreferencesTest {

    private val prefs = NotificationPreferences(ApplicationProvider.getApplicationContext<Application>())

    @Test
    fun clearLastNotifiedDate_removesOnlyLastNotifiedDate() = runBlocking {
        prefs.updateSettings(NotificationSettings(enabled = true, alertDays = 2, hour = 8, minute = 30))
        prefs.setLastNotifiedDate("2026-12-15")
        assertEquals("2026-12-15", prefs.getLastNotifiedDate())

        prefs.clearLastNotifiedDate()

        assertNull(prefs.getLastNotifiedDate())
        assertEquals(NotificationSettings(enabled = true, alertDays = 2, hour = 8, minute = 30), prefs.getSettings())
    }

    /** Phase 93: 변환은 저장소 안의 지금 값에 적용되어 연달아 바꿔도 앞의 변경이 남는다. */
    @Test
    fun updateSettingsTransform_keepsEarlierChanges() = runBlocking {
        prefs.updateSettings(NotificationSettings())
        val stale = prefs.getSettings()

        prefs.updateSettings { it.copy(alertDays = 7) }
        val result = prefs.updateSettings { it.copy(hour = 18, minute = 0) }

        assertEquals(NotificationSettings(alertDays = 7, hour = 18, minute = 0), result)
        assertEquals(result, prefs.getSettings())
        // 화면이 들고 있던 이전 값(stale)과 달리 두 변경이 모두 남는다
        assertEquals(3, stale.alertDays)
    }
}
