package com.fridge.manager.core.network

import java.net.URI

/**
 * 외부 브라우저로 열기 전 안전한 웹 URL(http/https 및 유효한 호스트)인지 검증한다.
 * Phase 121: `http` 주소는 열기 전에 [toSafeExternalHttpsUrl]로 `https`로 올린다.
 */
fun isSafeExternalWebUrl(url: String?): Boolean = toSafeExternalHttpsUrl(url) != null

/**
 * Phase 121: 외부 브라우저로 열 주소. `https`는 그대로(앞뒤 공백 제거), `http`는 `https`로 올리고,
 * 그 밖의 스킴(`javascript`·`intent`·`file`·`data` 등)이나 호스트가 없으면 `null`.
 */
fun toSafeExternalHttpsUrl(url: String?): String? {
    val trimmed = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    val rawScheme = uri.scheme ?: return null
    val scheme = rawScheme.lowercase()
    if (scheme != "http" && scheme != "https") return null
    if (uri.host.isNullOrBlank()) return null
    // 스킴 뒤(":" 부터)는 원문 그대로 둔다
    return "https" + trimmed.substring(rawScheme.length)
}
