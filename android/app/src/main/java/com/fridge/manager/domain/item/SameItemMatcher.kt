package com.fridge.manager.domain.item

import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.ui.main.KoreanText
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale

/**
 * Phase 38: 다시 산 품목을 기존 품목의 묶음으로 합치기 — 순수 로직.
 * 명세: `docs/03-features/06-item-lots.md` 4.12절(이동 API), 5.3절(같은 품목 찾기 규칙·화면).
 * `냉장고에 넣기` 시트와 `등록` 탭이 같이 쓴다.
 */
object SameItemMatcher {
    private val WHITESPACE = Regex("\\s+")

    /**
     * 앞뒤 공백 제거, 연속 공백은 1칸, 영문 대소문자 무시.
     * Phase 113: 자모가 나뉜 형태(NFD)로 저장된 이름도 같은 품목으로 찾도록 NFC 로 맞춘다(Phase 110 [KoreanText.nfc]).
     */
    fun normalizeName(raw: String): String =
        KoreanText.nfc(raw).trim().replace(WHITESPACE, " ").lowercase(Locale.ROOT)

    /** 앞뒤 공백 제거 후 같아야 한다. 새로 넣는 쪽 단위가 비어 있으면 통과. */
    fun unitsMatch(newUnit: String?, existingUnit: String): Boolean {
        val incoming = newUnit?.trim().orEmpty()
        return incoming.isEmpty() || incoming == existingUnit.trim()
    }

    /**
     * 같은 품목 후보. `ACTIVE` 품목만, 이름·단위가 맞는 것을
     * `updated_at` 내림차순 → `id` 내림차순으로 정렬한다. 첫 원소가 기본 후보.
     */
    fun findCandidates(name: String, unit: String?, items: List<FoodItem>): List<FoodItem> {
        val key = normalizeName(name)
        if (key.isEmpty()) return emptyList()
        return items
            .filter { it.status == STATUS_ACTIVE }
            .filter { normalizeName(it.name) == key && unitsMatch(unit, it.unit) }
            .sortedWith(candidateOrder)
    }

    /** 최근 수정 순(`updated_at` 내림차순, 값이 없거나 읽을 수 없으면 뒤), 같으면 `id` 내림차순. */
    val candidateOrder: Comparator<FoodItem> = Comparator { a, b ->
        val ta = parseUpdatedAt(a.updatedAt)
        val tb = parseUpdatedAt(b.updatedAt)
        val byTime = when {
            ta == null && tb == null -> 0
            ta == null -> 1
            tb == null -> -1
            else -> tb.compareTo(ta)
        }
        if (byTime != 0) byTime else b.id.compareTo(a.id)
    }

    /** ISO-8601(오프셋 있음/없음) → [Instant]. 오프셋이 없으면 UTC 로 본다. 읽을 수 없으면 null. */
    fun parseUpdatedAt(raw: String?): Instant? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { OffsetDateTime.parse(text).toInstant() }
            .recoverCatching { Instant.parse(text) }
            .recoverCatching { LocalDateTime.parse(text).toInstant(ZoneOffset.UTC) }
            .getOrNull()
    }

    /** 후보 보조 문구 `{장소} · {합계 수량}{단위}` (예: `냉장고 > 위칸 · 2봉`). */
    fun candidateLabel(item: FoodItem): String {
        val place = item.locationPath.trim().ifEmpty { "보관 장소" }
        return "$place · ${ItemLots.quantityLabel(item.quantity, item.unit)}"
    }

    fun isNoExpiry(item: FoodItem): Boolean = item.expiryType == ItemLots.EXPIRY_NONE

    // ---- 등록 탭 (명세 5.3) ----

    /**
     * 등록 탭 입력을 기존 품목에 추가할 묶음 목록으로 바꾼다.
     * - 행 해석·검증은 새 품목 등록과 같다([ItemLots.buildCreateLots], 입력 쪽 기한 없음이면 첫 행만).
     * - 합칠 품목이 기한 없는 품목(`NONE`)이면 기한을 보내지 않는다.
     * - 메모·사진·카테고리·장소는 기존 품목 값을 그대로 두므로 묶음에 넣지 않는다.
     */
    fun buildMergeLots(
        rows: List<LotDraftRow>,
        draftExpiryType: String,
        target: FoodItem,
    ): LotInputResult<List<LotInput>> {
        val lots = when (val plan = ItemLots.buildCreateLots(rows, draftExpiryType)) {
            is CreateLotsPlan.Invalid -> return LotInputResult.Invalid(plan.message)
            is CreateLotsPlan.Single -> listOf(plan.lot)
            is CreateLotsPlan.Multiple -> plan.lots
        }
        val stripExpiry = isNoExpiry(target)
        return LotInputResult.Ok(lots.map { if (stripExpiry) it.copy(expiryDate = null) else it })
    }

    /** `'김'에 묶음 2개를 추가했어요`. */
    fun mergeSuccessMessage(itemName: String, lotCount: Int): String =
        "'$itemName'에 묶음 ${lotCount}개를 추가했어요"

    /** 묶음 추가가 중간에 실패했을 때 오류 문구. 이미 추가된 묶음 수를 알린다. */
    fun mergePartialFailureMessage(reason: String, addedCount: Int): String =
        if (addedCount <= 0) reason else "$reason (묶음 ${addedCount}개는 이미 추가됐어요)"

    // ---- `냉장고에 넣기` 시트 (명세 4.12, 5.3) ----

    /**
     * 구매 완료 항목 1개의 이동 요청 값.
     * [mergeTarget] 이 있으면 그 품목에 묶음으로 합친다(장소는 서버가 무시, 기한 없는 품목이면 기한 null).
     */
    fun buildMoveEntry(
        shoppingItemId: Long,
        locationId: Long,
        expiryDate: String?,
        mergeTarget: FoodItem?,
    ): MoveEntryPlan {
        // Phase 157: 보낼 때는 언제나 `YYYY-MM-DD`(달력이 주는 값이지만 표기가 섞여 들어와도 422 가 나지 않게)
        val expiry = if (mergeTarget != null && isNoExpiry(mergeTarget)) {
            null
        } else {
            expiryDate?.let { ItemLots.isoDateOrNull(it) ?: it.trim().ifEmpty { null } }
        }
        return MoveEntryPlan(
            shoppingItemId = shoppingItemId,
            locationId = locationId,
            expiryDate = expiry,
            expiryType = if (expiry != null) EXPIRY_USE_BY else ItemLots.EXPIRY_NONE,
            mergeIntoItemId = mergeTarget?.id,
        )
    }

    /** 서버 오류 코드 → 사용자 문구. 모르는 코드면 null (서버 문구를 그대로 쓴다). */
    fun userMessageForErrorCode(code: String?): String? = when (code) {
        ERROR_MERGE_UNIT_MISMATCH -> "단위가 달라 기존 품목에 합칠 수 없어요. 해당 품목의 '기존 품목에 묶음으로 추가'를 끄고 다시 넣어 주세요."
        else -> null
    }

    const val STATUS_ACTIVE = "ACTIVE"
    const val EXPIRY_USE_BY = "USE_BY"
    const val ERROR_MERGE_UNIT_MISMATCH = "MERGE_UNIT_MISMATCH"
}

/** `move-to-inventory` 요청 원소 1개 (네트워크 DTO 로 바꾸기 전 형태). */
data class MoveEntryPlan(
    val shoppingItemId: Long,
    val locationId: Long,
    val expiryDate: String?,
    val expiryType: String,
    val mergeIntoItemId: Long?,
)
