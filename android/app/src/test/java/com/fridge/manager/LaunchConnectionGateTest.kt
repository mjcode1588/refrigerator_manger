package com.fridge.manager

import com.fridge.manager.core.diagnostics.DiagnosticErrorKind
import com.fridge.manager.core.diagnostics.DiagnosticLogStore
import com.fridge.manager.core.diagnostics.LaunchConnectionClassifier
import com.fridge.manager.data.repository.ServerUnavailableException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class LaunchConnectionGateTest {

    @Test
    fun `classifies UnknownHostException as DNS failure`() {
        val result = LaunchConnectionClassifier.classify(
            err = UnknownHostException("Unable to resolve host myfridges.duckdns.org"),
            elapsedMs = 1_240L,
            isNetworkAvailable = true,
        )
        assertEquals("DNS 조회 실패", result.badge)
        assertEquals(DiagnosticErrorKind.NETWORK_ERROR, result.errorKind)
        assertFalse(result.isMaintenance)
    }

    @Test
    fun `classifies SocketTimeoutException as timeout with elapsed seconds`() {
        val result = LaunchConnectionClassifier.classify(
            err = SocketTimeoutException("timeout"),
            elapsedMs = 8_020L,
            isNetworkAvailable = true,
        )
        assertEquals("응답 시간 초과", result.badge)
        assertEquals(DiagnosticErrorKind.TIMEOUT, result.errorKind)
        assertTrue(result.detail.contains("8.0초"))
    }

    @Test
    fun `classifies offline network before generic IOException`() {
        val result = LaunchConnectionClassifier.classify(
            err = IOException("network unreachable"),
            elapsedMs = 35L,
            isNetworkAvailable = false,
        )
        assertEquals("오프라인", result.badge)
        assertEquals(DiagnosticErrorKind.NETWORK_ERROR, result.errorKind)
    }

    @Test
    fun `classifies maintenance response with maintenance flag`() {
        val result = LaunchConnectionClassifier.classify(
            err = ServerUnavailableException("DB 점검 중입니다.", isMaintenance = true),
            elapsedMs = 120L,
            isNetworkAvailable = true,
        )
        assertEquals("서버 점검 중", result.badge)
        assertTrue(result.isMaintenance)
        assertEquals(503, result.statusCode)
    }

    @Test
    fun `classifies SSLHandshakeException as TLS error`() {
        val result = LaunchConnectionClassifier.classify(
            err = SSLHandshakeException("Handshake failed"),
            elapsedMs = 450L,
            isNetworkAvailable = true,
        )
        assertEquals("보안 연결 오류", result.badge)
        assertEquals(DiagnosticErrorKind.NETWORK_ERROR, result.errorKind)
    }

    @Test
    fun `records diagnostic log and formats concise preview`() {
        val store = DiagnosticLogStore()
        val event = store.record(
            method = "GET",
            path = "/api/v1/health",
            errorKind = DiagnosticErrorKind.TIMEOUT,
            elapsedMs = 8_012L,
            summary = "8.0초 동안 서버 응답이 없었습니다.",
            stage = "launch_connection_gate",
            errorType = "TimeoutCancellationException",
        )

        val preview = LaunchConnectionClassifier.formatLogPreview(event)
        assertEquals(1, store.events.value.size)
        assertTrue(preview.contains("GET /api/v1/health"))
        assertTrue(preview.contains("TimeoutCancellationException"))
        assertTrue(preview.contains("8012ms"))
    }
}
