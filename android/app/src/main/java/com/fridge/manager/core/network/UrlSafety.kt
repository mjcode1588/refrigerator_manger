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
 *
 * Phase 238: 서버(`server/src/ai/agent.rs` `clean_web_url`)·워커(`menu_agent.py` `_clean_web_url`)와
 * 같은 규칙으로 주소 전체와 권한부(호스트·포트)를 먼저 거른다. 닮은꼴 주소
 * (`https://www.10000recipe.com@evil.example/`, `https://evil.example\@www.youtube.com/`)를 막는다.
 */
fun toSafeExternalHttpsUrl(url: String?): String? {
    // Phase 238: 서버와 같은 글자를 앞뒤에서 지운다(U+0085 포함)
    val trimmed = url?.trim { it.isWhitespace() || it == '\u0085' }?.takeIf { it.isNotEmpty() } ?: return null
    // Phase 238: 공백·제어 문자·보이지 않는 방향 문자, 역슬래시가 어디에든 있으면 열지 않는다
    if (trimmed.any { isForbiddenUrlChar(it) }) return null
    val colon = trimmed.indexOf(':')
    if (colon <= 0) return null
    val afterScheme = trimmed.substring(colon + 1)
    if (!afterScheme.startsWith("//")) return null
    val afterSlashes = afterScheme.substring(2)
    val authorityEnd = afterSlashes.indexOfFirst { it == '/' || it == '?' || it == '#' }
    val authorityText = if (authorityEnd < 0) afterSlashes else afterSlashes.substring(0, authorityEnd)
    if (!isSafeWebAuthority(authorityText)) return null
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    val rawScheme = uri.scheme ?: return null
    val scheme = rawScheme.lowercase()
    if (scheme != "http" && scheme != "https") return null
    if (uri.host.isNullOrBlank()) return null
    val rest = trimmed.substring(rawScheme.length) // "://…" 원문
    if (scheme == "http" && uri.port == 80) {
        // Phase 123: http 기본 포트(80)를 그대로 두면 https 연결이 실패하므로 지운다.
        // Phase 126: URI로 다시 조립하면 이미 인코딩된 %가 또 인코딩되므로 원문 권한부에서 ":80"만 지운다.
        val authority = uri.rawAuthority ?: return null
        val start = rest.indexOf(authority).takeIf { it >= 0 } ?: return null
        val strippedAuthority = authority.removeSuffix(":80")
        return "https" + rest.substring(0, start) + strippedAuthority + rest.substring(start + authority.length)
    }
    // 스킴 뒤(":" 부터)는 원문 그대로 둔다
    return "https" + rest
}

/**
 * Phase 238: 주소에 있으면 안 되는 글자(서버 `is_forbidden_url_char`와 같은 표).
 * 역슬래시(브라우저가 `/`로 읽음), U+0020 이하, U+007F~U+00A0, U+1680, U+2000~U+200F,
 * U+2028~U+202F, U+205F~U+206F, U+3000, U+FEFF.
 */
private fun isForbiddenUrlChar(c: Char): Boolean =
    c == '\\' ||
        c <= '\u0020' ||
        (c >= '\u007f' && c <= '\u00a0') ||
        c == '\u1680' ||
        (c >= '\u2000' && c <= '\u200f') ||
        (c >= '\u2028' && c <= '\u202f') ||
        (c >= '\u205f' && c <= '\u206f') ||
        c == '\u3000' ||
        c == '\ufeff'

private fun isAsciiLetter(c: Char): Boolean = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')

private fun isAsciiDigit(c: Char): Boolean = c >= '0' && c <= '9'

/**
 * Phase 238: 권한부(`//` 뒤, 첫 `/`·`?`·`#` 앞) 검사(서버 `web_url_authority_ok`와 같은 규칙).
 * - `@`(사용자 정보)가 있으면 버린다.
 * - 포트는 `:` 뒤 숫자 1~5자만(번호 제한은 이전과 같이 두지 않는다).
 * - 호스트는 점으로 나눈 마디가 2개 이상, 마디마다 비어 있지 않고 ASCII 영문·숫자·`-`만,
 *   `-`로 시작하거나 끝나지 않고, `xn--`로 시작하지 않는다(한글 도메인·퓨니코드 닮은꼴 차단).
 * - 마지막 마디는 영문 2자 이상(숫자 IP·`0x` 표기 차단). `[v6]`·`localhost`·점 없는 이름·끝 점은
 *   위 규칙으로 모두 걸러지고, `.localhost`로 끝나는 이름도 버린다.
 */
private fun isSafeWebAuthority(authority: String): Boolean {
    if (authority.isEmpty() || authority.contains('@')) return false
    val colon = authority.indexOf(':')
    val host = if (colon < 0) authority else authority.substring(0, colon)
    if (colon >= 0) {
        val port = authority.substring(colon + 1)
        if (port.isEmpty() || port.length > 5 || !port.all { isAsciiDigit(it) }) return false
    }
    val labels = host.split('.')
    if (labels.size < 2) return false
    for (label in labels) {
        if (label.isEmpty()) return false
        if (!label.all { isAsciiLetter(it) || isAsciiDigit(it) || it == '-' }) return false
        if (label.startsWith("-") || label.endsWith("-")) return false
        if (label.startsWith("xn--", ignoreCase = true)) return false
    }
    val last = labels[labels.size - 1]
    if (last.length < 2 || !last.all { isAsciiLetter(it) }) return false
    return !last.equals("localhost", ignoreCase = true)
}
