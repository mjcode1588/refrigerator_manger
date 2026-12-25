package com.fridge.manager.core.network

import com.fridge.manager.core.diagnostics.DiagnosticErrorKind
import com.fridge.manager.core.diagnostics.DiagnosticLogStore
import com.fridge.manager.core.error.UserFacingException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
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
                    "서버 응답 시간이 초과되었습니다 (${String.format(Locale.ROOT, "%.1f", elapsedMs / 1000.0)}초)."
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
                // Phase 89: 원문에는 호스트·IP 가 들어갈 수 있어 가린 뒤 싣는다(예외 형식은 errorType 에)
                hint = DiagnosticSummaries.redactNetworkMessage(err.message),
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
            // Phase 89: JSON 이 아닌 응답(프록시 HTML 오류 페이지 등)은 본문 대신 짧은 요약만 싣는다
            val hint = details?.get("hint")?.jsonPrimitive?.contentOrNull
                ?: if (parsed == null) {
                    DiagnosticSummaries.nonJsonBodySummary(response.header("Content-Type"), rawBody)
                } else {
                    null
                }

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

/**
 * Phase 89: 진단 기록에 싣는 내용 요약. 응답 본문·예외 원문을 그대로 싣지 않는다.
 */
internal object DiagnosticSummaries {
    private const val TITLE_MAX = 60
    private const val HINT_MAX = 200
    private val titleRegex = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val ipv4Regex = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?\b""")
    private val ipv6Regex = Regex("""\[?\b[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{0,4}){2,7}\b\]?(?::\d+)?""")
    private val hostRegex = Regex("""\b(?:[a-zA-Z0-9-]+\.)+[a-zA-Z]{2,}\b(?::\d+)?""")

    /**
     * JSON 이 아닌 오류 응답 요약: HTML 이면 `HTML 응답`(있으면 `<title>` 앞부분), 그 밖은 형식과 크기만.
     * 본문이 비면 null.
     */
    fun nonJsonBodySummary(contentType: String?, rawBody: String?): String? {
        if (rawBody.isNullOrBlank()) return null
        val type = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        val looksHtml = type.contains("html") || rawBody.trimStart().startsWith("<")
        if (looksHtml) {
            val title = titleRegex.find(rawBody)?.groupValues?.get(1)
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.let { redactHosts(it).take(TITLE_MAX) }
            return if (title != null) "HTML 응답: $title" else "HTML 응답"
        }
        val label = type.ifBlank { "형식 알 수 없음" }
        return "JSON 아닌 응답 ($label, ${rawBody.length}자)"
    }

    /** 네트워크 예외 원문에서 호스트·IP·포트를 `<host>` 로 가린다. 원문이 없으면 null. */
    fun redactNetworkMessage(message: String?): String? =
        message?.takeIf { it.isNotBlank() }?.let { redactHosts(it).take(HINT_MAX) }

    /**
     * Phase 101: 앱 코드에서 잡은 예외를 진단 `hint` 로 싣는 규칙(Phase 89 요약 규칙과 같음).
     * 앱이 만든 예외([UserFacingException])는 원문을 그대로(200자까지), 그 밖은 예외 종류와 호스트·IP 를 가린
     * 원문만 싣는다(`ConnectException: Failed to connect to <host>`). 원문이 없으면 종류만.
     */
    fun exceptionHint(err: Throwable): String {
        if (err is UserFacingException) {
            err.message?.takeIf { it.isNotBlank() }?.let { return it.take(HINT_MAX) }
        }
        val type = err.javaClass.simpleName.ifBlank { err.javaClass.name }
        val redacted = redactNetworkMessage(err.message) ?: return type.take(HINT_MAX)
        return "$type: $redacted".take(HINT_MAX)
    }

    private fun redactHosts(text: String): String =
        text.replace(ipv4Regex, "<host>")
            .replace(ipv6Regex, "<host>")
            .replace(hostRegex, "<host>")
}
