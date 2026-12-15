package com.fridge.manager.core.notification

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.fridge.manager.domain.notification.NotificationPermissionState

/**
 * Phase 52 — 알림 권한 확인·요청 기록·시스템 설정 이동.
 *
 * "다시 묻지 않음" 거부는 `shouldShowRequestPermissionRationale`만으로는 첫 요청 전과 구분되지 않아,
 * 앱에서 권한을 요청한 적이 있는지를 따로 기록한다.
 * Phase 88: 권한 창을 바깥을 눌러 닫아도 같은 결과(거부 + 설명 불가)라, 요청 결과가 그렇게 연달아 두 번
 * 돌아왔을 때만 `설정 열기`로 안내한다.
 */
object NotificationPermissions {
    private const val PREFS = "notification_permission"
    private const val KEY_REQUESTED = "post_notifications_requested"

    fun isPermissionGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED

    /** 실제로 알림을 띄울 수 있는지 (권한 + 앱 알림 켜짐 + Phase 75 유통기한 채널 켜짐). */
    fun canPostNotifications(context: Context): Boolean =
        isPermissionGranted(context) && expiryNotificationsEnabled(context)

    /** Phase 75: 앱 알림과 유통기한 채널([NotificationHelper.CHANNEL_ID])이 모두 켜졌는지 (minSdk 26이라 채널 API 사용 가능). */
    fun expiryNotificationsEnabled(context: Context): Boolean {
        val manager = NotificationManagerCompat.from(context)
        return NotificationPermissionState.expiryNotificationsEnabled(
            appNotificationsEnabled = manager.areNotificationsEnabled(),
            channelImportance = manager.getNotificationChannel(NotificationHelper.CHANNEL_ID)?.importance,
        )
    }

    private const val KEY_DENIALS = "post_notifications_denied_without_rationale"

    /** Phase 88: 요청 결과가 "거부 + 다시 설명 불가"로 연달아 돌아온 횟수 (Phase 52 기록만 있으면 1). */
    fun deniedWithoutRationale(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = if (prefs.contains(KEY_DENIALS)) prefs.getInt(KEY_DENIALS, 0) else null
        return NotificationPermissionState.migratedDenials(stored, prefs.getBoolean(KEY_REQUESTED, false))
    }

    /**
     * Phase 88: 권한 요청 결과를 기록한다. 권한 창을 바깥을 눌러 닫은 첫 거절은 막힘으로 보지 않고,
     * 이번 결과로 처음 막힘이 확정됐으면 `true` (호출 측이 시스템 알림 설정을 연다).
     */
    fun recordRequestResult(activity: Activity?, context: Context, granted: Boolean): Boolean {
        val previous = deniedWithoutRationale(context)
        val next = NotificationPermissionState.afterRequestResult(
            granted = granted,
            shouldShowRationale = shouldShowRationale(activity),
            previousDenials = previous,
        )
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_REQUESTED, true)
            .putInt(KEY_DENIALS, next)
            .apply()
        return NotificationPermissionState.becameBlocked(previous, next)
    }

    private fun shouldShowRationale(activity: Activity?): Boolean =
        activity != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.POST_NOTIFICATIONS,
            )

    fun currentState(activity: Activity?, context: Context): NotificationPermissionState {
        return NotificationPermissionState.resolve(
            sdkInt = Build.VERSION.SDK_INT,
            permissionGranted = isPermissionGranted(context),
            notificationsEnabled = expiryNotificationsEnabled(context),
            shouldShowRationale = shouldShowRationale(activity),
            deniedWithoutRationale = deniedWithoutRationale(context),
        )
    }

    /** 앱 알림 설정 화면 열기 (실패하면 앱 정보 화면). */
    fun openAppNotificationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { context.startActivity(intent) }.isSuccess
        if (!opened) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }
}
