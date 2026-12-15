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
        denials: Int = 0,
    ) = NotificationPermissionState.resolve(sdkInt, granted, enabled, rationale, denials)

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
        assertEquals(NotificationPermissionState.REQUESTABLE, resolve(rationale = true, denials = 1))
    }

    @Test
    fun `설명 불가 거부가 연달아 두 번이면 설정 열기`() {
        assertEquals(NotificationPermissionState.BLOCKED_IN_SETTINGS, resolve(rationale = false, denials = 2))
    }

    // Phase 88: 권한 창을 바깥을 눌러 닫은 첫 거절
    @Test
    fun `설명 불가 거부가 한 번뿐이면 한 번 더 권한 허용`() {
        assertEquals(NotificationPermissionState.REQUESTABLE, resolve(rationale = false, denials = 1))
    }

    @Test
    fun `요청 결과에 따라 설명 불가 거부 횟수를 센다`() {
        // 창을 닫음 → 1, 다시 요청해도 대화상자 없이 거부 → 2 (막힘 확정, 설정 안내)
        val afterDismiss = NotificationPermissionState.afterRequestResult(false, false, 0)
        assertEquals(1, afterDismiss)
        assertEquals(false, NotificationPermissionState.becameBlocked(0, afterDismiss))
        val afterSecond = NotificationPermissionState.afterRequestResult(false, false, afterDismiss)
        assertEquals(2, afterSecond)
        assertEquals(true, NotificationPermissionState.becameBlocked(afterDismiss, afterSecond))
        // 이미 막힌 뒤에는 다시 확정으로 보지 않음(설정을 거듭 열지 않음)
        assertEquals(false, NotificationPermissionState.becameBlocked(2, NotificationPermissionState.afterRequestResult(false, false, 2)))
    }

    @Test
    fun `허용되거나 설명할 수 있는 거부면 횟수를 0으로`() {
        assertEquals(0, NotificationPermissionState.afterRequestResult(true, false, 1))
        assertEquals(0, NotificationPermissionState.afterRequestResult(false, true, 1))
    }

    @Test
    fun `예전 요청 기록만 있으면 한 번 더 요청할 수 있게 1로 본다`() {
        assertEquals(1, NotificationPermissionState.migratedDenials(null, legacyRequested = true))
        assertEquals(0, NotificationPermissionState.migratedDenials(null, legacyRequested = false))
        assertEquals(2, NotificationPermissionState.migratedDenials(2, legacyRequested = true))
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
