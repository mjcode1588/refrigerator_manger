package com.fridge.manager.core.network

import okhttp3.Headers
import retrofit2.HttpException
import retrofit2.Response

/**
 * Phase 139: 생성 요청 응답의 `Idempotent-Replayed: true`(Phase 137 서버). 같은 중복 방지 키의 처음 응답을 다시 받은
 * 것이라 그사이 지워졌을 수 있는 예전 내용이다. 앱은 이 내용을 그대로 넣지 않고 목록을 다시 받는다.
 */
object IdempotentReplay {
    const val HEADER = "Idempotent-Replayed"

    fun isReplay(headers: Headers): Boolean = headers[HEADER]?.trim().equals("true", ignoreCase = true)
}

/** Phase 139: 생성 응답 본문과 재생 여부. 성공이 아니면 지금처럼 [HttpException] 을 던진다. */
data class CreatedResponse<T>(val body: T, val replayed: Boolean)

fun <T> Response<T>.toCreatedOrThrow(): CreatedResponse<T> {
    if (!isSuccessful) throw HttpException(this)
    val value = body() ?: throw IllegalStateException("빈 응답 본문")
    return CreatedResponse(value, IdempotentReplay.isReplay(headers()))
}
