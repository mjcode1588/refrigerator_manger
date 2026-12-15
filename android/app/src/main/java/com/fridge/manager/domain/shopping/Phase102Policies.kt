package com.fridge.manager.domain.shopping

import java.io.IOException

/**
 * Phase 102: 보내기 대기 중인 구매 체크 하나를 보내다 실패했을 때 할 일.
 *
 * - [STOP]: 연결 문제(`IOException`). 남은 품목도 보내지 못하므로 멈추고 예외를 던진다(새로고침도 멈춤).
 * - [DROP_ITEM]: 서버에 없는 품목(`404`, Phase 92 [ShoppingItemGone]). 기기 목록에서도 지운다.
 * - [CLEAR_PENDING]: 다시 보내도 같은 거절(`400`·`403`·`409`·`422`). 대기를 풀고 서버 값을 따른다.
 * - [KEEP_PENDING]: 그 밖의 거절(`5xx`·`401`·`429` 등·응답 해석 실패). 대기를 남기고 다음 품목으로 넘어간다.
 */
enum class PendingPurchaseFailureAction { STOP, DROP_ITEM, CLEAR_PENDING, KEEP_PENDING }

object PendingPurchaseFlushPolicy {
    private val PERMANENT_REJECTIONS = setOf(400, 403, 409, 422)

    /** @param httpStatus [err] 가 HTTP 오류일 때의 상태 코드(아니면 null) */
    fun onFailure(err: Throwable, httpStatus: Int?): PendingPurchaseFailureAction = when {
        err is IOException -> PendingPurchaseFailureAction.STOP
        httpStatus == null -> PendingPurchaseFailureAction.KEEP_PENDING
        ShoppingItemGone.isGone(httpStatus) -> PendingPurchaseFailureAction.DROP_ITEM
        httpStatus in PERMANENT_REJECTIONS -> PendingPurchaseFailureAction.CLEAR_PENDING
        else -> PendingPurchaseFailureAction.KEEP_PENDING
    }
}

/** Phase 102: 소비·폐기 등의 응답 품목 상태가 사용 중(`ACTIVE`)일 때만 기기 품목 표에 둔다. */
object ItemCachePolicy {
    const val ACTIVE = "ACTIVE"

    fun keepInCache(status: String): Boolean = status == ACTIVE
}

/**
 * Phase 102: 대기 체크를 보낼 가구 목록. 현재 가구만이 아니라 대기 체크가 있는 모든 가구를 한 번씩
 * (가구 번호 순) 보낸다. 연결 복구·로그아웃 전 전송이 함께 쓴다.
 */
object PendingPurchaseHouseholds {
    fun toFlush(pendingHouseholdIds: List<Long>): List<Long> = pendingHouseholdIds.distinct().sorted()
}
