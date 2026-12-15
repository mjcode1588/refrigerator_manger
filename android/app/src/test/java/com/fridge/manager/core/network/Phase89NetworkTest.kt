package com.fridge.manager.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 89 — 진단 요약(본문·호스트 가림)과 토큰을 붙일 호스트 판단 */
class Phase89NetworkTest {

    @Test
    fun htmlBodyIsSummarizedWithTitleOnly() {
        val html = "<html><head><title>502 Bad Gateway</title></head><body>nginx at 10.0.0.5 secret</body></html>"
        assertEquals("HTML 응답: 502 Bad Gateway", DiagnosticSummaries.nonJsonBodySummary("text/html; charset=utf-8", html))
        assertEquals("HTML 응답", DiagnosticSummaries.nonJsonBodySummary(null, "<html><body>오류</body></html>"))
        // 제목 속 호스트도 가린다
        assertEquals(
            "HTML 응답: Error at <host>",
            DiagnosticSummaries.nonJsonBodySummary("text/html", "<title>Error at myfridges.duckdns.org</title>"),
        )
    }

    @Test
    fun otherNonJsonBodyKeepsOnlyTypeAndLength() {
        val summary = DiagnosticSummaries.nonJsonBodySummary("text/plain", "upstream connect error token=abc")
        assertEquals("JSON 아닌 응답 (text/plain, 32자)", summary)
        assertFalse(summary!!.contains("token"))
        assertNull(DiagnosticSummaries.nonJsonBodySummary("text/plain", "  "))
    }

    @Test
    fun networkMessageHidesHostsAndIps() {
        assertEquals(
            "Failed to connect to <host>/<host>",
            DiagnosticSummaries.redactNetworkMessage("Failed to connect to myfridges.duckdns.org/10.0.0.1:443"),
        )
        assertEquals(
            "Unable to resolve host \"<host>\": No address associated with hostname",
            DiagnosticSummaries.redactNetworkMessage(
                "Unable to resolve host \"api.example.com\": No address associated with hostname",
            ),
        )
        assertEquals("Connection reset", DiagnosticSummaries.redactNetworkMessage("Connection reset"))
        assertNull(DiagnosticSummaries.redactNetworkMessage(null))
    }

    @Test
    fun tokenIsAttachedOnlyToKnownApiHost() {
        assertTrue(TokenAttachPolicy.isAllowedHost("myfridges.duckdns.org", "MyFridges.duckdns.org"))
        assertFalse(TokenAttachPolicy.isAllowedHost("bucket.r2.cloudflarestorage.com", "myfridges.duckdns.org"))
        // 기본 주소를 해석하지 못하면(허용 호스트 모름) 어디에도 붙이지 않는다
        assertFalse(TokenAttachPolicy.isAllowedHost("myfridges.duckdns.org", null))
        assertFalse(TokenAttachPolicy.isAllowedHost("myfridges.duckdns.org", ""))
    }
}
