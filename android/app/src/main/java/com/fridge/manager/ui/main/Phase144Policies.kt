package com.fridge.manager.ui.main

import com.fridge.manager.core.network.ValidationErrorMessages
import com.fridge.manager.domain.item.ConsumePresets
import com.fridge.manager.domain.item.MoveEntryPlan
import com.fridge.manager.domain.item.SameItemMatcher
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.RecommendedMenu
import com.fridge.manager.domain.model.ShoppingItem
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.math.floor
import kotlin.math.roundToLong

/** Phase 144: 이름 비교용 정규화(같은 품목 찾기 규칙 + 공백 모두 제거). */
internal object Phase144Names {
    fun key(raw: String): String = SameItemMatcher.normalizeName(raw).replace(" ", "")
}

// ---------------------------------------------------------------------------------------------
// 1) 이 메뉴로 요리했어요
// ---------------------------------------------------------------------------------------------

/** Phase 144: `이 메뉴로 요리했어요` 바텀시트 한 줄(맞춰진 냉장고 재료). */
data class CookedUsageRow(
    val itemId: Long,
    val name: String,
    val dDay: Int?,
    val locationName: String,
    val quantity: Double,
    val unit: String,
    /** Phase 151: 서버가 양 부족 가능으로 본 재료(기본값 `다 씀`). */
    val insufficient: Boolean = false,
) {
    /** `냉장실 · 2개` */
    val stockLabel: String
        get() = "$locationName · ${ConsumePresets.formatQuantity(quantity)}$unit"
}

/** Phase 144: 재료마다 `다 씀 | 일부 씀`. */
enum class CookedUsageMode { ALL, PARTIAL }

/** Phase 144: 줄마다 고른 값(체크·다 씀/일부 씀·남은 양). */
data class CookedUsageChoice(
    val checked: Boolean,
    val mode: CookedUsageMode,
    val remaining: Double,
)

/** Phase 144: 처리할 동작. 다 씀은 `다 먹었어요`(소비), 일부 씀은 남은 양으로 맞추는 수량 차이(`quantity_delta`). */
sealed interface CookedUsageAction {
    val itemId: Long
    val name: String

    data class Finish(override val itemId: Long, override val name: String) : CookedUsageAction

    data class Remain(override val itemId: Long, override val name: String, val remaining: Double) : CookedUsageAction {
        /**
         * 보낼 때의 최신 수량 [current] 기준 차이(`remaining - current`). 이미 남은 양 이하이면(앞선 시도가 저장됐거나
         * 다른 가족이 더 썼음) 보낼 것이 없어 `null`. 다시 시도해도 두 번 빼지 않는다.
         */
        fun deltaFrom(current: Double): Double? {
            val delta = CookedUsageStepper.round(remaining - current)
            return if (delta < 0.0) delta else null
        }
    }
}

/**
 * Phase 144: 펼친 메뉴 카드의 `이 메뉴로 요리했어요` 바텀시트.
 * 줄은 메뉴의 보유 재료 중 사용 중(`ACTIVE`) 품목과 맞는 것(맞춘 품목 id, 없으면 이름), 기본 양념 제외, 임박 먼저(D-day → 이름).
 */
object CookedMenuUsage {
    const val BUTTON_LABEL = "이 메뉴로 요리했어요"
    const val CAPTION = "요리에 쓴 냉장고 재료를 정리해요. 체크를 풀면 그대로 둬요."
    const val FOOTER = "양념은 처리하지 않아요"
    const val CANCEL_LABEL = "취소"
    const val ALL_LABEL = "다 씀"
    const val PARTIAL_LABEL = "일부 씀"
    const val REMAINING_LABEL = "남은 양"
    const val EMPTY_TEXT = "정리할 냉장고 재료가 없어요."

    /** 양념/소스 카테고리 코드. 이 카테고리 품목은 처리하지 않는다. */
    const val SAUCE_CATEGORY = "SAUCE"

    /** 요리에 조금씩 쓰는 기본 양념(정규화한 이름). */
    val BASIC_SEASONINGS: Set<String> = setOf(
        "소금", "천일염", "꽃소금", "맛소금", "설탕", "흑설탕", "황설탕",
        "간장", "진간장", "국간장", "양조간장", "식초", "사과식초",
        "후추", "후춧가루", "통후추", "참기름", "들기름",
        "식용유", "올리브유", "포도씨유", "카놀라유", "해바라기유",
        "고춧가루", "깨", "참깨", "통깨", "깨소금",
        "맛술", "미림", "물엿", "올리고당", "조청",
        "액젓", "멸치액젓", "까나리액젓", "굴소스",
        "다시다", "치킨스톡", "msg", "미원",
    ).map { Phase144Names.key(it) }.toSet()

    fun title(menuTitle: String): String = "${menuTitle.trim()} 재료 사용 처리"

    fun applyLabel(count: Int): String = "재료 ${count}개 사용 처리"

    fun isSeasoning(name: String, pantrySeasonings: Collection<String> = emptyList()): Boolean {
        val key = Phase144Names.key(name)
        if (key.isEmpty()) return true
        return key in BASIC_SEASONINGS || pantrySeasonings.any { Phase144Names.key(it) == key }
    }

    fun buildRows(menu: RecommendedMenu, items: List<FoodItem>): List<CookedUsageRow> {
        val active = items.filter { it.status.equals(SameItemMatcher.STATUS_ACTIVE, ignoreCase = true) }
        val byId = active.associateBy { it.id }
        val urgentFirst = compareBy<FoodItem, Int?>(nullsLast()) { it.dDay }.thenBy { it.id }
        return menu.availableIngredients.mapNotNull { ing ->
            if (isSeasoning(ing.name, menu.pantrySeasonings)) return@mapNotNull null
            val key = Phase144Names.key(ing.name)
            ing.matchedItemId?.let { byId[it] }
                ?: active.filter { Phase144Names.key(it.name) == key }.minWithOrNull(urgentFirst)
        }
            .filterNot { it.category.equals(SAUCE_CATEGORY, ignoreCase = true) || isSeasoning(it.name, menu.pantrySeasonings) }
            .distinctBy { it.id }
            .sortedWith(compareBy<FoodItem, Int?>(nullsLast()) { it.dDay }.thenBy { it.name }.thenBy { it.id })
            .map { item ->
                CookedUsageRow(
                    itemId = item.id,
                    name = item.name,
                    dDay = item.dDay,
                    locationName = locationName(item.locationPath),
                    quantity = item.quantity,
                    unit = item.unit,
                    insufficient = InsufficientIngredientLabel.matchesItem(menu.availableIngredients, item),
                )
            }
    }

    /** 장소 경로 `냉장고 > 냉장실` 의 마지막 칸. */
    fun locationName(path: String): String =
        path.split(">").map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: path.trim()

    /**
     * 기본값: 체크, 수량이 1보다 많으면 `일부 씀`(남은 양 = 수량 − 1), 아니면 `다 씀`.
     * Phase 151: 양 부족 가능 재료는 다 쓸 가능성이 커서 항상 `다 씀`.
     */
    fun defaultChoice(row: CookedUsageRow): CookedUsageChoice {
        val partial = !row.insufficient && row.quantity > 1.0 && CookedUsageStepper.canPartial(row.quantity, row.unit)
        return CookedUsageChoice(
            checked = true,
            mode = if (partial) CookedUsageMode.PARTIAL else CookedUsageMode.ALL,
            remaining = CookedUsageStepper.initialRemaining(row.quantity, row.unit),
        )
    }

    fun choiceOf(row: CookedUsageRow, choices: Map<Long, CookedUsageChoice>): CookedUsageChoice =
        choices[row.itemId] ?: defaultChoice(row)

    /** 체크된 줄만 동작으로. 일부 씀인데 남은 양을 정할 수 없으면(수량 1개 등) 다 씀으로 본다. */
    fun buildActions(rows: List<CookedUsageRow>, choices: Map<Long, CookedUsageChoice>): List<CookedUsageAction> =
        rows.mapNotNull { row ->
            val choice = choiceOf(row, choices)
            if (!choice.checked) return@mapNotNull null
            if (choice.mode == CookedUsageMode.PARTIAL && CookedUsageStepper.canPartial(row.quantity, row.unit)) {
                val remaining = CookedUsageStepper.clamp(choice.remaining, row.quantity, row.unit)
                CookedUsageAction.Remain(row.itemId, row.name, remaining)
            } else {
                CookedUsageAction.Finish(row.itemId, row.name)
            }
        }

    fun checkedCount(rows: List<CookedUsageRow>, choices: Map<Long, CookedUsageChoice>): Int =
        rows.count { choiceOf(it, choices).checked }

    /** 결과 알림: 모두 성공 `재료 N개를 정리했어요`, 일부 실패 `N개 중 M개를 정리하지 못했어요`. */
    fun resultMessage(total: Int, failed: Int): String =
        if (failed <= 0) "재료 ${total}개를 정리했어요" else "${total}개 중 ${failed}개를 정리하지 못했어요"

    // 회전·프로세스 종료 뒤에도 고른 값을 남기는 문자열(`id,체크,모드,남은 양;…`)
    fun encodeChoices(choices: Map<Long, CookedUsageChoice>): String =
        choices.entries.joinToString(";") { (id, c) ->
            "$id,${if (c.checked) 1 else 0},${if (c.mode == CookedUsageMode.PARTIAL) "P" else "A"},${c.remaining}"
        }

    fun decodeChoices(raw: String?): Map<Long, CookedUsageChoice> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.split(";").mapNotNull { part ->
            val f = part.split(",")
            if (f.size != 4) return@mapNotNull null
            val id = f[0].toLongOrNull() ?: return@mapNotNull null
            val remaining = f[3].toDoubleOrNull() ?: return@mapNotNull null
            id to CookedUsageChoice(
                checked = f[1] == "1",
                mode = if (f[2] == "P") CookedUsageMode.PARTIAL else CookedUsageMode.ALL,
                remaining = remaining,
            )
        }.toMap()
    }
}

/** Phase 144: `일부 씀`의 `남은 양` 스테퍼. 0보다 크고 지금 수량보다 작아야 한다. */
object CookedUsageStepper {
    const val WHOLE_STEP = 1.0
    const val HALF_STEP = 0.5

    /** 소수로 나눠 쓰는 단위. 이 단위이거나 수량이 소수이면 0.5씩. */
    val FRACTIONAL_UNITS: Set<String> = setOf("kg", "l", "리터", "킬로그램", "근", "컵")

    fun round(value: Double): Double = (value * 100.0).roundToLong() / 100.0

    /** Phase 186: 무게·부피로 재는 단위. `500g` 을 1씩 줄이면 쓸 수 없으므로 양에 맞는 큰 칸으로 조절한다. */
    val BULK_UNITS: Set<String> = setOf("g", "ml", "mg", "cc", "그램", "밀리리터")

    fun isBulk(unit: String): Boolean = unit.trim().lowercase() in BULK_UNITS

    private val BULK_STEPS = listOf(500.0, 100.0, 50.0, 10.0, 5.0, 1.0)

    /**
     * 무게·부피 단위의 한 칸: 고를 수 있는 자리가 넉넉하도록(수량 ÷ 칸 ≥ 5) 가장 큰 칸을 고른다.
     * 500g → 100, 120g → 10, 25g → 5, 3000ml → 500. 5보다 적은 양은 0.5.
     */
    fun bulkStep(quantity: Double): Double =
        BULK_STEPS.firstOrNull { quantity / it >= 5.0 } ?: HALF_STEP

    fun step(quantity: Double, unit: String): Double {
        if (isBulk(unit)) return bulkStep(quantity)
        val fractionalQty = quantity != floor(quantity)
        return if (fractionalQty || unit.trim().lowercase() in FRACTIONAL_UNITS) HALF_STEP else WHOLE_STEP
    }

    fun min(quantity: Double, unit: String): Double = step(quantity, unit)

    /** 지금 수량보다 한 칸 작은 값. */
    fun max(quantity: Double, unit: String): Double = round(quantity - step(quantity, unit))

    fun canPartial(quantity: Double, unit: String): Boolean = max(quantity, unit) >= min(quantity, unit)

    fun clamp(value: Double, quantity: Double, unit: String): Double {
        if (!canPartial(quantity, unit)) return round(value)
        return round(value.coerceIn(min(quantity, unit), max(quantity, unit)))
    }

    /**
     * 처음 남은 양: 수량이 1보다 많으면 수량 − 1, 아니면 절반(한 칸 단위로 내림).
     * Phase 186: 무게·부피 단위는 1을 빼는 대신 절반(한 칸 단위로 내림)에서 시작한다.
     */
    fun initialRemaining(quantity: Double, unit: String): Double {
        val s = step(quantity, unit)
        val raw = if (quantity > 1.0 && !isBulk(unit)) quantity - 1.0 else floor((quantity / 2.0) / s) * s
        return clamp(raw, quantity, unit)
    }

    fun increase(value: Double, quantity: Double, unit: String): Double =
        clamp(value + step(quantity, unit), quantity, unit)

    fun decrease(value: Double, quantity: Double, unit: String): Double =
        clamp(value - step(quantity, unit), quantity, unit)

    fun canIncrease(value: Double, quantity: Double, unit: String): Boolean =
        canPartial(quantity, unit) && round(value) < max(quantity, unit)

    fun canDecrease(value: Double, quantity: Double, unit: String): Boolean =
        canPartial(quantity, unit) && round(value) > min(quantity, unit)
}

/** Phase 144: 사용 처리 결과(뷰모델 → 화면). */
data class CookedUsageOutcome(val total: Int, val failed: List<CookedUsageAction>) {
    val message: String get() = CookedMenuUsage.resultMessage(total, failed.size)
}

// ---------------------------------------------------------------------------------------------
// 2) 자주 등록한 품목 칩
// ---------------------------------------------------------------------------------------------

/** Phase 144: 기기에 남긴 등록 기록 한 건(새 품목 등록·장보기에서 냉장고에 넣기). */
data class RegistrationRecord(
    val name: String,
    val category: String,
    val locationId: Long?,
    val unit: String,
    val quantity: Double,
    val atMs: Long,
)

/** Phase 144: `자주 등록한 품목` 칩 하나(가장 최근 등록 값과 횟수). */
data class FrequentItem(
    val name: String,
    val category: String,
    val locationId: Long?,
    val unit: String,
    val quantity: Double,
    val count: Int,
    val lastAtMs: Long,
)

object FrequentItemRanking {
    const val TITLE = "자주 등록한 품목"
    const val MAX_ITEMS = 8
    const val WINDOW_DAYS = 90L
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** 기기에 남기는 기록 수(가구별). */
    const val MAX_RECORDS = 300

    /**
     * 최근 [WINDOW_DAYS]일 등록 기록을 이름(정규화)별로 묶어 횟수 많은 순 → 최근 순 → 이름 순, 최대 [MAX_ITEMS]개.
     * 칩 값은 그 이름의 가장 최근 기록.
     */
    fun rank(records: List<RegistrationRecord>, nowMs: Long): List<FrequentItem> {
        val since = nowMs - WINDOW_DAYS * DAY_MS
        return records
            .filter { it.atMs in since..nowMs + DAY_MS }
            .filter { Phase144Names.key(it.name).isNotEmpty() }
            .groupBy { Phase144Names.key(it.name) }
            .values
            .map { group ->
                val latest = group.maxBy { it.atMs }
                FrequentItem(
                    name = latest.name.trim(),
                    category = latest.category,
                    locationId = latest.locationId,
                    unit = latest.unit,
                    quantity = latest.quantity,
                    count = group.size,
                    lastAtMs = latest.atMs,
                )
            }
            .sortedWith(compareByDescending<FrequentItem> { it.count }.thenByDescending { it.lastAtMs }.thenBy { it.name })
            .take(MAX_ITEMS)
    }

    /**
     * 기록이 없는 이름의 사용 중 품목은 마지막 수정 시각으로 한 번 등록한 것으로 본다(이 기능 전에 등록한 품목).
     * 같은 이름이 기록에 있으면 넣지 않는다(두 번 세지 않게).
     */
    fun withActiveItems(history: List<RegistrationRecord>, activeItems: List<FoodItem>): List<RegistrationRecord> {
        val known = history.map { Phase144Names.key(it.name) }.toSet()
        val synthesized = activeItems
            .filter { Phase144Names.key(it.name) !in known }
            .mapNotNull { item ->
                val at = parseMs(item.updatedAt) ?: return@mapNotNull null
                RegistrationRecord(
                    name = item.name,
                    category = item.category,
                    locationId = item.locationId,
                    unit = item.unit,
                    quantity = item.initialQuantity,
                    atMs = at,
                )
            }
        return history + synthesized
    }

    /** 새 기록을 더하고 [WINDOW_DAYS]일 지난 기록은 버린다. 최근 [MAX_RECORDS]개만 남긴다. */
    fun append(existing: List<RegistrationRecord>, added: List<RegistrationRecord>, nowMs: Long): List<RegistrationRecord> {
        val since = nowMs - WINDOW_DAYS * DAY_MS
        return (existing + added)
            .filter { it.atMs >= since && Phase144Names.key(it.name).isNotEmpty() }
            .sortedBy { it.atMs }
            .takeLast(MAX_RECORDS)
    }

    /** 서버 시각(`2026-12-18T01:02:03Z`·오프셋·시간대 없는 값은 UTC) → 밀리초. 해석할 수 없으면 `null`. */
    fun parseMs(iso: String?): Long? {
        val text = iso?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        runCatching { return OffsetDateTime.parse(text).toInstant().toEpochMilli() }
        runCatching { return Instant.parse(text).toEpochMilli() }
        runCatching { return LocalDateTime.parse(text).toInstant(ZoneOffset.UTC).toEpochMilli() }
        return null
    }

    /** 칩을 눌렀을 때 장소: 아직 있는 장소면 그 장소, 아니면 `null`(지금 고른 장소 유지). */
    fun locationToApply(item: FrequentItem, validLocationIds: Collection<Long>): Long? =
        item.locationId?.takeIf { it in validLocationIds }
}

// ---------------------------------------------------------------------------------------------
// 3) 장보기 → 냉장고 품목별 장소·유통기한
// ---------------------------------------------------------------------------------------------

object PurchasedMoveSheet {
    const val CAPTION = "품목마다 보관 장소와 유통기한을 정해요. 유통기한은 비워 둬도 돼요."
    const val DAY_MS = 24L * 60 * 60 * 1000
    const val EXPIRY_PLACEHOLDER = "유통기한 선택"
    const val MERGE_NOTE = "기존 품목에 묶음으로 추가"
    const val PAST_PROCEED_LABEL = "그대로 넣기"

    fun title(count: Int): String = "구매한 ${count}개 냉장고에 넣기"

    fun buttonLabel(count: Int): String = "${count}개 냉장고에 넣기"

    // Phase 232: 날짜 끝 숫자에 맞는 조사
    fun pastDateMessage(date: String): String =
        "유통기한 ${date}${ValidationErrorMessages.josaForName(date, "은", "는")} 오늘보다 이전이에요. 이대로 넣을까요?"

    /**
     * 기본 장소: 이 가구에서 같은 이름(정규화)을 마지막으로 넣은 장소(아직 있을 때), 없으면 [fallback].
     */
    fun defaultLocation(
        name: String,
        records: List<RegistrationRecord>,
        validLocationIds: Collection<Long>,
        fallback: Long,
    ): Long {
        val key = Phase144Names.key(name)
        if (key.isEmpty()) return fallback
        return records
            .filter { Phase144Names.key(it.name) == key && it.locationId != null && it.locationId in validLocationIds }
            .maxByOrNull { it.atMs }
            ?.locationId
            ?: fallback
    }

    /** 품목마다 고른 장소(없으면 기본 장소)·유통기한(없으면 기한 없음)·합칠 품목으로 넣기 요청을 만든다. */
    fun buildEntries(
        items: List<ShoppingItem>,
        chosenLocations: Map<Long, Long>,
        chosenExpiry: Map<Long, String>,
        mergeTargets: Map<Long, FoodItem?>,
        validLocationIds: Collection<Long>,
        defaultLocationOf: (ShoppingItem) -> Long,
    ): List<MoveEntryPlan> = items.map { item ->
        val location = chosenLocations[item.id]?.takeIf { it in validLocationIds } ?: defaultLocationOf(item)
        SameItemMatcher.buildMoveEntry(
            shoppingItemId = item.id,
            locationId = location,
            expiryDate = chosenExpiry[item.id],
            mergeTarget = mergeTargets[item.id],
        )
    }

    /** 넣기 전 확인할 지난 날짜(가장 이른 것). 기한이 저장되지 않는 줄(기한 없는 품목에 합치기)은 보지 않는다. */
    fun earliestPastExpiry(entries: List<MoveEntryPlan>, today: LocalDate): String? =
        PastExpiryDates.earliestPast(entries.map { it.expiryDate }, today)

    /** 고른 유통기한 저장용 `[id0, epochDay0, …]`. */
    fun encodeExpiry(map: Map<Long, String>): LongArray =
        map.entries.mapNotNull { (id, date) ->
            runCatching { LocalDate.parse(date).toEpochDay() }.getOrNull()?.let { listOf(id, it) }
        }.flatten().toLongArray()

    fun decodeExpiry(raw: LongArray): Map<Long, String> =
        raw.toList().chunked(2).filter { it.size == 2 }.associate { it[0] to LocalDate.ofEpochDay(it[1]).toString() }
}
