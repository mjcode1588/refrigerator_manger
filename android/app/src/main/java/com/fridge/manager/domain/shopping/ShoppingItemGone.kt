package com.fridge.manager.domain.shopping

import com.fridge.manager.core.error.UserFacingException

/**
 * Phase 92: 다른 가족이 먼저 지운 장보기 항목을 수정·삭제할 때(`404`)의 처리.
 *
 * - 삭제: 이미 지워진 것이므로 성공으로 보고 기기 목록에서도 지운다.
 * - 수정: 기기 목록에서 지우고 [ShoppingItemGoneException] 으로 `이미 삭제된 항목` 안내를 보여 준다.
 */
object ShoppingItemGone {
    const val MESSAGE = "이미 삭제된 항목이에요. 목록에서 지웠어요."

    fun isGone(httpStatus: Int?): Boolean = httpStatus == 404
}

/** Phase 92: 수정하려던 장보기 항목이 서버에 없다(`404`). 메시지를 그대로 보여 준다. */
class ShoppingItemGoneException : IllegalStateException(ShoppingItemGone.MESSAGE), UserFacingException
