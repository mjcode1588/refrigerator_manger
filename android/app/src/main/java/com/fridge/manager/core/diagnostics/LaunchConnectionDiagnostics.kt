package com.fridge.manager.core.diagnostics

import com.fridge.manager.core.network.DiagnosticSummaries
import com.fridge.manager.data.repository.ServerUnavailableException
import kotlinx.coroutines.TimeoutCancellationException
import retrofit2.HttpException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException

/**
 * 앱 최초 진입(Launch Connection Gate) 시 서버 연결 상태.
 */
sealed interface ServerConnectionState {
    data class Checking(
        val stepLabel: String = "서버 상태 확인 중",
        val attempt: Int = 1,
    ) : ServerConnectionState

    data object Connected : ServerConnectionState

    data class Failed(
        val badge: String,
        val title: String,
        val detail: String,
        val logPreview: String,
        val isMaintenance: Boolean = false,
        val attempt: Int = 1,
        /** Phase 84: 강제 업데이트가 필요해 실패한 경우(저장된 목록 보기로도 들어가지 않음) */
        val isForceUpdate: Boolean = false,
    ) : ServerConnectionState
}

data class LaunchFailureClassification(
    val badge: String,
    val title: String,
    val detail: String,
    val errorKind: DiagnosticErrorKind,
    val statusCode: Int? = null,
    val errorType: String,
    val hint: String?,
    val isMaintenance: Boolean = false,
    val isForceUpdate: Boolean = false,
)

/**
 * 서버 연결 실패 예외를 사용자 안내 문구와 진단 로그 메타데이터로 분류하는 순수 함수 헬퍼.
 *
 * Phase 101: 진단 `hint` 는 [DiagnosticSummaries.exceptionHint] 로 싣는다(앱 예외만 원문, 그 밖은 종류·호스트 가림).
 */
object LaunchConnectionClassifier {

    fun classify(
        err: Throwable,
        elapsedMs: Long,
        isNetworkAvailable: Boolean = true,
    ): LaunchFailureClassification {
        val elapsedSec = String.format(Locale.ROOT, "%.1f", elapsedMs / 1000.0)
        return when {
            err is ServerUnavailableException && err.isMaintenance -> LaunchFailureClassification(
                badge = "서버 점검 중",
                title = "현재 서버 점검 중이에요",
                detail = err.userMessage,
                errorKind = DiagnosticErrorKind.HTTP_ERROR,
                statusCode = 503,
                errorType = "ServerMaintenance",
                hint = err.userMessage,
                isMaintenance = true,
            )

            err is ServerUnavailableException && err.isForceUpdate -> LaunchFailureClassification(
                badge = "업데이트 필요",
                title = "앱 업데이트가 필요해요",
                detail = err.userMessage,
                errorKind = DiagnosticErrorKind.HTTP_ERROR,
                statusCode = 426,
                errorType = "ForceUpdateRequired",
                hint = err.userMessage,
                isForceUpdate = true,
            )

            err is ServerUnavailableException -> LaunchFailureClassification(
                badge = "서버 상태 이상",
                title = "서버에 연결할 수 없어요",
                detail = err.userMessage,
                errorKind = DiagnosticErrorKind.HTTP_ERROR,
                statusCode = 503,
                errorType = "ServerUnavailableException",
                hint = err.userMessage,
            )

            !isNetworkAvailable -> LaunchFailureClassification(
                badge = "오프라인",
                title = "인터넷에 연결되어 있지 않아요",
                detail = "Wi-Fi 또는 모바일 데이터 연결 상태를 확인한 뒤 다시 시도해 주세요.",
                errorKind = DiagnosticErrorKind.NETWORK_ERROR,
                errorType = err.javaClass.simpleName,
                hint = "기기 네트워크 오프라인 (${err.message?.let { DiagnosticSummaries.exceptionHint(err) } ?: "no active network"})",
            )

            err is UnknownHostException -> LaunchFailureClassification(
                badge = "DNS 조회 실패",
                title = "서버 주소를 찾지 못했어요",
                detail = "도메인 조회에 실패했습니다. Wi-Fi↔모바일 데이터를 전환하거나 사설 DNS·VPN 설정을 확인해 주세요.",
                errorKind = DiagnosticErrorKind.NETWORK_ERROR,
                errorType = "UnknownHostException",
                hint = DiagnosticSummaries.exceptionHint(err),
            )

            err is TimeoutCancellationException || err is SocketTimeoutException -> LaunchFailureClassification(
                badge = "응답 시간 초과",
                title = "서버 응답이 지연되고 있어요",
                detail = "${elapsedSec}초 동안 서버 응답이 없었습니다. 네트워크 상태를 확인한 뒤 다시 시도해 주세요.",
                errorKind = DiagnosticErrorKind.TIMEOUT,
                errorType = err.javaClass.simpleName,
                hint = if (err.message.isNullOrBlank()) {
                    "Launch health check timed out after ${elapsedMs}ms"
                } else {
                    DiagnosticSummaries.exceptionHint(err)
                },
            )

            err is SSLException -> LaunchFailureClassification(
                badge = "보안 연결 오류",
                title = "보안 연결(TLS)에 실패했어요",
                detail = "기기 날짜/시간 설정이나 공용 Wi-Fi 로그인 포털 여부를 확인해 주세요.",
                errorKind = DiagnosticErrorKind.NETWORK_ERROR,
                errorType = err.javaClass.simpleName,
                hint = DiagnosticSummaries.exceptionHint(err),
            )

            err is ConnectException -> LaunchFailureClassification(
                badge = "연결 거부됨",
                title = "서버에 연결할 수 없어요",
                detail = "서버가 응답하지 않거나 네트워크 방화벽에 의해 차단되었습니다.",
                errorKind = DiagnosticErrorKind.NETWORK_ERROR,
                errorType = "ConnectException",
                hint = DiagnosticSummaries.exceptionHint(err),
            )

            err is HttpException -> LaunchFailureClassification(
                badge = "HTTP ${err.code()}",
                title = "서버 오류가 발생했어요",
                detail = "서버가 HTTP ${err.code()} 오류를 반환했습니다. 잠시 후 다시 시도해 주세요.",
                errorKind = DiagnosticErrorKind.HTTP_ERROR,
                statusCode = err.code(),
                errorType = "HttpException(${err.code()})",
                hint = DiagnosticSummaries.exceptionHint(err),
            )

            err is IOException -> LaunchFailureClassification(
                badge = "네트워크 오류",
                title = "네트워크 연결에 실패했어요",
                detail = "네트워크가 불안정합니다 (${err.javaClass.simpleName}). 잠시 후 다시 시도해 주세요.",
                errorKind = DiagnosticErrorKind.NETWORK_ERROR,
                errorType = err.javaClass.simpleName,
                hint = DiagnosticSummaries.exceptionHint(err),
            )

            else -> LaunchFailureClassification(
                badge = "연결 실패",
                title = "서버에 연결할 수 없어요",
                detail = err.message?.takeIf { it.isNotBlank() }
                    ?: "알 수 없는 오류로 서버 연결에 실패했습니다.",
                errorKind = DiagnosticErrorKind.UNKNOWN,
                errorType = err.javaClass.simpleName,
                hint = DiagnosticSummaries.exceptionHint(err),
            )
        }
    }

    fun formatLogPreview(event: DiagnosticEvent): String {
        val parts = buildList {
            add("${event.method} ${event.path}")
            event.errorType?.takeIf { it.isNotBlank() }?.let { add(it) }
                ?: add(event.badgeLabel())
            event.elapsedMs?.let { add("${it}ms") }
            add(event.timestamp)
        }
        return parts.joinToString(" · ")
    }
}
