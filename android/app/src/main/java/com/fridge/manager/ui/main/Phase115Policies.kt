package com.fridge.manager.ui.main

import com.fridge.manager.core.diagnostics.DiagnosticErrorKind
import com.fridge.manager.core.diagnostics.DiagnosticEvent
import com.fridge.manager.core.network.toSafeExternalHttpsUrl
import com.fridge.manager.domain.menu.AiUsageLogic
import com.fridge.manager.domain.menu.TodayMenuLogic

/**
 * Phase 115: 오늘 메뉴 추천 실패를 사용자에게 보여 주는 규칙.
 *
 * - 서버 오류 코드마다 사용자 문구를 정한다. 서버 문구(설정 안내·환경 변수 이름이 들어갈 수 있음)는
 *   진단 기록의 `hint` 에만 남긴다.
 * - 비동기 `FAILED` 결과의 진단 상태 코드는 항상 `502` 가 아니라 코드별 실제 상태(서버와 같은 값)를 쓴다.
 * - 정상적인 결과(메뉴 없음·한도·선택 품목 오류)는 `HTTP 4xx` 표시 없이 문구만 보여 준다.
 */
object Phase115MenuFailure {
    const val NO_MENU_FOUND = "NO_MENU_FOUND"
    const val AI_NOT_CONFIGURED = "AI_NOT_CONFIGURED"
    const val AI_AUTH_ERROR = "AI_AUTH_ERROR"
    const val AI_RATE_LIMITED = "AI_RATE_LIMITED"
    const val AI_TIMEOUT = "AI_TIMEOUT"
    const val AI_RECOMMENDATION_FAILED = "AI_RECOMMENDATION_FAILED"
    const val AI_JOB_STALE = "AI_JOB_STALE"

    /** 0개 성공(구버전 서버)·`NO_MENU_FOUND` 공통 문구. */
    const val EMPTY_RESULT_MESSAGE = "추천할 메뉴를 찾지 못했어요. 조건을 바꿔 다시 시도해 주세요."

    private val USER_MESSAGES: Map<String, String> = mapOf(
        AI_NOT_CONFIGURED to "지금은 AI 메뉴 추천을 사용할 수 없어요. 잠시 후 다시 시도해 주세요.",
        AI_AUTH_ERROR to "AI 서비스 연결에 문제가 있어 추천하지 못했어요. 잠시 후 다시 시도해 주세요.",
        AI_RATE_LIMITED to "AI 요청이 많아 잠시 쉬고 있어요. 잠시 후 다시 시도해 주세요.",
        AI_TIMEOUT to "AI 응답이 늦어 추천을 마치지 못했어요. 잠시 후 다시 시도해 주세요.",
        AI_RECOMMENDATION_FAILED to "메뉴 추천 중 문제가 생겼어요. 잠시 후 다시 시도해 주세요.",
        AI_JOB_STALE to "이전 추천 작업이 중단되어 정리했어요. 다시 시도해 주세요.",
        TodayMenuLogic.ERROR_NO_FRIDGE_ONLY_MENU_FOUND to
            "선택한 냉장고 재료만으로는 만들 수 있는 요리를 찾지 못했어요. 재료를 다시 고르거나 장보기 포함 추천으로 바꿔 보세요. (오늘 추천 횟수는 차감되지 않았어요)",
        NO_MENU_FOUND to "$EMPTY_RESULT_MESSAGE (오늘 추천 횟수는 차감되지 않았어요)",
        AiUsageLogic.ERROR_FREE_QUOTA_EXHAUSTED to "오늘 쓸 수 있는 무료 AI 사용량을 모두 썼어요. 초기화 이후 다시 시도해 주세요.",
        AiUsageLogic.ERROR_DAILY_LIMIT_REACHED to "오늘의 AI 메뉴 추천 횟수를 모두 사용했어요. 내일 0시에 초기화돼요.",
    )

    /** Phase 269: 안내 글이 있는 모든 코드(말씨 검사용). */
    val ALL_CODES: Set<String> get() = USER_MESSAGES.keys

    /** 서버 응답과 같은 코드별 HTTP 상태. */
    private val STATUS_CODES: Map<String, Int> = mapOf(
        AI_NOT_CONFIGURED to 503,
        AI_AUTH_ERROR to 502,
        AI_RATE_LIMITED to 429,
        AI_TIMEOUT to 504,
        AI_RECOMMENDATION_FAILED to 502,
        AI_JOB_STALE to 504,
        TodayMenuLogic.ERROR_NO_FRIDGE_ONLY_MENU_FOUND to 422,
        NO_MENU_FOUND to 422,
        AiUsageLogic.ERROR_FREE_QUOTA_EXHAUSTED to 429,
        AiUsageLogic.ERROR_DAILY_LIMIT_REACHED to 429,
        TodayMenuLogic.ERROR_INVALID_SELECTED_ITEMS to 400,
        TodayMenuLogic.ERROR_EMPTY_FRIDGE_INVENTORY to 400,
    )

    /** 장애가 아닌 정상적인 결과 — `HTTP` 표시 없이 문구만. */
    private val NORMAL_OUTCOMES: Set<String> = setOf(
        TodayMenuLogic.ERROR_NO_FRIDGE_ONLY_MENU_FOUND,
        NO_MENU_FOUND,
        AiUsageLogic.ERROR_FREE_QUOTA_EXHAUSTED,
        AiUsageLogic.ERROR_DAILY_LIMIT_REACHED,
        TodayMenuLogic.ERROR_INVALID_SELECTED_ITEMS,
        TodayMenuLogic.ERROR_EMPTY_FRIDGE_INVENTORY,
    )

    fun userMessage(code: String?): String? = code?.let { USER_MESSAGES[it] }

    /** 비동기 `FAILED` 결과의 진단 상태. 코드가 없으면 `AI_RECOMMENDATION_FAILED`(502), 모르는 코드면 `null`. */
    fun statusFor(code: String?): Int? = STATUS_CODES[code ?: AI_RECOMMENDATION_FAILED]

    fun isNormalOutcome(code: String?): Boolean = code != null && code in NORMAL_OUTCOMES

    /** 진단 기록·화면 배지에 쓸 종류: 시간 초과 코드는 `TIMEOUT`, 그 밖은 `HTTP_ERROR`. */
    fun errorKindFor(code: String?): DiagnosticErrorKind =
        if (code == AI_TIMEOUT || code == AI_JOB_STALE) DiagnosticErrorKind.TIMEOUT else DiagnosticErrorKind.HTTP_ERROR

    /**
     * 화면용 사건: 문구가 정해진 코드면 요약을 사용자 문구로 바꾸고, 서버 문구는 `hint` 앞에 붙여 진단에만 남긴다.
     * 정해진 문구가 없으면 그대로 둔다.
     */
    fun present(event: DiagnosticEvent): DiagnosticEvent {
        val friendly = userMessage(event.serverErrorCode) ?: return event
        if (friendly == event.summary) return event
        return event.copy(summary = friendly, hint = mergeHint(event.summary, event.hint))
    }

    fun mergeHint(serverMessage: String?, hint: String?): String? {
        val server = serverMessage?.trim()?.takeIf { it.isNotEmpty() }?.let { "서버 메시지: $it" }
        val rest = hint?.trim()?.takeIf { it.isNotEmpty() }
        return listOfNotNull(server, rest).joinToString(" / ").takeIf { it.isNotEmpty() }
    }

    /** 알림 문구: 정상적인 결과는 문구만, 그 밖은 `배지: 문구`. */
    fun toastMessage(event: DiagnosticEvent): String =
        if (isNormalOutcome(event.serverErrorCode)) event.summary else "${event.badgeLabel()}: ${event.summary}"

    /** 오류 카드의 배지(`HTTP 422` 등) 표시 여부. */
    fun showBadge(event: DiagnosticEvent): Boolean = !isNormalOutcome(event.serverErrorCode)

    /** 사라진 선택 품목·빈 냉장고 오류면 품목 목록을 새로 받아 다음 요청 때 선택을 정리한다. */
    fun shouldRefreshItems(code: String?): Boolean =
        code == TodayMenuLogic.ERROR_INVALID_SELECTED_ITEMS || code == TodayMenuLogic.ERROR_EMPTY_FRIDGE_INVENTORY

    /** 성공했지만 메뉴가 0개인 결과(구버전 서버) — 실패 안내로 바꾼다. */
    fun isEmptySuccess(status: String?, menuCount: Int): Boolean = status == "SUCCEEDED" && menuCount == 0
}

/** Phase 115: 가구를 바꾼 뒤 그 가구에 기억된 진행 중 추천이 있으면 이어서 확인한다. */
object Phase115HouseholdSwitchResume {
    fun shouldResume(resumeId: Long?, isGenerating: Boolean): Boolean = resumeId != null && !isGenerating
}

/** Phase 115: 열 수 있는(안전한 http/https) 주소만 링크로 보여 준다. Phase 121: `http`는 `https`로 올린 주소. */
object Phase115LinkPolicy {
    fun linkOrNull(url: String?): String? = toSafeExternalHttpsUrl(url)
}
