package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.AiItemImport
import com.fridge.manager.domain.item.AiItemImportException
import com.fridge.manager.domain.menu.TodayMenuLogic
import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.MissingIngredient
import com.fridge.manager.domain.model.RecommendedMenu
import java.util.Locale

/** Phase 143: 재료 D-day 짧은 표기(`만료`·`D-Day`·`D-2`). */
internal object DDayLabel {
    fun of(days: Int): String = when {
        days < 0 -> "만료"
        days == 0 -> "D-Day"
        else -> "D-$days"
    }
}

/**
 * Phase 143: 접힌 메뉴 카드 둘째 줄 `임박 재료 활용 · 두부 D-1, 우유 D-2`.
 * 서버 `used_expiring_items` 이름에 보유 재료(`available_ingredients`)의 D-day 를 붙인다(없으면 이름만).
 * 최대 [MAX_NAMES]개, 나머지는 `+N`. 서버가 다시 센 `expiring_used_count`(Phase 142)가 더 크면 그 수로 `+N` 을 센다.
 */
object MenuReasonLine {
    const val PREFIX = "임박 재료 활용"
    const val MAX_NAMES = 3

    fun build(menu: RecommendedMenu, inventory: List<ReasonInventoryItem> = emptyList()): String? =
        build(menu.usedExpiringItems, menu.availableIngredients, menu.expiringUsedCount, inventory)

    /**
     * Phase 147: 서버 이름은 냉장고 품목 이름이므로 [inventory](냉장고 품목 이름·D-day)와 `matched_item_id` 로 D-day 를 찾고,
     * 맞춰진 AI 재료가 있으면 짧은 이름으로 보인다([ExpiringNameResolver]).
     */
    fun build(
        usedExpiringItems: List<String>,
        availableIngredients: List<AvailableIngredient>,
        expiringUsedCount: Int? = null,
        inventory: List<ReasonInventoryItem> = emptyList(),
    ): String? {
        val names = usedExpiringItems
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { normalize(it) }
        if (names.isEmpty()) return null
        val labels = names.take(MAX_NAMES).map { name ->
            val resolved = ExpiringNameResolver.resolve(name, availableIngredients, inventory)
            resolved.dDay?.let { "${resolved.label} ${DDayLabel.of(it)}" } ?: resolved.label
        }
        val total = maxOf(names.size, expiringUsedCount ?: 0)
        val rest = total - labels.size
        val list = labels.joinToString(", ") + if (rest > 0) " +$rest" else ""
        return "$PREFIX · $list"
    }

    private fun normalize(name: String): String = name.replace(" ", "").lowercase(Locale.ROOT)
}

/**
 * Phase 143: 펼친 카드의 `냉장고에 있는 재료` 순서 — 임박(D-3 이내, 만료 포함) 먼저 D-day 순, 나머지는 서버 순서 그대로.
 */
object AvailableIngredientOrder {
    const val URGENT_DAYS = 3

    fun isUrgent(ing: AvailableIngredient): Boolean = (ing.daysUntilExpiry ?: Int.MAX_VALUE) <= URGENT_DAYS

    fun sort(list: List<AvailableIngredient>): List<AvailableIngredient> =
        list.sortedBy { if (isUrgent(it)) it.daysUntilExpiry!! else Int.MAX_VALUE }
}

/**
 * Phase 143: 부족 재료를 장보기에 담을 때 메모 `된장찌개용 · 200g · 이마트 1,980원`.
 * 메뉴 이름 + 필요량 + 가장 싼 구매처(있을 때). 서버 메모 길이 제한([MAX_LENGTH])을 넘지 않게 자른다.
 */
object MissingShoppingMemo {
    /** 서버 장보기 메모 최대 길이. */
    const val MAX_LENGTH = 500

    fun build(menuTitle: String, ingredient: MissingIngredient): String? {
        val parts = listOfNotNull(
            menuTitle.trim().takeIf { it.isNotEmpty() }?.let { "${it}용" },
            ingredient.requiredAmount.trim().takeIf { it.isNotEmpty() },
            TodayMenuLogic.cheapestPriceLabel(ingredient),
        )
        if (parts.isEmpty()) return null
        val memo = parts.joinToString(" · ")
        return if (memo.length <= MAX_LENGTH) memo else memo.take(MAX_LENGTH - 1) + "…"
    }
}

/** Phase 143: 부족 재료를 담은 뒤 알림의 `장보기 보기`(장보기 탭으로 이동). */
data class ShoppingShortcutPrompt(val id: Long, val message: String) {
    companion object {
        const val ACTION_LABEL = "장보기 보기"
    }
}

/** Phase 143: 다 먹은 뒤 알림 `'우유'를 다 먹음으로 정리했어요`. */
object ConsumedSnackbarText {
    fun of(name: String): String {
        val last = name.trimEnd().lastOrNull()
        val particle = if (last != null && last in '가'..'힣' && (last - '가') % 28 == 0) "를" else "을"
        return "'$name'$particle 다 먹음으로 정리했어요"
    }
}

/**
 * Phase 143: `오늘 메뉴` 조건 카드의 `곧 먹어야 할 재료 · 두부 D-1 · 우유 D-2 · 시금치 D-3 (+2)`.
 * 보관 중이고 기한이 0~3일 남은(지나지 않은) 품목을 D-day·이름 순으로.
 */
object ExpiringStrip {
    const val PREFIX = "곧 먹어야 할 재료"
    const val MAX_DAYS = 3
    const val MAX_NAMES = 3

    fun select(items: List<FoodItem>): List<FoodItem> = items
        .filter { it.status.equals("ACTIVE", ignoreCase = true) }
        .filter { val d = it.dDay; d != null && d in 0..MAX_DAYS }
        .sortedWith(compareBy<FoodItem>({ it.dDay }, { it.name }, { it.id }))

    /** 표시할 품목이 없으면 `null`. */
    fun text(selected: List<FoodItem>): String? {
        if (selected.isEmpty()) return null
        val shown = selected.take(MAX_NAMES).joinToString(" · ") { "${it.name} ${DDayLabel.of(it.dDay ?: 0)}" }
        val rest = selected.size - MAX_NAMES
        return "$PREFIX · $shown" + if (rest > 0) " (+$rest)" else ""
    }

    /** 띠를 누르면 고른 재료에 이 품목들을 더해 재료 고르기 창을 연다(순서 유지·최대 개수). */
    fun preselect(current: List<Long>, strip: List<FoodItem>): List<Long> =
        (current + strip.map { it.id }).distinct().take(TodayMenuLogic.MAX_SELECTED_ITEMS)
}

/**
 * Phase 143: 추천 조건 중 가구별로 기억하는 값(인원수·조리 시간·임박 우선·냉장고 재료만).
 * DataStore 문자열 `v1|servings=2|cook=30|expiring=1|fridge=0` (조리 시간 제한 없음은 `cook=none`).
 * Phase 235: 마지막으로 쓴 `원하는 스타일`도 기억한다 — 있을 때만 끝에 `style=<URL-safe Base64>` 칸을 붙인다
 * (버전은 그대로 `v1`: 예전 앱은 모르는 칸을 건너뛰고, 예전 저장 문자열은 스타일 없음으로 읽힌다).
 */
data class MenuConditionDefaults(
    val servings: Int = DEFAULT_SERVINGS,
    val maxCookMinutes: Int? = DEFAULT_COOK_MINUTES,
    val prioritizeExpiring: Boolean = true,
    val fridgeOnly: Boolean = false,
    // Phase 235: 마지막으로 쓴 스타일(없으면 빈 문자열)
    val style: String = "",
) {
    fun encode(): String = listOfNotNull(
        VERSION,
        "servings=$servings",
        "cook=${maxCookMinutes ?: "none"}",
        "expiring=${if (prioritizeExpiring) 1 else 0}",
        "fridge=${if (fridgeOnly) 1 else 0}",
        // Phase 235: 사용자 글은 `|`·`=` 가 섞일 수 있어 Base64 로 바꿔 넣는다(비어 있으면 칸을 쓰지 않음)
        MenuStyleStorage.encode(style)?.let { "${MenuStyleStorage.KEY}=$it" },
    ).joinToString("|")

    companion object {
        const val VERSION = "v1"
        const val DEFAULT_SERVINGS = 2
        const val DEFAULT_COOK_MINUTES = 30
        val SERVINGS_RANGE = 1..10
        val COOK_RANGE = 1..600

        /** 깨졌거나 다른 형식이면 `null`(기본값 사용). 각 값이 범위를 벗어나면 그 값만 기본값. */
        fun decode(raw: String?): MenuConditionDefaults? {
            val parts = raw?.split('|') ?: return null
            if (parts.firstOrNull() != VERSION) return null
            val map = parts.drop(1).mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null else part.substring(0, idx) to part.substring(idx + 1)
            }.toMap()
            val default = MenuConditionDefaults()
            val servings = map["servings"]?.toIntOrNull()?.takeIf { it in SERVINGS_RANGE } ?: default.servings
            val cook = when (val c = map["cook"]) {
                null -> default.maxCookMinutes
                "none" -> null
                else -> c.toIntOrNull()?.takeIf { it in COOK_RANGE } ?: default.maxCookMinutes
            }
            return MenuConditionDefaults(
                servings = servings,
                maxCookMinutes = cook,
                prioritizeExpiring = flag(map["expiring"], default.prioritizeExpiring),
                fridgeOnly = flag(map["fridge"], default.fridgeOnly),
                style = MenuStyleStorage.decode(map[MenuStyleStorage.KEY]),
            )
        }

        private fun flag(raw: String?, fallback: Boolean): Boolean = when (raw) {
            "1" -> true
            "0" -> false
            else -> fallback
        }
    }
}

/** Phase 143: 저장된 추천 조건을 읽은 결과(가구 번호와 함께). [defaults] 가 `null` 이면 저장한 적 없음. */
data class SavedMenuConditions(val householdId: Long, val defaults: MenuConditionDefaults?)

/** Phase 143: 추천 버튼·조건 창 버튼을 누를 수 있는지와 문구. */
object MenuGenerateGate {
    const val EMPTY_FRIDGE_TITLE = "냉장고에 재료를 먼저 등록해 주세요"
    const val EMPTY_FRIDGE_ACTION = "식재료 등록하러 가기"

    fun canGenerate(
        temporarilyDisabled: Boolean,
        isGenerating: Boolean,
        dailyLimitReached: Boolean,
        hasActiveProvider: Boolean,
        activeItemCount: Int,
    ): Boolean = !temporarilyDisabled && !isGenerating && !dailyLimitReached && hasActiveProvider && activeItemCount > 0

    /** 조건 창 아래 버튼: `이 조건으로 추천받기 (오늘 N회 남음)`. 한도가 없으면 괄호를 붙이지 않는다. */
    fun applyButtonLabel(dailyLimit: Int?, remainingToday: Int?): String {
        val base = "이 조건으로 추천받기"
        return if (dailyLimit != null && dailyLimit > 0 && remainingToday != null) {
            "$base (오늘 ${remainingToday.coerceAtLeast(0)}회 남음)"
        } else {
            base
        }
    }
}

/**
 * Phase 143: 챗봇 공유 뒤 앱으로 돌아왔을 때 클립보드 확인.
 * AI 답으로 읽히면 `AI 답을 찾았어요 · 우유 외 2개` 카드(누르면 채우기), 아니면 붙여넣기 영역을 펼친다.
 */
object AiAnswerClipboard {
    const val PASTE_HINT = "AI 답을 복사한 뒤 여기를 누르세요"
    const val FILL_LABEL = "채우기"

    sealed interface ResumeAction {
        /** 공유를 띄운 적이 없다 — 아무것도 하지 않는다. */
        data object None : ResumeAction

        /** 클립보드에 AI 답이 있다 — 카드만 보여 주고 사용자가 `채우기`를 눌러야 채운다. */
        data class Found(val text: String, val count: Int, val firstName: String) : ResumeAction {
            val label: String
                get() = if (count > 1) "AI 답을 찾았어요 · $firstName 외 ${count - 1}개" else "AI 답을 찾았어요 · $firstName"
        }

        /** AI 답이 아니다(프롬프트 그대로·비어 있음) — 붙여넣기 영역을 펼치고 안내한다. */
        data object ExpandPaste : ResumeAction
    }

    fun onResume(awaitingAiAnswer: Boolean, clipboardText: String?): ResumeAction {
        if (!awaitingAiAnswer) return ResumeAction.None
        return detect(clipboardText) ?: ResumeAction.ExpandPaste
    }

    /** 공유 때 클립보드에 넣은 프롬프트(예시 JSON 포함)는 AI 답으로 보지 않는다. */
    private val PROMPT_MARKERS = listOf("[출력 형식]", "품목 정보를 JSON으로 만들어 주세요")
    private const val PROMPT_EXAMPLE_NAME = "품목 이름"

    fun detect(clipboardText: String?): ResumeAction.Found? {
        val text = clipboardText?.takeIf { it.isNotBlank() } ?: return null
        if (PROMPT_MARKERS.any { text.contains(it) }) return null
        val items = try {
            AiItemImport.parse(text)
        } catch (err: AiItemImportException) {
            return null
        } catch (err: IllegalArgumentException) {
            return null
        }
        val first = items.firstOrNull() ?: return null
        if (first.name == PROMPT_EXAMPLE_NAME) return null
        return ResumeAction.Found(text, items.size, first.name)
    }
}
