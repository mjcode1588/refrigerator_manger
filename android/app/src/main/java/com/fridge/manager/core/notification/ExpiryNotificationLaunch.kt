package com.fridge.manager.core.notification

/**
 * Phase 75 — 알림을 눌러 연 화면에서 `임박` 목록으로 이동할지 (순수 함수).
 *
 * 화면 회전 등으로 Activity가 다시 만들어지면 같은 Intent가 다시 전달되므로, 처음 생성될 때
 * (`savedInstanceState == null`)만 처리한다. 최근 앱 목록에서 다시 연 경우
 * (`FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`)에도 예전 알림 Intent가 재사용되므로 처리하지 않는다.
 */
object ExpiryNotificationLaunch {
    fun shouldOpenExpiring(
        hasOpenExpiringExtra: Boolean,
        restoredFromSavedState: Boolean,
        launchedFromHistory: Boolean,
    ): Boolean = hasOpenExpiringExtra && !restoredFromSavedState && !launchedFromHistory

    /**
     * Phase 100: 알림으로 `임박` 목록을 열 때마다 요청 번호를 올린다(이미 열려 있는 화면에서도 다시 열리게).
     * 열 요청이 아니면 그대로 둔다.
     */
    fun nextOpenRequest(current: Int, open: Boolean): Int = if (open) current + 1 else current
}
