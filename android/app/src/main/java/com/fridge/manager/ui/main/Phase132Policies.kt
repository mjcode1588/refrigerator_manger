package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.ConsumePresets
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.ui.components.ItemEditFields

/**
 * Phase 132: `유통기한 다른 병 추가`(묶음 추가) 버튼을 보일지·누를 수 있을지.
 *
 * 보관 중(`ACTIVE`) 품목에만 보인다. 서버는 품목당 보관 중 묶음을 50개까지 받으므로(Phase 128
 * `LOT_LIMIT_REACHED`) 이미 50개면 버튼을 끄고 [LIMIT_HINT]를 보여 준다.
 */
object AddLotEntryPolicy {
    // Phase 269: `병`이 아닌 품목에도 맞게 `묶음`으로
    const val LABEL = "유통기한이 다른 묶음 추가"
    const val CONTENT_DESCRIPTION = "유통기한이 다른 병이나 봉지를 이 품목에 묶음으로 추가"

    /** Phase 128 서버 상한(`MAX_ACTIVE_LOTS_PER_ITEM`). 등록 때 한 번에 보내는 묶음 수 상한([ItemLots.MAX_LOTS])과 다르다. */
    const val SERVER_MAX_ACTIVE_LOTS = 50
    const val LIMIT_HINT = "묶음은 최대 ${SERVER_MAX_ACTIVE_LOTS}개까지예요"

    data class State(val visible: Boolean, val enabled: Boolean, val hint: String?)

    private val HIDDEN = State(visible = false, enabled = false, hint = null)

    /**
     * @param hasCallbacks 묶음 콜백이 연결됐는지(없으면 보내지 못하므로 숨김)
     * @param saving 같은 품목의 묶음 추가(`lot-add:<itemId>`)가 진행 중인지
     */
    fun state(status: String, lotCount: Int, hasCallbacks: Boolean = true, saving: Boolean = false): State {
        if (!hasCallbacks || status != "ACTIVE") return HIDDEN
        if (lotCount >= SERVER_MAX_ACTIVE_LOTS) return State(visible = true, enabled = false, hint = LIMIT_HINT)
        return State(visible = true, enabled = !saving, hint = null)
    }
}

/**
 * Phase 132: 수정 시트에서 묶음을 추가한 뒤 품목 수량·대표 기한을 새로 받은 값으로 맞춘다.
 *
 * 저장 결과(성공)는 Room 갱신보다 먼저 올 수 있어, 창을 열 때의 품목 모습([Snapshot])과 지금 품목이 달라졌을 때
 * 입력칸과 비교 기준([ItemEditFields])의 수량·기한만 새 값으로 바꾼다. 그동안([pending]) 수정 시트는 수량·기한을
 * 보내지 않는다 — 열 때의 옛 값이 새 합계를 덮어쓰지 않게 한다.
 */
object LotAddRebase {
    data class Snapshot(
        val lotCount: Int,
        val quantity: Double,
        val expiryDate: String?,
        val updatedAt: String?,
    ) {
        companion object {
            fun of(item: FoodItem) = Snapshot(item.lots.size, item.quantity, item.expiryDate, item.updatedAt)
        }
    }

    /** 묶음 추가 결과가 품목에 반영됐는지(창을 열 때와 묶음 수·수량·기한·수정 시각 중 하나라도 다름). */
    fun itemRefreshed(snapshot: Snapshot, item: FoodItem): Boolean = Snapshot.of(item) != snapshot

    /** 비교 기준의 수량·기한만 지금 품목 값으로 바꾼다(이름·메모 등 다른 입력의 기준은 그대로). */
    fun rebaseInitial(initial: ItemEditFields, item: FoodItem): ItemEditFields {
        val fresh = ItemEditFields.fromItem(item)
        return initial.copy(quantity = fresh.quantity, expiryDate = fresh.expiryDate)
    }

    /** 입력칸에 다시 채울 수량 글자. */
    fun quantityText(item: FoodItem): String = ConsumePresets.formatQuantity(item.quantity)

    /** 입력칸에 다시 채울 기한 글자. */
    fun expiryText(item: FoodItem): String = item.expiryDate.orEmpty()

    /** 수량·기한을 보내지 않을지(묶음이 2개 이상이거나 방금 추가한 묶음의 결과를 기다리는 중). */
    fun lockQuantityExpiry(lotLocked: Boolean, pending: Boolean): Boolean = lotLocked || pending
}

/** Phase 132: 수정 시트의 묶음 안내 문구. */
object EditSheetLotHint {
    /** 수량·기한이 잠긴(묶음 2개 이상) 품목 안내. */
    fun locked(lotCount: Int): String =
        "묶음이 ${lotCount}개인 품목이에요. 병마다 수량과 기한은 묶음별로 관리해요(상세 화면의 묶음에서 수정)."

    /** 지금 합계와 대표(가장 빠른) 기한: `합계 3병 · 대표 기한 ~12/20`. */
    fun summary(item: FoodItem): String = buildString {
        append("합계 ")
        append(ConsumePresets.formatQuantity(item.quantity))
        append(ItemLots.unitLabel(item.unit))
        ItemLots.shortDate(item.expiryDate)?.let { append(" · 대표 기한 ~").append(it) }
    }
}
