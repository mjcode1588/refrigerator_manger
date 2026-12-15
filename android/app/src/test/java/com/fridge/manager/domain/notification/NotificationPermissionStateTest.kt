package com.fridge.manager.domain.notification

import org.junit.Assert.assertEquals
import org.junit.Test

/** Phase 52: 알림 설정에 보여 줄 권한 상태. */
class NotificationPermissionStateTest {

    private fun resolve(
        sdkInt: Int = 34,
        granted: Boolean = false,
        enabled: Boolean = false,
        rationale: Boolean = false,
        requested: Boolean = false,
    ) = NotificationPermissionState.resolve(sdkInt, granted, enabled, rationale, requested)

    @Test
    fun `권한 허용·알림 켜짐이면 안내 없음`() {
        assertEquals(NotificationPermissionState.GRANTED, resolve(granted = true, enabled = true))
    }

    @Test
    fun `Android 13+ 아직 요청 전이면 권한 허용 버튼`() {
        assertEquals(NotificationPermissionState.REQUESTABLE, resolve())
    }

    @Test
    fun `한 번 거부해 다시 설명할 수 있으면 권한 허용 버튼`() {
        assertEquals(NotificationPermissionState.REQUESTABLE, resolve(rationale = true, requested = true))
    }

    @Test
    fun `다시 묻지 않음으로 거부했으면 설정 열기`() {
        assertEquals(NotificationPermissionState.BLOCKED_IN_SETTINGS, resolve(rationale = false, requested = true))
    }

    @Test
    fun `권한은 있지만 시스템 설정에서 알림을 껐으면 설정 열기`() {
        assertEquals(NotificationPermissionState.BLOCKED_IN_SETTINGS, resolve(granted = true, enabled = false))
    }

    @Test
    fun `Android 12 이하는 런타임 권한 없이 알림 켜짐 여부만 본다`() {
        assertEquals(NotificationPermissionState.GRANTED, resolve(sdkInt = 32, granted = false, enabled = true))
        assertEquals(NotificationPermissionState.BLOCKED_IN_SETTINGS, resolve(sdkInt = 32, granted = false, enabled = false))
    }

    // Phase 75: 유통기한 채널만 끈 경우
    @Test
    fun `앱 알림과 채널이 켜져 있으면 유통기한 알림 켜짐`() {
        assertEquals(true, NotificationPermissionState.expiryNotificationsEnabled(true, 3))
    }

    @Test
    fun `유통기한 채널만 끄면 꺼짐으로 본다`() {
        assertEquals(
            false,
            NotificationPermissionState.expiryNotificationsEnabled(true, NotificationPermissionState.CHANNEL_IMPORTANCE_NONE),
        )
    }

    @Test
    fun `채널을 아직 만들지 않았으면 앱 알림 설정만 따른다`() {
        assertEquals(true, NotificationPermissionState.expiryNotificationsEnabled(true, null))
        assertEquals(false, NotificationPermissionState.expiryNotificationsEnabled(false, null))
    }

    @Test
    fun `앱 알림을 끄면 채널이 켜져 있어도 꺼짐`() {
        assertEquals(false, NotificationPermissionState.expiryNotificationsEnabled(false, 3))
    }
}
