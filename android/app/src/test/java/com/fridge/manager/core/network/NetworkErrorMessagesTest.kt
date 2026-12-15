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

    @Test
    fun unknownExceptionMessage_isHidden_appDefinedMessageIsShown() {
        // Phase 89: 라이브러리·시스템 예외의 영어 원문은 숨기고, 앱이 정한 예외 문구만 보여 준다
        assertEquals(
            "목록을 불러오지 못했습니다.",
            NetworkErrorMessages.userMessage(
                IllegalStateException("Expected BEGIN_OBJECT but was STRING"),
                null,
                "목록을 불러오지 못했습니다.",
            ),
        )
        assertEquals(
            "인증에 실패했습니다.",
            NetworkErrorMessages.userMessage(
                com.fridge.manager.data.repository.AuthApiException("인증에 실패했습니다."),
                null,
                "x",
            ),
        )
        // 토큰 일시 오류는 IOException 이지만 네트워크 문구가 아니라 앱 문구를 보여 준다
        assertEquals(
            com.fridge.manager.core.datastore.TokenUnavailableException.MESSAGE,
            NetworkErrorMessages.userMessage(com.fridge.manager.core.datastore.TokenUnavailableException(), null, "x"),
        )
    }
}
