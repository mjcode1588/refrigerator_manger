package com.fridge.manager.domain.notification

/** Phase 52 — 알림 설정 화면에 보여 줄 알림 권한 상태. */
enum class NotificationPermissionState {
    /** 알림을 보낼 수 있음 (안내 없음). */
    GRANTED,

    /** Android 13+ 권한이 없고, 앱에서 다시 요청할 수 있음 → `권한 허용`. */
    REQUESTABLE,

    /** 권한을 다시 묻지 않음으로 거부했거나 시스템 설정에서 알림을 껐음 → `설정 열기`. */
    BLOCKED_IN_SETTINGS,
    ;

    companion object {
        private const val TIRAMISU = 33

        /**
         * @param sdkInt `Build.VERSION.SDK_INT`
         * @param permissionGranted `POST_NOTIFICATIONS` 허용 여부 (13 미만은 무시)
         * @param notificationsEnabled `NotificationManagerCompat.areNotificationsEnabled()`
         * @param shouldShowRationale `shouldShowRequestPermissionRationale(POST_NOTIFICATIONS)`
         * @param requestedBefore 이 앱에서 권한을 한 번이라도 요청했는지
         */
        fun resolve(
            sdkInt: Int,
            permissionGranted: Boolean,
            notificationsEnabled: Boolean,
            shouldShowRationale: Boolean,
            requestedBefore: Boolean,
        ): NotificationPermissionState = when {
            sdkInt >= TIRAMISU && !permissionGranted ->
                // 요청한 적이 있는데 다시 설명할 수 없으면 시스템이 더 이상 대화상자를 띄우지 않는다
                if (requestedBefore && !shouldShowRationale) BLOCKED_IN_SETTINGS else REQUESTABLE
            !notificationsEnabled -> BLOCKED_IN_SETTINGS
            else -> GRANTED
        }
    }
}
