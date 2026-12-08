package com.fridge.manager.core.network

import java.net.URI

/**
 * 외부 브라우저로 열기 전 안전한 웹 URL(http/https 및 유효한 호스트)인지 검증한다.
 */
fun isSafeExternalWebUrl(url: String?): Boolean {
    val trimmed = url?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase() ?: return false
    if (scheme != "http" && scheme != "https") return false
    return !uri.host.isNullOrBlank()
}
