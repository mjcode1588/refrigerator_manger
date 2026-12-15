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

        /** `NotificationManager.IMPORTANCE_NONE` (채널을 끈 상태). */
        const val CHANNEL_IMPORTANCE_NONE = 0

        /**
         * Phase 75 — 유통기한 알림이 실제로 보이는지 (앱 알림 + 유통기한 채널).
         * 앱 알림은 켜고 유통기한 채널만 끄면 `notify()`가 조용히 버려지므로 채널 중요도도 확인한다.
         *
         * @param appNotificationsEnabled `NotificationManagerCompat.areNotificationsEnabled()`
         * @param channelImportance 유통기한 채널 중요도 (아직 만들지 않았으면 null — 보낼 때 기본 중요도로 만든다)
         */
        fun expiryNotificationsEnabled(appNotificationsEnabled: Boolean, channelImportance: Int?): Boolean =
            appNotificationsEnabled && channelImportance != CHANNEL_IMPORTANCE_NONE

        /**
         * Phase 88: 요청 결과가 "거부 + 다시 설명 불가"로 연달아 이만큼 돌아오면 시스템이 더 이상 대화상자를
         * 띄우지 않는다고 본다. 권한 창을 바깥을 눌러 닫은 첫 거절도 같은 결과라, 한 번은 더 요청하게 둔다.
         */
        const val BLOCKED_AFTER_DENIALS = 2

        /**
         * @param sdkInt `Build.VERSION.SDK_INT`
         * @param permissionGranted `POST_NOTIFICATIONS` 허용 여부 (13 미만은 무시)
         * @param notificationsEnabled 앱 알림과 유통기한 채널이 모두 켜졌는지 ([expiryNotificationsEnabled])
         * @param shouldShowRationale `shouldShowRequestPermissionRationale(POST_NOTIFICATIONS)`
         * @param deniedWithoutRationale 요청 결과가 "거부 + 설명 불가"로 연달아 돌아온 횟수 ([afterRequestResult])
         */
        fun resolve(
            sdkInt: Int,
            permissionGranted: Boolean,
            notificationsEnabled: Boolean,
            shouldShowRationale: Boolean,
            deniedWithoutRationale: Int,
        ): NotificationPermissionState = when {
            sdkInt >= TIRAMISU && !permissionGranted ->
                // 설명할 수 있으면 다시 물을 수 있다. 설명 불가 거부가 한 번뿐이면(창을 그냥 닫았을 수 있음) 한 번 더 묻는다
                if (!shouldShowRationale && deniedWithoutRationale >= BLOCKED_AFTER_DENIALS) {
                    BLOCKED_IN_SETTINGS
                } else {
                    REQUESTABLE
                }
            !notificationsEnabled -> BLOCKED_IN_SETTINGS
            else -> GRANTED
        }

        /**
         * Phase 88: 권한 요청 결과를 받은 뒤의 "설명 불가 거부" 연속 횟수. 허용되거나 설명할 수 있으면 0으로 돌린다.
         */
        fun afterRequestResult(granted: Boolean, shouldShowRationale: Boolean, previousDenials: Int): Int = when {
            granted || shouldShowRationale -> 0
            else -> (previousDenials + 1).coerceAtMost(BLOCKED_AFTER_DENIALS)
        }

        /** Phase 88: 이 결과로 처음 막힘이 확정됐으면 `true` → 바로 시스템 알림 설정으로 안내한다. */
        fun becameBlocked(previousDenials: Int, newDenials: Int): Boolean =
            previousDenials < BLOCKED_AFTER_DENIALS && newDenials >= BLOCKED_AFTER_DENIALS

        /** Phase 88: 예전 기록(요청한 적 있음)만 있으면 한 번은 더 요청할 수 있게 1로 본다. */
        fun migratedDenials(storedDenials: Int?, legacyRequested: Boolean): Int =
            storedDenials ?: if (legacyRequested) 1 else 0
    }
}
