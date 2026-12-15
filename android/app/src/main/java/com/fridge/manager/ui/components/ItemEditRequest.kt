package com.fridge.manager.ui.components

import com.fridge.manager.core.network.UpdateItemRequest
import com.fridge.manager.domain.item.ConsumePresets
import com.fridge.manager.domain.model.FoodItem
import kotlin.math.abs

/**
 * Phase 79: 품목 수정 시트의 필드 값. 시트를 열 때의 값([fromItem])과 저장할 때의 값을 비교해
 * 사용자가 바꾼 필드만 [buildItemUpdateRequest] 로 보낸다. 그사이 다른 가족이 바꾼 값(예: 수량)을
 * 되돌리지 않기 위해서다.
 *
 * [expiryDate]·[memo] 는 앞뒤 공백을 지운 값이며 비어 있으면 `null`.
 * [quantity] 가 `null` 이면 입력이 올바르지 않거나 묶음 때문에 수량을 고칠 수 없는 경우다.
 */
data class ItemEditFields(
    val name: String,
    val category: String,
    val locationId: Long,
    val quantity: Double?,
    val unit: String,
    val expiryType: String,
    val expiryDate: String?,
    val memo: String?,
) {
    companion object {
        fun fromItem(item: FoodItem): ItemEditFields = ItemEditFields(
            name = item.name.trim(),
            category = item.category,
            locationId = item.locationId,
            quantity = item.quantity,
            unit = item.unit.trim(),
            expiryType = item.expiryType,
            expiryDate = item.expiryDate?.trim()?.takeIf { it.isNotEmpty() },
            memo = item.memo?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}

private const val QUANTITY_EPSILON = 0.000_001
private const val EXPIRY_NONE = "NONE"
private const val DEFAULT_UNIT = "개"

/**
 * Phase 79: 수정 시트의 [initial](열 때 값)과 [edited](저장할 때 값)를 비교해 바뀐 필드만 담은 요청을 만든다.
 * 바뀌지 않은 필드는 `null`(보내지 않음)이다.
 *
 * - [lotLocked] 이면(묶음 2개 이상) 수량·기한 날짜는 보내지 않는다 (품목 단위 수정은 `409`).
 * - 기한 날짜·메모를 사용자가 비웠을 때만 `clear_expiry_date`·`clear_memo` 를 켠다.
 * - [clearImages] 는 사용자가 사진을 지우고 새 사진을 고르지 않았을 때만 `true` 로 넘긴다.
 */
fun buildItemUpdateRequest(
    initial: ItemEditFields,
    edited: ItemEditFields,
    lotLocked: Boolean,
    clearImages: Boolean = false,
): UpdateItemRequest {
    val name = edited.name.trim()
    val unit = edited.unit.trim().ifEmpty { DEFAULT_UNIT }
    val quantity = edited.quantity
        ?.takeIf { !lotLocked }
        ?.let { ConsumePresets.round2(it) }
        ?.takeIf { initial.quantity == null || abs(it - initial.quantity) > QUANTITY_EPSILON }
    val newDate = if (edited.expiryType == EXPIRY_NONE) {
        null
    } else {
        edited.expiryDate?.trim()?.takeIf { it.isNotEmpty() }
    }
    val dateChanged = !lotLocked && newDate != initial.expiryDate
    val memo = edited.memo?.trim()?.takeIf { it.isNotEmpty() }
    val memoChanged = memo != initial.memo
    return UpdateItemRequest(
        locationId = edited.locationId.takeIf { it != initial.locationId },
        name = name.takeIf { it != initial.name.trim() },
        category = edited.category.takeIf { !it.equals(initial.category, ignoreCase = true) },
        quantity = quantity,
        unit = unit.takeIf { it != initial.unit.trim() },
        expiryDate = newDate.takeIf { dateChanged },
        clearExpiryDate = dateChanged && newDate == null,
        expiryType = edited.expiryType.takeIf { it != initial.expiryType },
        memo = memo.takeIf { memoChanged },
        clearMemo = memoChanged && memo == null,
        clearImages = clearImages,
    )
}

/** Phase 79: 바꾼 필드가 하나도 없는 요청인지 (사진 업로드 키는 ViewModel 이 채우므로 보지 않는다). */
fun UpdateItemRequest.hasNoChanges(): Boolean = this == UpdateItemRequest()

/** Phase 79: 수정 시트 수량 입력 검증 결과. [error] 가 있으면 입력칸에 표시한다. */
data class QuantityFieldState(val value: Double?, val error: String?)

/** Phase 79: 수량 입력을 확인한다. 쉼표 소수(`1,5`) 허용, 0 이하·숫자가 아님·최댓값 초과는 오류. */
fun validateQuantityText(text: String): QuantityFieldState {
    if (text.isBlank()) return QuantityFieldState(null, "수량을 입력해 주세요.")
    val parsed = ConsumePresets.parseQuantity(text)
        ?: return QuantityFieldState(null, "숫자로 입력해 주세요. 예: 1.5")
    val rounded = ConsumePresets.round2(parsed)
    if (rounded <= 0.0) return QuantityFieldState(null, "수량은 0보다 커야 해요.")
    if (rounded > QUANTITY_MAX) return QuantityFieldState(null, "수량은 99,999,999.99 이하로 입력해 주세요.")
    return QuantityFieldState(rounded, null)
}

/** 서버 `NUMERIC(10, 2)` 수량 최댓값. */
const val QUANTITY_MAX = 99_999_999.99
