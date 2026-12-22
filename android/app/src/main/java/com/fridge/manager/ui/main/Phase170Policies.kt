package com.fridge.manager.ui.main

import com.fridge.manager.core.coroutines.runCatchingCancellable
import com.fridge.manager.core.error.UserFacingException
import com.fridge.manager.core.network.CreateItemRequest
import com.fridge.manager.domain.item.AiItemImport
import com.fridge.manager.domain.item.ConsumePresets
import com.fridge.manager.domain.item.ImportAttempt
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.item.LotDraftRow
import com.fridge.manager.domain.item.LotInput
import com.fridge.manager.domain.item.LotInputResult
import com.fridge.manager.domain.item.ResolvedItemImport
import com.fridge.manager.domain.item.SameItemMatcher
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.StorageLocationNode
import kotlinx.coroutines.TimeoutCancellationException
import java.io.IOException
import java.time.LocalDate

/** Phase 170: 한 번에 등록할 때 품목 하나를 서버에 보내는 방법. */
sealed interface BulkImportAction {
    data class Create(val request: CreateItemRequest) : BulkImportAction

    /** 같은 장소에 같은 품목이 이미 있어 묶음으로 더한다. */
    data class AddLot(val target: FoodItem, val lot: LotInput) : BulkImportAction
}

/** Phase 170: `AI가 찾은 N개 한 번에 등록` 창의 한 줄. */
data class BulkImportRow(
    val item: ResolvedItemImport,
    val detail: String,
    val expiryText: String,
    /** `null`이면 이 창에서 등록할 수 없다([problem] 안내, 하나씩 확인). */
    val action: BulkImportAction?,
    val problem: String? = null,
)

object BulkImport {
    const val MIN_ITEMS = 2

    /** 사진 업로드 분당 상한(서버)에 걸리지 않게, 이보다 많으면 같은 사진을 붙이지 않는다. */
    const val MAX_WITH_PHOTO = 10

    const val ATTEMPT_VALID_MS = 20L * 60 * 60 * 1000

    /** Phase 175: 고른 품목마다 보내기 전에 키와 방식을 정한다. 이미 정해져 있으면(다시 보내기) 그대로 둔다. */
    fun pinAttempts(
        rows: List<BulkImportRow>,
        selected: Set<Int>,
        nowMs: Long,
        newKey: () -> String = IdempotencyKeys::newKey,
    ): List<BulkImportRow> = rows.mapIndexed { index, row ->
        if (index !in selected || row.action == null || row.item.attempt != null) return@mapIndexed row
        val target = (row.action as? BulkImportAction.AddLot)?.target?.id
        row.copy(item = row.item.copy(attempt = ImportAttempt(newKey(), target, nowMs)))
    }

    /** 서버에 저장됐는지 알 수 없는 실패(연결 끊김·시간 초과·서버 오류·앞선 요청 처리 중). */
    fun isOutcomeUnknown(err: Throwable, httpCode: Int?): Boolean =
        err is IOException || err is TimeoutCancellationException ||
            (httpCode != null && (httpCode >= 500 || httpCode == 408 || httpCode == 409))

    fun attachesPhoto(selectedCount: Int): Boolean = selectedCount <= MAX_WITH_PHOTO

    fun rows(
        items: List<ResolvedItemImport>,
        locations: List<StorageLocationNode>,
        defaultLocationId: Long,
        categoryCodes: List<String>,
        activeItems: List<FoodItem>,
        today: LocalDate,
        nowMs: Long = System.currentTimeMillis(),
    ): List<BulkImportRow> = items.map { item ->
        val location = locations.firstOrNull { it.id == item.locationId }
            ?: locations.firstOrNull { it.id == defaultLocationId }
        val quantity = item.quantity ?: AddItemDraftState.DEFAULT_QUANTITY
        val unit = item.unit?.trim()?.ifBlank { null } ?: AddItemDraftState.DEFAULT_UNIT
        val hasExpiry = item.expiryType != AiItemImport.EXPIRY_NONE && item.expiryDate != null
        val problem = when {
            item.name.isBlank() -> "이름이 없어요. 하나씩 확인해 주세요."
            location == null -> "보관 장소를 정해 주세요."
            item.expiryType != AiItemImport.EXPIRY_NONE && item.expiryDate == null ->
                "기한 날짜를 확인해 주세요."
            hasExpiry && PastExpiryDates.isPast(item.expiryDate, today) ->
                "기한(${item.expiryDate})이 이미 지났어요. 하나씩 확인해 주세요."
            // 서버가 중복 방지 키를 24시간 보관하므로 그 전에 넉넉히 끊는다
            item.attempt != null && nowMs - item.attempt.atMs > ATTEMPT_VALID_MS ->
                "이미 등록됐을 수 있어요. 냉장고 목록을 확인해 주세요."
            item.attempt?.lotTargetId != null && activeItems.none { it.id == item.attempt.lotTargetId } ->
                "더하려던 품목이 없어졌어요. 하나씩 확인해 주세요."
            else -> null
        }
        val target = when {
            problem != null -> null
            // Phase 175: 이미 보낸 품목은 그때 방식 그대로(새 등록이었으면 목록에 보여도 더하지 않는다)
            item.attempt != null -> activeItems.firstOrNull { it.id == item.attempt.lotTargetId }
            else -> mergeTarget(item.copy(unit = unit), hasExpiry, location!!.id, activeItems)
        }
        val lot = target?.let { lotFor(item, quantity, it) }
        BulkImportRow(
            item = item,
            detail = listOfNotNull(
                location?.name,
                "${ConsumePresets.formatQuantity(quantity)}$unit",
                if (lot != null) "있던 품목에 더하기" else null,
                if (item.attempt != null) "다시 확인" else null,
            ).joinToString(" · "),
            expiryText = if (hasExpiry) "${item.expiryDate}까지" else "기한 없음",
            problem = problem,
            action = when {
                problem != null -> null
                target != null && lot != null -> BulkImportAction.AddLot(target, lot)
                else -> BulkImportAction.Create(
                    CreateItemRequest(
                        locationId = location!!.id,
                        name = item.name.trim(),
                        category = item.categoryCode?.takeIf { it in categoryCodes }
                            ?: categoryCodes.firstOrNull() ?: "ETC",
                        quantity = quantity,
                        unit = unit,
                        expiryDate = if (hasExpiry) item.expiryDate else null,
                        expiryType = if (hasExpiry) item.expiryType else AiItemImport.EXPIRY_NONE,
                        memo = item.memo?.trim()?.ifBlank { null },
                    ),
                )
            },
        )
    }

    /** 이름·단위·장소가 같은 품목. 기한 없는 품목에 기한 있는 것을 더하면 날짜가 사라지므로 그때는 새로 만든다. */
    private fun mergeTarget(
        item: ResolvedItemImport,
        hasExpiry: Boolean,
        locationId: Long,
        activeItems: List<FoodItem>,
    ): FoodItem? = SameItemMatcher.findCandidates(item.name, item.unit, activeItems)
        .firstOrNull { it.locationId == locationId && !(hasExpiry && SameItemMatcher.isNoExpiry(it)) }

    private fun lotFor(item: ResolvedItemImport, quantity: Double, target: FoodItem): LotInput? {
        val rows = listOf(LotDraftRow(quantity, item.expiryDate.orEmpty()))
        val lots = SameItemMatcher.buildMergeLots(rows, item.expiryType, target)
        return (lots as? LotInputResult.Ok)?.value?.singleOrNull()?.copy(memo = item.memo?.trim()?.take(ItemLots.MAX_MEMO)?.ifBlank { null })
    }

    fun resultMessage(added: Int, left: Int, reason: String?): String = when {
        left == 0 -> "${added}개를 등록했어요."
        reason == null -> "${added}개를 등록했어요. 남은 ${left}개는 하나씩 확인해 주세요."
        added == 0 -> "등록하지 못했어요. $reason"
        else -> "${added}개를 등록하고 ${left}개는 남겨 두었어요. $reason"
    }
}

/** Phase 171: 한 번에 등록 결과. [remaining]은 고르지 않았거나 등록하지 못한 품목(원래 순서). */
data class BulkImportOutcome(
    val registered: List<BulkImportAction>,
    val remaining: List<ResolvedItemImport>,
    /** 폼에 있던 첫 품목이 남았는지(남았으면 폼과 사진을 그대로 둔다). */
    val firstRemains: Boolean,
    val firstError: Throwable?,
)

/** Phase 171: 고른 품목을 하나씩 차례로 보낸다. 네트워크와 화면을 모르는 순서 규칙만 둔다. */
object BulkImportRunner {
    /**
     * 한 품목이 거절되면 다음 품목으로 넘어가고, 연결이 끊기거나 시간이 초과되면 나머지는 보내지 않는다.
     * [canContinue]가 `false`(가구 전환)여도 멈춘다. 어느 경우든 모든 품목이 등록됨 또는 남음 중 한쪽에 있다.
     */
    suspend fun run(
        rows: List<BulkImportRow>,
        selected: Set<Int>,
        /** 전에 보냈지만 결과를 모르는 품목의 위치. */
        sentBefore: Set<Int>,
        canContinue: suspend () -> Boolean,
        onProgress: (Int) -> Unit,
        /** 저장됐는지 모르는 실패면 `true` — 그 품목만 키를 남긴다. */
        isOutcomeUnknown: (Throwable) -> Boolean,
        send: suspend (index: Int, row: BulkImportRow) -> Unit,
    ): BulkImportOutcome {
        val registered = mutableListOf<BulkImportAction>()
        val remaining = mutableListOf<ResolvedItemImport>()
        var firstError: Throwable? = null
        var stopped = false
        var firstRemains = rows.isNotEmpty()
        rows.forEachIndexed { index, row ->
            val action = row.action.takeIf { index in selected }
            if (action != null && !stopped && !canContinue()) stopped = true
            if (action == null || stopped) {
                // 이번에 보내지 않았으면, 전에 보낸 적이 있을 때만 키가 의미 있다
                remaining += row.item.takeIf { action == null || index in sentBefore } ?: row.item.copy(attempt = null)
                return@forEachIndexed
            }
            // 시간 초과(`TimeoutCancellationException`)는 취소가 아니라 실패로 다룬다(등록 중 화면이 멈추지 않게)
            runCatchingCancellable { send(index, row) }
                .onSuccess {
                    registered += action
                    if (index == 0) firstRemains = false
                    onProgress(registered.size)
                }
                .onFailure { err ->
                    val keepKey = isOutcomeUnknown(err)
                    remaining += if (keepKey) row.item else row.item.copy(attempt = null)
                    if (firstError == null) firstError = err
                    if (err is IOException || err is TimeoutCancellationException) stopped = true
                }
        }
        return BulkImportOutcome(registered, remaining, firstRemains, firstError)
    }
}

/** Phase 175: 앞서 보낸 요청이 이미 등록된 것을 확인했다. 한 번 더 누르면 새로 등록한다. */
class AlreadyRegisteredException :
    Exception("이미 등록된 품목이에요. 냉장고 목록에서 확인해 주세요. 새로 하나 더 등록하려면 다시 눌러 주세요."),
    UserFacingException
