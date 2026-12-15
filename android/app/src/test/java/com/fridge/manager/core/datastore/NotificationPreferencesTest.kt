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
}
