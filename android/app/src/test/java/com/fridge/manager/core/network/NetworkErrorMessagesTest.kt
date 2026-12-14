package com.fridge.manager.core.network

import com.fridge.manager.domain.item.SameItemMatcher
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NetworkErrorMessagesTest {

    @Test
    fun timeout_mapsToDelayMessage() {
        assertEquals(NetworkErrorMessages.TIMEOUT, NetworkErrorMessages.forConnectivity(SocketTimeoutException("timeout")))
    }

    @Test
    fun offlineErrors_mapToConnectionMessage_notRawEnglishText() {
        listOf(
            UnknownHostException("Unable to resolve host \"myfridges.duckdns.org\""),
            ConnectException("Failed to connect to /10.0.0.1:443"),
            IOException("unexpected end of stream"),
        ).forEach { err ->
            assertEquals(NetworkErrorMessages.OFFLINE, NetworkErrorMessages.forConnectivity(err))
        }
    }

    @Test
    fun nonNetworkErrors_returnNull() {
        assertNull(NetworkErrorMessages.forConnectivity(IllegalStateException("x")))
    }

    // ---- Phase 53: 화면 오류 문구 통일 (readableError) ----

    private fun http(code: Int) = HttpException(Response.error<Any>(code, "".toResponseBody(null)))

    @Test
    fun httpErrorWithoutServerMessage_usesFallback_notRetrofitText() {
        val message = NetworkErrorMessages.userMessage(http(409), errorBody = null, fallback = "수량 변경에 실패했습니다.")
        assertEquals("수량 변경에 실패했습니다.", message)
    }

    @Test
    fun httpErrorWithServerMessage_usesServerMessage() {
        val body = ApiErrorBody(code = "ITEM_NOT_ACTIVE", message = "이미 정리된 품목입니다.")
        assertEquals("이미 정리된 품목입니다.", NetworkErrorMessages.userMessage(http(409), body, "x"))
    }

    @Test
    fun httpErrorWithAppMappedCode_usesAppMessage() {
        val body = ApiErrorBody(code = SameItemMatcher.ERROR_MERGE_UNIT_MISMATCH, message = "server text")
        assertEquals(
            SameItemMatcher.userMessageForErrorCode(SameItemMatcher.ERROR_MERGE_UNIT_MISMATCH),
            NetworkErrorMessages.userMessage(http(409), body, "x"),
        )
    }

    @Test
    fun connectivityError_usesKoreanGuide_notOkHttpText() {
        val message = NetworkErrorMessages.userMessage(
            ConnectException("Failed to connect to /10.0.0.1:443"),
            errorBody = null,
            fallback = "보관 장소 이동에 실패했습니다.",
        )
        assertEquals(NetworkErrorMessages.OFFLINE, message)
    }

    @Test
    fun otherErrorWithoutMessage_usesFallback() {
        assertEquals("폐기 처리에 실패했습니다.", NetworkErrorMessages.userMessage(IllegalStateException(), null, "폐기 처리에 실패했습니다."))
    }
}
