package com.fridge.manager.core.network

import com.fridge.manager.core.diagnostics.DiagnosticErrorKind
import com.fridge.manager.core.diagnostics.DiagnosticLogStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DiagnosticInterceptor @Inject constructor(
    private val logStore: DiagnosticLogStore,
) : Interceptor {

    private val json = Json { ignoreUnknownKeys = true }

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val clientReqId = original.header("X-Request-ID")
            ?: UUID.randomUUID().toString().replace("-", "").take(12)
        val request = original.newBuilder()
            .header("X-Request-ID", clientReqId)
            .build()

        val method = request.method
        val path = request.url.encodedPath
        val startedNs = System.nanoTime()

        val response = try {
            chain.proceed(request)
        } catch (err: IOException) {
            if (chain.call().isCanceled() || err.message.equals("Canceled", ignoreCase = true)) {
                throw err
            }
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            val isTimeout = err is SocketTimeoutException ||
                err.message?.contains("timeout", ignoreCase = true) == true
            val kind = if (isTimeout) DiagnosticErrorKind.TIMEOUT else DiagnosticErrorKind.NETWORK_ERROR
            val summary = when {
                isTimeout ->
                    "서버 응답 시간이 초과되었습니다 (${String.format("%.1f", elapsedMs / 1000.0)}초)."
                err is UnknownHostException ->
                    "DNS 조회에 실패했습니다(도메인 주소를 찾지 못함). 잠시 후 다시 시도하거나 Wi-Fi/모바일 데이터를 전환해 주세요."
                else ->
                    "네트워크 연결에 실패했습니다 (${err.javaClass.simpleName})."
            }
            logStore.record(
                method = method,
                path = path,
                statusCode = null,
                errorKind = kind,
                requestId = clientReqId,
                elapsedMs = elapsedMs,
                summary = summary,
                errorType = err.javaClass.simpleName,
                hint = err.message?.take(200),
            )
            throw err
        }

        if (response.code >= 400) {
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            val serverReqId = response.header("X-Request-ID") ?: clientReqId
            val rawBody = runCatching { response.peekBody(8_192L).string() }.getOrNull()
            val parsed = rawBody?.let {
                runCatching { json.decodeFromString<ApiErrorEnvelope>(it).error }.getOrNull()
            }
            val details = parsed?.details
            val stage = details?.get("stage")?.jsonPrimitive?.contentOrNull
            val model = details?.get("model")?.jsonPrimitive?.contentOrNull
            val errorType = details?.get("error_type")?.jsonPrimitive?.contentOrNull
            val hint = details?.get("hint")?.jsonPrimitive?.contentOrNull
                ?: rawBody?.take(160)?.takeIf { parsed == null && it.isNotBlank() }

            val kind = if (response.code == 504 || parsed?.code == "AI_TIMEOUT") {
                DiagnosticErrorKind.TIMEOUT
            } else {
                DiagnosticErrorKind.HTTP_ERROR
            }
            logStore.record(
                method = method,
                path = path,
                statusCode = response.code,
                errorKind = kind,
                serverErrorCode = parsed?.code,
                requestId = parsed?.requestId ?: serverReqId,
                elapsedMs = elapsedMs,
                summary = parsed?.message ?: "HTTP ${response.code} 오류가 발생했습니다.",
                stage = stage,
                model = model,
                errorType = errorType,
                hint = hint,
            )
        }

        return response
    }
}
