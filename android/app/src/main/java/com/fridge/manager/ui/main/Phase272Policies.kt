package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.MenuRecommendation

/**
 * Phase 272: 추천의 메뉴 자리는 `이 메뉴 말고 다른 요리로`로 바뀔 수 있다. 평가·요리 기록·바꾸기는 자리 번호로 보내므로
 * 화면에서 본 제목(`expected_title`)을 함께 보내고, 서버의 그 자리 제목과 다르면 서버가 `409 MENU_CHANGED` 로
 * 아무것도 바꾸지 않는다. 그때는 목록을 새로 받고 그 자리의 화면 값(평가 표시·진행 표시·알림)을 버린다.
 */
object MenuChanged {
    const val CODE = "MENU_CHANGED"
    const val MESSAGE = "메뉴가 바뀌었어요. 화면을 새로 불러올게요."

    fun isMenuChanged(code: String?): Boolean = code == CODE

    /** 지금 들고 있는 목록에서 그 자리의 메뉴 제목(모르면 `null` — 보내지 않는다). */
    fun titleOf(held: List<MenuRecommendation>, ref: CookedMenuRef): String? =
        held.firstOrNull { it.id == ref.recommendationId }?.menus?.getOrNull(ref.menuIndex)?.title?.takeIf { it.isNotBlank() }

    /** 알림이 가리키는 메뉴 자리([ref])의 알림이면 지운다(그 자리가 다른 요리로 바뀌었을 때). */
    fun promptAfterSlotChanged(prompt: MenuFollowUpPrompt?, ref: CookedMenuRef): MenuFollowUpPrompt? =
        if (prompt != null && prompt.targets(ref)) null else prompt
}

/**
 * Phase 272: `이 메뉴 말고 다른 요리로` 실패 뒤 목록을 새로 받을지. 응답을 받지 못했거나(시간 초과·연결 끊김) 서버 오류(`5xx`)면
 * 서버에는 반영됐을 수 있으니 새로 받는다. [httpCode] 는 HTTP 오류면 코드, 그 밖이면 `null`.
 */
object MenuReplaceRecovery {
    fun shouldRefreshAfterFailure(httpCode: Int?, errorCode: String?): Boolean =
        httpCode == null || httpCode >= 500 || MenuReplace.shouldRefreshList(errorCode) || MenuChanged.isMenuChanged(errorCode)

    /**
     * 중복 방지 키를 버릴지: 서버가 분명히 거절한 `4xx`(시간 초과 `408` 제외)면 버린다(서버도 실패한 키를 지운다).
     * 응답을 받지 못했거나 `5xx`·`408` 이면 남겨, 같은 내용을 다시 누를 때 같은 키로 보낸다(두 번 처리되지 않게).
     */
    fun isDefinitiveFailure(httpCode: Int?): Boolean = httpCode != null && httpCode in 400..499 && httpCode != 408
}

/** Phase 272: 요리 후보로 만든 추천의 알림 문구 보조. */
object RegenerateRemaining {
    /** `다음 추천부터 덜 보여 드릴게요 (오늘 N회 남음)` — 남은 횟수를 모르면 원래 글 그대로. */
    fun dislikeMessage(base: String, remainingToday: Int?): String =
        if (remainingToday == null || remainingToday < 0) base else "$base (오늘 ${remainingToday}회 남음)"
}
