package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.FoodItem

/** Phase 154: 끝낸 방식(알림 문구·되돌리기). */
enum class FinishedKind {
    CONSUMED,
    DISCARDED,
    ;

    companion object {
        /** 서버 응답 상태(`CONSUMED`·`DISCARDED`)로. 보관 중(`ACTIVE`)이거나 모르는 값이면 `null`. */
        fun fromStatus(status: String?): FinishedKind? = when (status) {
            "CONSUMED" -> CONSUMED
            "DISCARDED" -> DISCARDED
            else -> null
        }
    }
}

/**
 * Phase 154: `다 먹었어요`·`폐기` 뒤 알림(`되돌리기`·`장보기에 추가`). [householdId] 는 처리할 때 잡은 가구라
 * 그사이 가구를 바꿔도 되돌리기는 처리한 가구에 보낸다. [restoreKey] 는 이 알림 하나에 한 번 만든 중복 방지 키.
 */
data class FinishedItemPrompt(
    val id: Long,
    val item: FoodItem,
    val householdId: Long,
    val kind: FinishedKind,
    val restoreKey: String = IdempotencyKeys.newKey(),
)

/** Phase 154: 끝낸 뒤 알림 문구. 다 먹음은 Phase 143 문구 그대로, 폐기는 `'우유'를 버렸어요`. */
object FinishedSnackbarText {
    fun of(name: String, kind: FinishedKind): String = when (kind) {
        FinishedKind.CONSUMED -> ConsumedSnackbarText.of(name)
        FinishedKind.DISCARDED -> "'$name'${objectParticle(name)} 버렸어요"
    }

    /** 받침이 없으면 `를`, 있으면 `을`(한글이 아니면 `을`). */
    fun objectParticle(name: String): String {
        val last = name.trimEnd().lastOrNull()
        return if (last != null && last in '가'..'힣' && (last - '가') % 28 == 0) "를" else "을"
    }
}

/** Phase 154: 되돌리기 알림 규칙. */
object UndoFinishPolicy {
    const val ACTION_LABEL = "되돌리기"
    const val SHOPPING_LABEL = "장보기에 추가"

    /** 알림을 보여 주는 시간(약 8초). 지나면 알림을 닫는다(서버는 24시간까지 받음). Phase 158부터 화면은 [UndoSnackbarTimeout] 을 쓴다. */
    const val UNDO_WINDOW_MS = 8_000L
    const val SUCCESS_MESSAGE = "되돌렸어요"
    const val FAILED_MESSAGE = "되돌리지 못했어요"
}

/** Phase 154: 잘못 등록한 품목 삭제(수정 창). */
object ItemDeleteText {
    const val BUTTON = "잘못 등록했어요 · 삭제"
    const val CONFIRM_TITLE = "이 품목을 지울까요?"
    const val CONFIRM_BODY = "통계에 남지 않아요."
    const val CONFIRM_ACTION = "삭제"
    const val CANCEL = "취소"
    const val SUCCESS_MESSAGE = "삭제했어요"
    const val FAILED_MESSAGE = "삭제하지 못했어요"
}

/**
 * Phase 154: 유통기한 알림 작업의 동기화가 `403`(가구에서 빠짐·권한 없음)이면 그 가구 알림을 이번에 건너뛴다.
 * 옛 캐시로 알리면 이미 나간 가구의 품목을 알리게 된다. 그 밖의 오류(연결 끊김·5xx)는 지금처럼 기기 목록으로 알린다.
 */
object ExpirySyncSkip {
    fun shouldSkipNotifications(syncHttpCode: Int?): Boolean = syncHttpCode == 403

    /**
     * Phase 205: 동기화(최대 수십 초)를 기다리는 사이 가구를 바꿨거나, 세션이 끝나(다른 기기에서 비밀번호 변경·
     * 계정 삭제 → 토큰 갱신 `401` → 토큰과 가구 선택이 지워짐) 가구 선택이 없어졌으면 시작할 때의 가구 품목으로
     * 알리지 않는다. 갱신이 연결 문제로 실패한 `401` 은 가구 선택이 남으므로 지금처럼 기기 목록으로 알린다.
     */
    fun householdChanged(startedFor: Long, currentNow: Long?): Boolean = currentNow != startedFor
}
