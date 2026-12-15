package com.fridge.manager.core.notification

import org.junit.Assert.assertEquals
import org.junit.Test

/** Phase 75: 알림을 눌러 연 화면은 처음 생성될 때만 `임박` 목록으로 이동. */
class ExpiryNotificationLaunchTest {

    private fun open(extra: Boolean = true, restored: Boolean = false, history: Boolean = false) =
        ExpiryNotificationLaunch.shouldOpenExpiring(extra, restored, history)

    @Test
    fun `알림으로 처음 열면 임박 목록으로 이동`() {
        assertEquals(true, open())
    }

    @Test
    fun `회전 등으로 다시 만들어지면 이동하지 않음`() {
        assertEquals(false, open(restored = true))
    }

    @Test
    fun `최근 앱 목록에서 다시 열면 이동하지 않음`() {
        assertEquals(false, open(history = true))
    }

    @Test
    fun `알림으로 열지 않았으면 이동하지 않음`() {
        assertEquals(false, open(extra = false))
    }
}
