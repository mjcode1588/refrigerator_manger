package com.fridge.manager.core.network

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
}
