package com.fridge.manager.core.network

import okhttp3.Call
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Phase 139: 요청 하나의 호출 전체 시간 제한(Retrofit `@Tag`). 메인 클라이언트의 `callTimeout`(45초)은 인터셉터에서
 * 바꿀 수 없어(호출을 시작할 때 이미 시계가 돎) [PerCallTimeout.callFactory] 가 호출을 만들 때 `Call.timeout()` 을 바꾼다.
 */
data class CallTimeoutTag(val seconds: Long) {
    companion object {
        /** 사진 올리기(아주 약한 망에서 큰 사진). */
        const val UPLOAD_SECONDS = 120L
        val UPLOAD = CallTimeoutTag(UPLOAD_SECONDS)
    }
}

object PerCallTimeout {
    /** [client] 로 호출을 만들고, 요청에 [CallTimeoutTag] 가 있으면 그 호출만 전체 시간 제한을 바꾼다. */
    fun callFactory(client: OkHttpClient): Call.Factory = Call.Factory { request ->
        val call = client.newCall(request)
        request.tag(CallTimeoutTag::class.java)?.let { tag ->
            call.timeout().timeout(tag.seconds, TimeUnit.SECONDS)
        }
        call
    }
}
