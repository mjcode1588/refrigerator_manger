package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.ConsumePresets
import com.fridge.manager.domain.model.ItemLot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Phase 117: 묶음 동작 이름.
 * - [lot]: 묶음 하나의 진행 중 표시(`"$itemId:$lotId"`). 남은 양 기록·개봉·수정·폐기가 함께 쓴다 — 하나가 진행 중이면
 *   그 묶음의 다른 동작도 막는다(두 번째 요청이 `409`나 빈 소비 기록을 남기지 않게).
 * - [open]·[edit]·[discard]·[add]: 창 저장 이름([SaveRequestTracker]). 창은 이 이름의 결과로 닫히거나 문구를 보여 준다.
 */
object LotActionKeys {
    fun lot(itemId: Long, lotId: Long): String = "$itemId:$lotId"
    fun open(lotId: Long): String = "lot-open:$lotId"
    fun edit(lotId: Long): String = "lot-edit:$lotId"
    fun discard(lotId: Long): String = "lot-discard:$lotId"
    fun add(itemId: Long): String = "lot-add:$itemId"
}

/**
 * Phase 117: 이름별 진행 중 표시(Phase 114 [InFlightIds]의 문자열판). 같은 이름이 진행 중이면 다시 시작하지 않는다.
 */
class InFlightKeys {
    private val _keys = MutableStateFlow<Set<String>>(emptySet())
    val keys: StateFlow<Set<String>> = _keys.asStateFlow()

    /** 진행 중이 아니면 진행 중으로 표시하고 `true`, 이미 진행 중이면 `false`. */
    fun tryStart(key: String): Boolean {
        var started = false
        _keys.update { current ->
            if (key in current) {
                started = false
                current
            } else {
                started = true
                current + key
            }
        }
        return started
    }

    fun finish(key: String) {
        _keys.update { it - key }
    }

    fun isActive(key: String): Boolean = key in _keys.value
}

/**
 * Phase 117: 먹고 남긴 양 카드의 계산. 남은 양은 소수 2자리로 반올림하고, 반올림한 먹은 양이 0보다 클 때만 기록할 수 있다
 * (0.004처럼 실제로는 바뀌지 않는 소비를 막음). 보내는 값도 반올림한 남은 양이다.
 */
object ConsumeAmountPlan {
    data class Plan(val remaining: Double, val consumed: Double, val isValid: Boolean)

    fun plan(totalQuantity: Double, remainingText: String, consumedText: String): Plan {
        val total = totalQuantity.coerceAtLeast(0.0)
        val parsedRemaining = ConsumePresets.parseQuantity(remainingText)?.coerceIn(0.0, total)
        val parsedConsumed = ConsumePresets.parseQuantity(consumedText)?.coerceIn(0.0, total)
        val remaining = ConsumePresets.round2(
            parsedRemaining ?: (total - (parsedConsumed ?: 0.0)).coerceAtLeast(0.0),
        )
        val consumed = (total - remaining).coerceAtLeast(0.0)
        val valid = parsedRemaining != null && ConsumePresets.round2(consumed) > 0.0
        return Plan(remaining = remaining, consumed = consumed, isValid = valid)
    }

    /** 뷰모델이 보내기 전에 다시 반올림한다(화면 밖 호출 대비). 음수는 0. */
    fun roundedRemaining(remaining: Double?): Double? =
        remaining?.let { ConsumePresets.round2(it.coerceAtLeast(0.0)) }

    /** 반올림한 남은 양 기준 문구: 0이면(또는 없으면) 다 먹음. */
    fun lotSuccessMessage(roundedRemaining: Double?): String =
        if (roundedRemaining != null && roundedRemaining > 0.0) PARTIAL_MESSAGE else ALL_EATEN_MESSAGE

    const val PARTIAL_MESSAGE = "먹고 남은 양을 기록했습니다."
    const val ALL_EATEN_MESSAGE = "묶음을 다 먹었어요."
}

/**
 * Phase 117: 다른 구성원이 먼저 바꾼 품목·묶음이라 거절된 오류인지. 이때는 품목 목록을 다시 받는다.
 * Phase 78의 `404`·`409`에 더해, 묶음 수량이 그사이 줄어 생긴 `422`(`INVALID_REMAINING_QUANTITY`·`INVALID_OPEN_QUANTITY`).
 */
object LotStaleErrors {
    const val INVALID_REMAINING_QUANTITY = "INVALID_REMAINING_QUANTITY"
    const val INVALID_OPEN_QUANTITY = "INVALID_OPEN_QUANTITY"

    /** Phase 136: 수량 `−` 차이가 그사이 줄어든 수량보다 커서 0 이하가 됨 */
    const val INVALID_QUANTITY_DELTA = "INVALID_QUANTITY_DELTA"

    /** Phase 136: 끝난 품목 수정(`409`) — 409 는 코드와 관계없이 늘 다시 받는다 */
    const val ITEM_NOT_ACTIVE = "ITEM_NOT_ACTIVE"

    private val STALE_422_CODES = setOf(INVALID_REMAINING_QUANTITY, INVALID_OPEN_QUANTITY, INVALID_QUANTITY_DELTA)

    fun shouldSync(httpCode: Int, errorCode: String?): Boolean = when (httpCode) {
        404, 409 -> true
        422 -> errorCode in STALE_422_CODES
        else -> false
    }

    /** `422` 일 때만 오류 코드를 읽으면 된다(본문 읽기를 줄임). */
    fun needsErrorCode(httpCode: Int): Boolean = httpCode == 422
}

/** Phase 117: 회전에 저장한 묶음 id로 지금 목록에서 묶음을 다시 찾는다. 사라졌으면 `null`(창을 닫음). */
object LotTargetLookup {
    fun find(lots: List<ItemLot>, lotId: Long?): ItemLot? =
        lotId?.let { id -> lots.firstOrNull { it.id == id } }
}

/** Phase 117: 묶음 행 접근성 문구. */
object LotRowA11y {
    fun clickLabel(selected: Boolean): String = if (selected) "묶음 작업 닫기" else "묶음 작업 열기"

    fun stateDescription(selected: Boolean, busy: Boolean): String = buildString {
        append(if (selected) "펼침" else "접힘")
        if (busy) append(", 처리 중")
    }
}
