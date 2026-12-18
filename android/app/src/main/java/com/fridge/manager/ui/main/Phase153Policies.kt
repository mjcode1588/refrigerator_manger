package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.MenuCookedRecord

// ---------------------------------------------------------------------------------------------
// 1) 요리했어요 가구 고정
// ---------------------------------------------------------------------------------------------

/**
 * Phase 153: `이 메뉴로 요리했어요` 처리는 시작할 때 가구를 고정해 재료 처리·서버 기록·`다시 시도`에 같은 가구를 쓴다.
 * 처리 중 가구를 바꿔도 기록이 새 가구 경로로 가서(`404`) 조용히 사라지거나, `다시 시도`가 지금 가구로 옛 품목을 보내지 않는다.
 */
object CookedHouseholdPin {
    const val CHANGED_MESSAGE = "가구가 바뀌어 다시 시도하지 않았어요"

    sealed interface Decision {
        /** [householdId] 로 진행한다. */
        data class Proceed(val householdId: Long) : Decision

        /** 고정한 가구와 지금 가구가 달라 다시 시도하지 않는다(안내 [CHANGED_MESSAGE]). */
        data object HouseholdChanged : Decision

        /** 고른 가구가 없어 아무것도 하지 않는다. */
        data object NoHousehold : Decision
    }

    /**
     * [pinned] 는 앞선 시도에서 고정한 가구(첫 시도면 `null`), [current] 는 지금 고른 가구.
     * 첫 시도는 지금 가구로 고정하고, 다시 시도는 고정한 가구가 아직 지금 가구일 때만 진행한다.
     */
    fun decide(pinned: Long?, current: Long?): Decision = when {
        pinned == null -> current?.let { Decision.Proceed(it) } ?: Decision.NoHousehold
        current != pinned -> Decision.HouseholdChanged
        else -> Decision.Proceed(pinned)
    }
}

// ---------------------------------------------------------------------------------------------
// 2) 재료 처리 없이 기록만
// ---------------------------------------------------------------------------------------------

/**
 * Phase 153: 냉장고 재료가 없거나 모두 체크를 풀어도 `요리했어요` 기록만 남길 수 있게 한다(반복 회피·자주 해 먹는 종류에 반영).
 * Phase 149 와 같은 중복 방지 키(한 번 누를 때 한 번 만들고 `다시 시도`에도 같은 키)·같은 가구 고정을 쓴다.
 */
object CookedRecordOnly {
    const val BUTTON_LABEL = "재료 처리 없이 기록만"
    const val SUCCESS_MESSAGE = "요리 기록을 남겼어요"
    const val FAILED_MESSAGE = "기록하지 못했어요"

    /** 버튼을 누를 수 있는지: 처리 중이 아니고 추천·메뉴 위치를 알 때. */
    fun isEnabled(ref: CookedMenuRef?, isApplying: Boolean): Boolean =
        !isApplying && ref != null && ref.recommendationId > 0 && ref.menuIndex >= 0

    /**
     * 실패 뒤 `다시 시도`를 줄지. 한 번만 주고([isRetry] 면 주지 않음), 추천·메뉴가 없거나(`404`) 잘못된 요청(`400`)처럼
     * 다시 보내도 같은 실패면 주지 않는다([CookedMenuRecordPolicy.shouldRetry] 와 같은 기준).
     */
    fun offerRetry(isRetry: Boolean, httpCode: Int?): Boolean =
        !isRetry && CookedMenuRecordPolicy.shouldRetry(attempt = 0, httpCode = httpCode)

    /** 고정한 [householdId] 경로로 기록을 보낸다. 같은 날 이미 기록(`already_recorded`)도 성공이다. */
    suspend fun send(
        householdId: Long,
        request: CookedMenuRecordRequest,
        post: suspend (householdId: Long, recommendationId: Long, menuIndex: Int, idempotencyKey: String) -> MenuCookedRecord,
    ): MenuCookedRecord = post(householdId, request.ref.recommendationId, request.ref.menuIndex, request.idempotencyKey)
}

// ---------------------------------------------------------------------------------------------
// 3) 조건보다 김
// ---------------------------------------------------------------------------------------------

/**
 * Phase 153: 카드 조리 시간 옆 `조건보다 김`. 이번 추천을 요청할 때의 조건(Phase 152 `request_conditions.max_cook_minutes`)
 * 기준이며, 응답에 조건이 없으면(옛 결과) 표시하지 않는다. 판단은 Phase 151 [CookTimeOverCondition.isOver].
 */
object MenuCookTimeLabel {
    /** 조리 시간 문구: `25분`, 조건보다 길면 `40분(조건보다 김)`, 조리 시간이 없으면 `null`. */
    fun text(cookMinutes: Int?, maxCookMinutes: Int?): String? {
        val minutes = cookMinutes ?: return null
        return if (CookTimeOverCondition.isOver(minutes, maxCookMinutes)) {
            "${minutes}분(${CookTimeOverCondition.LABEL})"
        } else {
            "${minutes}분"
        }
    }
}
