package com.fridge.manager.core.network

import org.junit.Assert.assertEquals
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
        assertEquals("https://u%40x@shop.test/p", toSafeExternalHttpsUrl("http://u%40x@shop.test:80/p"))
        // https 443은 손대지 않음
        assertEquals("https://shop.test:443/p", toSafeExternalHttpsUrl("https://shop.test:443/p"))
    }
}
