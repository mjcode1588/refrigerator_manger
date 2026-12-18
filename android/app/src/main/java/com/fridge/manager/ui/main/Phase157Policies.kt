package com.fridge.manager.ui.main

import com.fridge.manager.core.network.CreateItemLotRequest
import com.fridge.manager.core.network.CreateItemRequest
import com.fridge.manager.domain.item.CreateLotsPlan

/**
 * Phase 157: 등록 요청 만들기. 한 줄 등록도 묶음 계획([CreateLotsPlan.Single])이 `YYYY-MM-DD` 로 바꾼 날짜를 보낸다.
 * 칸에서 나가기 전(정리 전) `2027.1.15` 를 그대로 보내 서버가 422 를 주던 문제를 막는다.
 * [CreateLotsPlan.Invalid] 면 `null`(보내지 않음).
 */
object CreateItemRequestBuilder {
    fun build(base: CreateItemRequest, plan: CreateLotsPlan): CreateItemRequest? = when (plan) {
        is CreateLotsPlan.Invalid -> null
        is CreateLotsPlan.Single -> base.copy(expiryDate = plan.lot.expiryDate, lots = null)
        is CreateLotsPlan.Multiple -> base.copy(
            quantity = plan.totalQuantity,
            expiryDate = plan.lots.mapNotNull { it.expiryDate }.minOrNull(),
            lots = plan.lots.map { CreateItemLotRequest(quantity = it.quantity, expiryDate = it.expiryDate) },
        )
    }
}

/**
 * Phase 157: 가구 나가기 응답이 사라져 다시 누르면 서버는 이미 내보낸 뒤라 `404`(구성원 없음)·`403`(가구 구성원 아님)을
 * 준다. 나가기(나 자신)에서는 이 둘을 이미 나간 것으로 보고 성공처럼 처리한다(가구 목록에서 지우고 전환·가구 없음).
 * 마지막 방장(`400 LAST_OWNER_CANNOT_LEAVE`) 등 다른 오류는 그대로 실패.
 */
object LeaveHouseholdPolicy {
    fun treatAsAlreadyLeft(httpStatus: Int?): Boolean = httpStatus == 404 || httpStatus == 403
}

/** Phase 157: 비밀번호 바꾸기 새 오류 코드. */
object PasswordChangeErrors {
    /** 같은 계정에서 비밀번호 바꾸기가 동시에 일어나 이번 요청이 반영되지 않았다(`409`). */
    const val CONFLICT_CODE = "PASSWORD_CHANGE_CONFLICT"
    const val CONFLICT_MESSAGE = "잠시 뒤 다시 시도해 주세요"
}
