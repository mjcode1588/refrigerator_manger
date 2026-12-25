package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.ItemLots

import com.fridge.manager.core.network.UpdateShoppingItemRequest
import com.fridge.manager.domain.item.ConsumePresets
import com.fridge.manager.domain.model.ShoppingItem
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Phase 92: 재고 검색. 검색어 앞뒤 공백은 무시하고 이름·메모에서 대소문자 구분 없이 찾는다.
 * Phase 110: 검색어·이름·메모를 NFC 로 맞춘 뒤 비교한다(분리형 한글 이름도 찾음).
 */
object InventorySearch {
    fun matches(query: String, name: String, memo: String?): Boolean {
        val q = KoreanText.nfc(query.trim())
        if (q.isEmpty()) return true
        val nfcName = KoreanText.nfc(name)
        // Phase 214: 초성만 입력하면(`ㅇㅇ`) 이름의 초성과 비교한다(`우유`). 메모는 초성으로 찾지 않는다
        // Phase 216: 띄어쓰기는 무시하고(`ㅅㅇㅇㅇ` → `서울 우유`), 메모에 그 글자가 그대로 있으면 예전처럼 찾는다
        val compactQuery = q.filterNot { it.isWhitespace() }
        if (Chosung.isChosungOnly(compactQuery)) {
            return Chosung.of(nfcName).filterNot { it.isWhitespace() }.contains(compactQuery) ||
                memo?.let { KoreanText.nfc(it).contains(q, ignoreCase = true) } == true
        }
        return nfcName.contains(q, ignoreCase = true) ||
            memo?.let { KoreanText.nfc(it).contains(q, ignoreCase = true) } == true
    }
}

/** Phase 214: 한글 초성. 완성형 음절(가~힣)의 첫소리를 호환 자모(ㄱ~ㅎ)로 바꾸고, 그 밖의 글자는 그대로 둔다. */
object Chosung {
    private const val LEADS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
    private const val SYLLABLE_FIRST = 0xAC00
    private const val SYLLABLE_LAST = 0xD7A3
    private const val PER_LEAD = 588

    fun isChosungOnly(text: String): Boolean = text.isNotEmpty() && text.all { it in LEADS }

    fun of(text: String): String = buildString(text.length) {
        for (ch in text) {
            val code = ch.code
            append(if (code in SYLLABLE_FIRST..SYLLABLE_LAST) LEADS[(code - SYLLABLE_FIRST) / PER_LEAD] else ch)
        }
    }
}

/**
 * Phase 92: 상세 시트 수량 `−`/`+` 를 눌렀을 때의 처리.
 * 결과가 0 이하이면(마지막 수량 줄이기) 바로 다 먹음 처리하지 않고 확인 창을 먼저 띄운다.
 */
enum class QuantityStepDecision {
    /** 수량만 바꾼다 */
    ADJUST,

    /** 0 이하가 된다 — `다 먹음으로 처리할까요?` 확인 뒤 다 먹음 */
    CONFIRM_CONSUME_ALL,
    ;

    companion object {
        const val CONFIRM_TITLE = "다 먹음으로 처리할까요?"

        /** 연타로 화면 값보다 먼저 0 이하가 된 경우(확인 없이 다 먹음 처리하지 않음) */
        const val STALE_MESSAGE = "남은 수량이 바뀌었어요. 다시 확인한 뒤 눌러 주세요."

        fun confirmMessage(name: String): String =
            "'$name' 수량이 0이 되어 다 먹음으로 기록되고 보관 목록에서 빠져요."

        fun decide(currentQuantity: Double, delta: Double): QuantityStepDecision =
            if (adjustedQuantity(currentQuantity, delta) == null) CONFIRM_CONSUME_ALL else ADJUST
    }
}

/**
 * Phase 92: 품목 수정 저장 결과에 따른 수정 시트 처리. 성공했을 때만 닫고, 실패하면 입력을 그대로 두고 문구를 보여 준다.
 */
data class ItemEditSaveOutcome(val closeSheet: Boolean, val errorText: String?) {
    companion object {
        const val NO_HOUSEHOLD_MESSAGE = "가구 정보를 확인할 수 없어요. 다시 시도해 주세요."

        /** @param error 성공이면 `null`, 실패면 사용자 문구 */
        fun of(error: String?): ItemEditSaveOutcome =
            if (error == null) ItemEditSaveOutcome(closeSheet = true, errorText = null)
            else ItemEditSaveOutcome(closeSheet = false, errorText = error)
    }
}

/** Phase 92: 장보기 편집 시트의 값(비교용). [memo] 는 비어 있으면 `""`. */
data class ShoppingEditFields(
    val name: String,
    val category: String,
    val quantity: Double,
    val unit: String,
    val memo: String,
) {
    /** 앞뒤 공백 제거, 빈 단위는 `개`, 수량은 소수 둘째 자리. */
    fun normalized(): ShoppingEditFields = copy(
        name = name.trim(),
        category = category.trim(),
        quantity = ConsumePresets.round2(quantity),
        unit = unit.trim().ifEmpty { "개" },
        memo = memo.trim(),
    )

    companion object {
        fun fromItem(item: ShoppingItem): ShoppingEditFields = ShoppingEditFields(
            name = item.name,
            category = item.category,
            quantity = item.quantity,
            unit = item.unit,
            memo = item.memo.orEmpty(),
        )
    }
}

/**
 * Phase 92: 장보기 수정 요청. 품목 수정(`buildItemUpdateRequest`)처럼 사용자가 바꾼 필드만 보낸다.
 *
 * - 시트를 열 때 값([initial])과 다른 필드만 사용자가 바꾼 것으로 본다(손대지 않은 필드는 다른 가족이 바꾼 값을 되돌리지 않음).
 * - 그중 목록의 최신 값([latest])과 이미 같은 필드는 보내지 않는다.
 * - 메모는 사용자가 지웠을 때만 `clear_memo`.
 */
object ShoppingItemUpdate {
    fun build(
        initial: ShoppingEditFields,
        edited: ShoppingEditFields,
        latest: ShoppingEditFields?,
    ): UpdateShoppingItemRequest {
        val before = initial.normalized()
        val after = edited.normalized()
        val now = latest?.normalized()

        fun <T> changed(pick: (ShoppingEditFields) -> T, same: (T, T) -> Boolean = { a, b -> a == b }): T? {
            val value = pick(after)
            if (same(pick(before), value)) return null
            if (now != null && same(pick(now), value)) return null
            return value
        }

        val sameText: (String, String) -> Boolean = { a, b -> a.equals(b, ignoreCase = true) }
        val memoChanged = changed({ it.memo })
        return UpdateShoppingItemRequest(
            name = changed({ it.name }),
            category = changed({ it.category }, sameText),
            quantity = changed({ it.quantity }),
            unit = changed({ it.unit }),
            memo = memoChanged?.takeIf { it.isNotEmpty() },
            clearMemo = memoChanged != null && memoChanged.isEmpty(),
        )
    }

    fun hasNoChanges(request: UpdateShoppingItemRequest): Boolean =
        request.name == null &&
            request.category == null &&
            request.quantity == null &&
            request.unit == null &&
            request.memo == null &&
            !request.clearMemo &&
            request.isPurchased == null
}

/** Phase 92: 장보기 구매 시각 표시. 오늘(KST)이면 `HH:mm`, 아니면 `M/d HH:mm`. */
object ShoppingPurchasedTime {
    private val TIME = DateTimeFormatter.ofPattern("HH:mm")
    private val DATE_TIME = DateTimeFormatter.ofPattern("M/d HH:mm")
    private val KST: ZoneId = ZoneId.of("Asia/Seoul")

    fun format(isoUtc: String?, now: Instant = Instant.now()): String? {
        if (isoUtc.isNullOrBlank()) return null
        val purchased = runCatching { OffsetDateTime.parse(isoUtc.trim()).atZoneSameInstant(KST) }.getOrNull()
            ?: return null
        val today = now.atZone(KST).toLocalDate()
        return if (purchased.toLocalDate() == today) purchased.format(TIME) else purchased.format(DATE_TIME)
    }
}

/** Phase 92: 장보기 수량 표시. 재고와 같은 수량 표기(지수 표기 없음)를 쓴다. */
object ShoppingQuantityText {
    /** Phase 113: 합치기 행·후보 문구와 같은 붙여 쓰기(`1개`)로 통일([ItemLots.quantityLabel]). */
    fun format(quantity: Double, unit: String): String = ItemLots.quantityLabel(quantity, unit)
}

/**
 * Phase 92: 냉장고에 넣기 시트의 장소 선택. 목록이 갱신되어도 고른 장소가 남아 있으면 유지하고,
 * 사라졌을 때만 첫 장소로 바꾼다(장소가 없으면 `null`).
 */
object MoveLocationSelection {
    fun resolve(selectedId: Long?, availableIds: List<Long>): Long? =
        selectedId?.takeIf { it in availableIds } ?: availableIds.firstOrNull()
}

/**
 * Phase 92: id 로 기억한 시트 대상(수정 중인 품목·장보기 항목)이 목록에서 사라졌을 때 시트를 닫을지.
 *
 * 프로세스 종료 뒤 복원 직후에는 목록이 아직 비어 있어 대상을 못 찾으므로, 이번 화면에서 한 번이라도 찾은 뒤에
 * 사라졌을 때만 닫는다(다른 가족이 소비·폐기·삭제한 경우).
 */
object SheetTargetPresence {
    fun shouldClose(targetId: Long?, seenInList: Boolean, foundNow: Boolean): Boolean =
        targetId != null && seenInList && !foundNow
}
