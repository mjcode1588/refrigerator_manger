package com.fridge.manager.core.notification

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.fridge.manager.core.clipboard.copySensitiveText
import com.fridge.manager.ui.main.SensitiveClipPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Phase 121: 초대 코드 민감 클립, 잠금 화면용 알림 공개 버전. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase121AndroidTest {

    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun copySensitiveText_marksClipSensitive() {
        assertTrue(copySensitiveText(context, SensitiveClipPolicy.INVITE_CODE_LABEL, "ABCD2345"))
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        assertNotNull(clip)
        assertEquals("ABCD2345", clip!!.getItemAt(0).text.toString())
        assertTrue(clip.description.extras.getBoolean(SensitiveClipPolicy.EXTRA_IS_SENSITIVE_KEY, false))
    }

    @Test
    fun expirySummary_isPrivateWithGenericPublicVersion() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        assertTrue(NotificationHelper(context).showExpirySummary("임박 2개", "우유 D-1, 두부 D-2", itemCount = 2))
        val posted = shadowOf(manager).allNotifications.single()
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        val public = posted.publicVersion
        assertNotNull(public)
        val publicText = public.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertEquals("유통기한 임박 품목 2개", publicText)
        val publicTitle = public.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        assertFalse(publicText.contains("우유") || publicTitle.contains("우유"))
    }
}
