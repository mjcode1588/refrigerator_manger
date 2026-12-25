package com.fridge.manager.core.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.fridge.manager.MainActivity
import com.fridge.manager.R
import com.fridge.manager.ui.main.Phase121ExpiryPublicNotification
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NotificationHelper @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun ensureChannel() {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "유통기한·소비기한 임박 알림",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "유통기한이 임박하거나 만료된 식재료 알림을 표시합니다."
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * 요약 알림을 띄운다. Phase 52: 권한이 없거나 알림이 꺼져 있어 보내지 못하면 `false`.
     */
    /** [lines]: Phase 214 — 펼쳤을 때 보일 품목별 줄. 잠금 화면 공개 버전에는 넣지 않는다(개수만). */
    fun showExpirySummary(title: String, body: String, itemCount: Int, lines: List<String> = emptyList()): Boolean {
        if (!NotificationPermissions.canPostNotifications(context)) return false

        ensureChannel()
        val intent = Intent(context, MainActivity::class.java).apply {
            // Phase 100: 앱이 열려 있으면 화면을 다시 만들지 않고 기존 화면의 onNewIntent 로 전달한다
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_EXPIRING, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            1001,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_fridge)
            .setColor(0xFF00685F.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .apply {
                if (lines.size > 1) {
                    val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
                    lines.forEach { style.addLine(it) }
                    setStyle(style)
                }
            }
            // Phase 121: 잠금 화면에는 품목 이름 없이 개수만 보이는 공개 버전
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification_fridge)
                    .setColor(0xFF00685F.toInt())
                    .setContentTitle(Phase121ExpiryPublicNotification.TITLE)
                    .setContentText(Phase121ExpiryPublicNotification.text(itemCount))
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setAutoCancel(true)
                    .setContentIntent(pendingIntent)
                    .build(),
            )
            .build()

        return try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            true
        } catch (e: SecurityException) {
            false
        }
    }

    /** Phase 100: 로그아웃·가구 전환 때 이전 가구 품목이 적힌 요약 알림을 알림창에서 지운다. */
    fun cancelExpirySummary() {
        cancelExpirySummary(context)
    }

    companion object {
        /** Phase 100: 요약 알림 지우기(보낸 적 없으면 아무 일도 하지 않음). */
        fun cancelExpirySummary(context: Context) {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }

        const val CHANNEL_ID = "expiry_alert_channel"
        const val NOTIFICATION_ID = 2001
        const val EXTRA_OPEN_EXPIRING = "open_expiring"
    }
}
