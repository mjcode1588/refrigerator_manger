package com.fridge.manager.core.network

import com.fridge.manager.core.diagnostics.LaunchConnectionClassifier
import com.fridge.manager.domain.item.AiItemImportException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException

class Phase101DiagnosticHintTest {

    @Test
    fun `앱 예외는 원문을 그대로 싣는다`() {
        val err = AiItemImportException("가져올 품목을 찾지 못했어요.")
        assertEquals("가져올 품목을 찾지 못했어요.", DiagnosticSummaries.exceptionHint(err))
    }

    @Test
    fun `그 밖의 예외는 종류와 호스트·IP를 가린 원문만`() {
        val err = ConnectException("Failed to connect to myfridges.duckdns.org/10.0.0.1:443")
        val hint = DiagnosticSummaries.exceptionHint(err)
        assertTrue(hint.startsWith("ConnectException: "))
        assertFalse(hint.contains("duckdns"))
        assertFalse(hint.contains("10.0.0.1"))
        assertTrue(hint.contains("<host>"))
    }

    @Test
    fun `원문이 없으면 종류만, 길이는 200자까지`() {
        assertEquals("IllegalStateException", DiagnosticSummaries.exceptionHint(IllegalStateException()))
        assertEquals(200, DiagnosticSummaries.exceptionHint(RuntimeException("x".repeat(500))).length)
    }

    @Test
    fun `시작 연결 확인 진단도 같은 규칙`() {
        val result = LaunchConnectionClassifier.classify(
            ConnectException("Failed to connect to api.example.com/192.168.0.10:443"),
            elapsedMs = 1_000L,
        )
        val hint = result.hint.orEmpty()
        assertTrue(hint.startsWith("ConnectException: "))
        assertFalse(hint.contains("example.com"))
        assertFalse(hint.contains("192.168.0.10"))
    }
}
