package com.fridge.manager.core.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

enum class DiagnosticErrorKind(val label: String) {
    TIMEOUT("응답 시간 초과"),
    HTTP_ERROR("서버 오류"),
    NETWORK_ERROR("네트워크 연결 실패"),
    PARSE_ERROR("응답 파싱 오류"),
    UNKNOWN("알 수 없는 오류"),
}

data class DiagnosticEvent(
    val id: Long,
    val timestamp: String,
    val method: String,
    val path: String,
    val statusCode: Int? = null,
    val errorKind: DiagnosticErrorKind,
    val serverErrorCode: String? = null,
    val requestId: String? = null,
    val elapsedMs: Long? = null,
    val summary: String,
    val stage: String? = null,
    val model: String? = null,
    val errorType: String? = null,
    val hint: String? = null,
) {
    fun badgeLabel(): String = when (errorKind) {
        DiagnosticErrorKind.HTTP_ERROR -> statusCode?.let { "HTTP $it" } ?: errorKind.label
        else -> errorKind.label
    }

    fun formatReport(): String = buildString {
        appendLine("[$timestamp] ${badgeLabel()} · $method $path")
        appendLine("- 요약: $summary")
        if (elapsedMs != null) appendLine("- 소요 시간: ${String.format(Locale.ROOT, "%.1f", elapsedMs / 1000.0)}초 (${elapsedMs}ms)")
        if (!serverErrorCode.isNullOrBlank()) appendLine("- 서버 코드: $serverErrorCode")
        if (!requestId.isNullOrBlank()) appendLine("- Request ID: $requestId")
        if (!stage.isNullOrBlank()) appendLine("- 실패 단계: $stage")
        if (!model.isNullOrBlank()) appendLine("- AI 모델: $model")
        if (!errorType.isNullOrBlank()) appendLine("- 예외 유형: $errorType")
        if (!hint.isNullOrBlank()) appendLine("- 상세 힌트: $hint")
    }.trimEnd()
}

@Singleton
class DiagnosticLogStore @Inject constructor() {
    private val seq = AtomicLong(0L)
    private val _events = MutableStateFlow<List<DiagnosticEvent>>(emptyList())
    val events: StateFlow<List<DiagnosticEvent>> = _events.asStateFlow()

    fun record(
        method: String,
        path: String,
        statusCode: Int? = null,
        errorKind: DiagnosticErrorKind,
        serverErrorCode: String? = null,
        requestId: String? = null,
        elapsedMs: Long? = null,
        summary: String,
        stage: String? = null,
        model: String? = null,
        errorType: String? = null,
        hint: String? = null,
    ): DiagnosticEvent {
        val event = DiagnosticEvent(
            id = seq.incrementAndGet(),
            timestamp = TIME_FMT.format(Instant.now().atZone(ZoneId.systemDefault())),
            method = method,
            path = path,
            statusCode = statusCode,
            errorKind = errorKind,
            serverErrorCode = serverErrorCode,
            requestId = requestId,
            elapsedMs = elapsedMs,
            summary = summary,
            stage = stage,
            model = model,
            errorType = errorType,
            hint = hint,
        )
        _events.update { current ->
            (listOf(event) + current).take(MAX_EVENTS)
        }
        return event
    }

    fun latestForPath(pathFragment: String): DiagnosticEvent? {
        return _events.value.firstOrNull { it.path.contains(pathFragment) }
    }

    fun clear() {
        _events.value = emptyList()
    }

    /** Phase 82: 서버로 보낸 기록만 지운다. 보내는 사이 새로 쌓인 기록은 남겨 다음 보고에 담는다. */
    fun removeAll(ids: Set<Long>) {
        if (ids.isEmpty()) return
        _events.update { current -> current.filterNot { it.id in ids } }
    }

    fun formatAllForClipboard(): String {
        val list = _events.value
        if (list.isEmpty()) return "기록된 오류 로그가 없습니다."
        return list.joinToString("\n\n---\n\n") { it.formatReport() }
    }

    private companion object {
        const val MAX_EVENTS = 50
        val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
    }
}
