package com.fridge.manager.ui.main

import com.fridge.manager.core.network.toSafeExternalHttpsUrl
import com.fridge.manager.domain.menu.TodayMenuLogic
import java.net.URI
import java.util.Locale

/**
 * Phase 121: 초대 코드처럼 남에게 보이면 안 되는 텍스트를 클립보드에 넣을 때의 민감 표시.
 * Android 13(API 33)+는 `ClipDescription.EXTRA_IS_SENSITIVE`, 그 이전은 같은 이름의 문자열 키를 쓴다
 * (일부 키보드·클립보드 앱이 이전 버전에서도 이 키를 읽는다).
 */
object SensitiveClipPolicy {
    /** `ClipDescription.EXTRA_IS_SENSITIVE`와 같은 값. */
    const val EXTRA_IS_SENSITIVE_KEY = "android.content.extra.IS_SENSITIVE"
    const val PLATFORM_EXTRA_MIN_SDK = 33
    const val INVITE_CODE_LABEL = "초대 코드"

    fun usesPlatformExtra(sdkInt: Int): Boolean = sdkInt >= PLATFORM_EXTRA_MIN_SDK
}

/** Phase 121: 영상 플레이어 WebView 안 이동·요청을 어떻게 처리할지. */
sealed interface PlayerNavigationDecision {
    /** WebView 안에서 그대로 진행. */
    data object Allow : PlayerNavigationDecision

    /** WebView에서는 막고 외부 브라우저로 연다([url]은 `https`로 올린 주소). */
    data class OpenExternal(val url: String) : PlayerNavigationDecision

    /** 막기만 한다. */
    data object Block : PlayerNavigationDecision
}

/**
 * Phase 121: 영상 플레이어 WebView 규칙.
 *
 * - 페이지 이동(메인 프레임): `https`의 `youtube-nocookie.com`·`youtube.com`(하위 도메인 포함)만 WebView 안에서.
 *   그 밖의 http/https 주소는 사용자가 누른 경우에만 외부 브라우저(`https`로 올려서), 나머지는 막음.
 * - 하위 프레임 이동·리소스 요청: 기존 넓은 허용 목록(`TodayMenuLogic.YOUTUBE_PLAYER_ALLOWED_DOMAINS`)만.
 */
object Phase121PlayerNavigation {
    val PAGE_NAVIGATION_DOMAINS: List<String> = listOf("youtube-nocookie.com", "youtube.com")

    fun isAllowedPageNavigation(url: String?): Boolean {
        val trimmed = url?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.')?.takeIf { it.isNotEmpty() } ?: return false
        return PAGE_NAVIGATION_DOMAINS.any { host == it || host.endsWith(".$it") }
    }

    /** `shouldOverrideUrlLoading` 판단. */
    fun decideNavigation(url: String?, isMainFrame: Boolean, hasGesture: Boolean): PlayerNavigationDecision {
        if (!isMainFrame) {
            return if (TodayMenuLogic.isAllowedPlayerUrl(url)) PlayerNavigationDecision.Allow else PlayerNavigationDecision.Block
        }
        if (isAllowedPageNavigation(url)) return PlayerNavigationDecision.Allow
        val external = toSafeExternalHttpsUrl(url) ?: return PlayerNavigationDecision.Block
        return if (hasGesture) PlayerNavigationDecision.OpenExternal(external) else PlayerNavigationDecision.Block
    }

    /** `shouldInterceptRequest` 판단(하위 리소스): http/https는 넓은 허용 목록만, 그 밖의 스킴은 WebView 기본 처리. */
    fun allowSubresource(url: String?): Boolean {
        val scheme = url?.trim()?.substringBefore(':', "")?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return true
        return TodayMenuLogic.isAllowedPlayerUrl(url)
    }
}

/** Phase 121: 인증 화면 캡처 방지 — 로그아웃 상태의 로그인·가입 입력 화면에서만 `FLAG_SECURE`. */
object Phase121SecureAuthWindow {
    fun shouldSecure(isLoggedIn: Boolean): Boolean = !isLoggedIn
}

/** Phase 121: 잠금 화면에 보일 유통기한 알림 공개 버전(품목 이름 없이 개수만). */
object Phase121ExpiryPublicNotification {
    const val TITLE = "유통기한 알림"

    fun text(itemCount: Int): String = "유통기한 임박 품목 ${itemCount.coerceAtLeast(0)}개"
}
