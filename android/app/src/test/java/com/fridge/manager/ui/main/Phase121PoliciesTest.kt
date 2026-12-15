package com.fridge.manager.ui.main

import com.fridge.manager.core.network.toSafeExternalHttpsUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 121: 외부 링크 https, 영상 플레이어 이동 범위, 민감 클립, 인증 화면 캡처 방지, 잠금 화면 알림 문구. */
class Phase121PoliciesTest {

    @Test
    fun externalUrl_upgradesHttpToHttps_andRejectsOtherSchemes() {
        assertEquals("https://shop.test/p?q=1", toSafeExternalHttpsUrl(" http://shop.test/p?q=1 "))
        assertEquals("https://shop.test/p", toSafeExternalHttpsUrl("HTTP://shop.test/p"))
        assertEquals("https://www.10000recipe.com/recipe/1", toSafeExternalHttpsUrl("https://www.10000recipe.com/recipe/1"))
        assertNull(toSafeExternalHttpsUrl("javascript:alert(1)"))
        assertNull(toSafeExternalHttpsUrl("intent://scan/#Intent;end"))
        assertNull(toSafeExternalHttpsUrl("file:///etc/passwd"))
        assertNull(toSafeExternalHttpsUrl("ftp://host/file"))
        assertNull(toSafeExternalHttpsUrl("http:///nohost"))
        assertNull(toSafeExternalHttpsUrl(null))
    }

    @Test
    fun pageNavigation_allowsOnlyYoutubeDomainsOverHttps() {
        assertTrue(Phase121PlayerNavigation.isAllowedPageNavigation("https://www.youtube-nocookie.com/embed/abc"))
        assertTrue(Phase121PlayerNavigation.isAllowedPageNavigation("https://youtube.com/watch?v=abc"))
        assertTrue(Phase121PlayerNavigation.isAllowedPageNavigation("https://m.youtube.com/watch?v=abc"))
        assertFalse(Phase121PlayerNavigation.isAllowedPageNavigation("http://www.youtube.com/watch?v=abc"))
        assertFalse(Phase121PlayerNavigation.isAllowedPageNavigation("https://accounts.google.com/signin"))
        assertFalse(Phase121PlayerNavigation.isAllowedPageNavigation("https://i.ytimg.com/vi/x/hq.jpg"))
        assertFalse(Phase121PlayerNavigation.isAllowedPageNavigation("https://youtube.com.evil.com/"))
        assertFalse(Phase121PlayerNavigation.isAllowedPageNavigation("https://notyoutube.com/"))
        assertFalse(Phase121PlayerNavigation.isAllowedPageNavigation(null))
    }

    @Test
    fun mainFrameNavigation_opensOtherLinksExternallyOnlyOnGesture() {
        assertEquals(
            PlayerNavigationDecision.Allow,
            Phase121PlayerNavigation.decideNavigation("https://www.youtube.com/watch?v=abc", isMainFrame = true, hasGesture = true),
        )
        assertEquals(
            PlayerNavigationDecision.OpenExternal("https://www.google.com/search?q=x"),
            Phase121PlayerNavigation.decideNavigation("https://www.google.com/search?q=x", isMainFrame = true, hasGesture = true),
        )
        assertEquals(
            PlayerNavigationDecision.OpenExternal("https://example.com/"),
            Phase121PlayerNavigation.decideNavigation("http://example.com/", isMainFrame = true, hasGesture = true),
        )
        assertEquals(
            PlayerNavigationDecision.Block,
            Phase121PlayerNavigation.decideNavigation("https://www.google.com/", isMainFrame = true, hasGesture = false),
        )
        assertEquals(
            PlayerNavigationDecision.Block,
            Phase121PlayerNavigation.decideNavigation("intent://x#Intent;end", isMainFrame = true, hasGesture = true),
        )
    }

    @Test
    fun subframeAndSubresource_keepWideAllowlist() {
        assertEquals(
            PlayerNavigationDecision.Allow,
            Phase121PlayerNavigation.decideNavigation("https://accounts.google.com/x", isMainFrame = false, hasGesture = false),
        )
        assertEquals(
            PlayerNavigationDecision.Block,
            Phase121PlayerNavigation.decideNavigation("https://evil.com/", isMainFrame = false, hasGesture = true),
        )
        assertTrue(Phase121PlayerNavigation.allowSubresource("https://rr1---sn-abc.googlevideo.com/videoplayback"))
        assertTrue(Phase121PlayerNavigation.allowSubresource("data:image/png;base64,AAAA"))
        assertFalse(Phase121PlayerNavigation.allowSubresource("https://evil.com/track.js"))
        assertFalse(Phase121PlayerNavigation.allowSubresource("http://www.youtube.com/x"))
    }

    @Test
    fun sensitiveClip_secureWindow_andPublicNotificationText() {
        assertEquals("android.content.extra.IS_SENSITIVE", SensitiveClipPolicy.EXTRA_IS_SENSITIVE_KEY)
        assertTrue(SensitiveClipPolicy.usesPlatformExtra(33))
        assertFalse(SensitiveClipPolicy.usesPlatformExtra(32))
        assertTrue(Phase121SecureAuthWindow.shouldSecure(isLoggedIn = false))
        assertFalse(Phase121SecureAuthWindow.shouldSecure(isLoggedIn = true))
        assertEquals("유통기한 임박 품목 3개", Phase121ExpiryPublicNotification.text(3))
        assertEquals("유통기한 임박 품목 0개", Phase121ExpiryPublicNotification.text(-1))
    }
}
