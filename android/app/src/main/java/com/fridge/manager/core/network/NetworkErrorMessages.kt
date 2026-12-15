package com.fridge.manager.core.network

import com.fridge.manager.core.error.UserFacingException
import com.fridge.manager.domain.item.SameItemMatcher
import retrofit2.HttpException
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Phase 43 — 네트워크 끊김·지연 오류를 사용자용 문구로 바꿉니다.
 *
 * OkHttp 가 던지는 `IOException` 의 메시지(`Unable to resolve host ...`, `timeout`,
 * `Failed to connect to /10.0.0.1:443`)는 영문 내부 문구라 화면에 그대로 보이면 안 됩니다.
 */
object NetworkErrorMessages {
    const val TIMEOUT = "서버 응답이 지연되고 있어요. 잠시 후 다시 시도해 주세요."
    const val OFFLINE = "네트워크 연결을 확인한 뒤 다시 시도해 주세요."

    /** 연결 문제면 사용자용 문구, 아니면 null (호출부가 서버 메시지·기본 문구를 씁니다). */
    fun forConnectivity(err: Throwable): String? = when (err) {
        // SocketTimeoutException 포함 (연결·읽기·쓰기 시간 초과)
        is InterruptedIOException -> TIMEOUT
        is IOException -> OFFLINE
        else -> null
    }

    /**
     * Phase 53 — 화면에 보여 줄 오류 문구를 한 곳에서 정합니다 (`MainViewModel.readableError`).
     *
     * 순서: 앱 문구로 바꿔야 하는 서버 오류 코드 → 서버 오류 메시지 → 앱이 정한 예외 문구 → 연결 문제 문구 → 기본 문구.
     * 서버가 메시지를 주지 않은 HTTP 오류는 `HTTP 409` 같은 Retrofit 문구 대신 [fallback] 을 씁니다.
     * Phase 89: 그 밖의 예외는 [UserFacingException] 표시가 있을 때만 원문을 보여 주고, 라이브러리·시스템 예외의
     * 영어 원문(`Expected BEGIN_OBJECT…`, `Keystore operation failed` 등)은 [fallback] 으로 바꿉니다.
     *
     * @param errorBody [err] 가 [HttpException] 일 때 읽어 둔 공통 오류 본문(없으면 null)
     */
    fun userMessage(err: Throwable, errorBody: ApiErrorBody?, fallback: String): String {
        if (err is HttpException) {
            // Phase 38: 화면에서 대처 방법을 알려 줘야 하는 코드는 앱 문구로 바꾼다
            SameItemMatcher.userMessageForErrorCode(errorBody?.code)?.let { return it }
            return errorBody?.message?.takeIf { it.isNotBlank() } ?: fallback
        }
        if (err is UserFacingException) {
            err.message?.takeIf { it.isNotBlank() }?.let { return it }
        }
        forConnectivity(err)?.let { return it }
        return fallback
    }
}
