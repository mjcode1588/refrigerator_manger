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
    fun showExpirySummary(title: String, body: String): Boolean {
        if (!NotificationPermissions.canPostNotifications(context)) return false

        ensureChannel()
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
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
            .build()

        return try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            true
        } catch (e: SecurityException) {
            false
        }
    }

    companion object {
        const val CHANNEL_ID = "expiry_alert_channel"
        const val NOTIFICATION_ID = 2001
        const val EXTRA_OPEN_EXPIRING = "open_expiring"
    }
}
