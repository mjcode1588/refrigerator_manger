package com.fridge.manager.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase123UrlPortTest {
    @Test
    fun httpDefaultPortIsDroppedWhenUpgrading() {
        // Phase 123: http://host:80 → https://host (포트 80을 남기면 https 연결 실패)
        assertEquals("https://shop.test/p?q=1#a", toSafeExternalHttpsUrl("http://shop.test:80/p?q=1#a"))
        // 다른 포트는 원문 그대로
        assertEquals("https://shop.test:8443/p", toSafeExternalHttpsUrl("http://shop.test:8443/p"))
        // Phase 126: 이미 인코딩된 문자는 다시 인코딩하지 않음
        assertEquals(
            "https://shop.test/a%20b?q=%EA%B9%80%26x#f%20g",
            toSafeExternalHttpsUrl("http://shop.test:80/a%20b?q=%EA%B9%80%26x#f%20g"),
        )
        // Phase 238: 사용자 정보(`@` 앞부분)가 있는 주소는 열지 않는다 (이전에는 그대로 통과)
        assertNull(toSafeExternalHttpsUrl("http://u%40x@shop.test:80/p"))
        // https 443은 손대지 않음
        assertEquals("https://shop.test:443/p", toSafeExternalHttpsUrl("https://shop.test:443/p"))
    }

    // Phase 238: 서버(`server/tests/fixtures/phase238_cases.json`)와 같은 주소 표.
    // 앱은 http 를 늘 https 로 올리고 스킴을 소문자 `https` 로 바꿔 돌려준다(그 밖의 글자는 원문 그대로).
    @Test
    fun phase238_safeUrlsPassUnchangedExceptScheme() {
        val cases = listOf(
            "https://www.10000recipe.com/recipe/1" to "https://www.10000recipe.com/recipe/1",
            "https://www.youtube.com/watch?v=abc123#t=10" to "https://www.youtube.com/watch?v=abc123#t=10",
            "https://search.shopping.naver.com/search/all?query=%EB%91%90%EB%B6%80" to "https://search.shopping.naver.com/search/all?query=%EB%91%90%EB%B6%80",
            "https://www.coupang.com/np/search?q=%EB%8C%80%ED%8C%8C&channel=user" to "https://www.coupang.com/np/search?q=%EB%8C%80%ED%8C%8C&channel=user",
            "https://emart.ssg.com/search.ssg?query=%EC%96%91%ED%8C%8C" to "https://emart.ssg.com/search.ssg?query=%EC%96%91%ED%8C%8C",
            "https://www.10000recipe.com/recipe/list.html?q=두부조림" to "https://www.10000recipe.com/recipe/list.html?q=두부조림",
            "https://example.com/레시피/두부조림" to "https://example.com/레시피/두부조림",
            "https://example.com/%EB%A0%88%EC%8B%9C%ED%94%BC/1" to "https://example.com/%EB%A0%88%EC%8B%9C%ED%94%BC/1",
            "HTTPS://WWW.YouTube.COM/watch?v=a" to "https://WWW.YouTube.COM/watch?v=a",
            "https://shop.example.co.kr:443/p" to "https://shop.example.co.kr:443/p",
            "https://shop.example.com:8443/p" to "https://shop.example.com:8443/p",
            "  https://example.com/a  " to "https://example.com/a",
            "https://example.com" to "https://example.com",
            "https://example.com?x=1" to "https://example.com?x=1",
            "https://example.com#f" to "https://example.com#f",
            "https://a-b.example.com/x@y" to "https://a-b.example.com/x@y",
            "https://example.com/?next=https://other.example/@x" to "https://example.com/?next=https://other.example/@x",
            "http://www.10000recipe.com/recipe/1" to "https://www.10000recipe.com/recipe/1",
            "HTTP://Example.com/a?b=c#d" to "https://Example.com/a?b=c#d",
        )
        for ((input, expected) in cases) {
            assertEquals(input, expected, toSafeExternalHttpsUrl(input))
            assertTrue(input, isSafeExternalWebUrl(input))
        }
    }

    // Phase 238: 사용자 정보·역슬래시·IP·localhost·점 없는 이름·퓨니코드·한글 도메인·끝 점·
    // 잘못된 포트·공백과 제어 문자·https/http 가 아닌 스킴은 모두 null.
    @Test
    fun phase238_unsafeAuthoritiesAreRejected() {
        val cases = listOf(
            "https://www.10000recipe.com@evil.example/x",
            "https://evil.example\\@www.youtube.com/",
            "https://www.youtube.com\\.evil.example/",
            "https://example.com/a\\b",
            "https://user:pass@example.com/",
            "https://user@example.com/",
            "http://www.10000recipe.com@evil.example/x",
            "https://127.0.0.1/x",
            "https://8.8.8.8",
            "https://[::1]/x",
            "https://[2001:db8::1]:443/",
            "https://2130706433/",
            "https://0x7f.0.0.1/",
            "https://127.0.0.0x1/",
            "https://127.1/",
            "http://127.0.0.1/x",
            "https://localhost/x",
            "https://LOCALHOST:8443/",
            "https://foo.localhost/",
            "https://intranet/x",
            "https://xn--80ak6aa92e.com/",
            "https://www.xn--oi2b61z32a.kr/",
            "https://XN--80ak6aa92e.com/",
            "https://example.xn--p1ai/",
            "https://한글도메인.kr/",
            "https://ex\u0430mple.com/",
            "https://www.youtube.com./",
            "https://example..com/",
            "https://.example.com/",
            "https://example.com:/",
            "https://example.com:abc/",
            "https://example.com:123456/",
            "https://example.com:443:443/",
            "https://exam ple.com/",
            "https://example.com/a b",
            "https://example.com/a\tb",
            "https://example.com/a\nb",
            "https://example.com/\u202egpj.exe",
            "https://exam\u200bple.com/",
            "https://example.com/a\u00a0b",
            "https://example.com/\ufeff",
            "https://-bad.example.com/",
            "https://bad-.example.com/",
            "https://exa_mple.com/",
            "https://%65xample.com/",
            "https:///nohost",
            "https://",
            "https:example.com",
            "https:/example.com/x",
            "javascript:alert(1)",
            "ftp://example.com/x",
            "//example.com/x",
            "example.com/x",
            "",
            "   ",
        )
        for (input in cases) {
            assertNull(input, toSafeExternalHttpsUrl(input))
            assertFalse(input, isSafeExternalWebUrl(input))
        }
        assertNull(toSafeExternalHttpsUrl(null))
    }
}
