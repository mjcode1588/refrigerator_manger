package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.FoodItem

/**
 * Phase 151: 접힌 메뉴 카드 제목 옆 메뉴 종류 라벨(Phase 150 `dish_type`).
 * 서버가 정한 9종만 보이고 `기타`·빈 값·모르는 값은 숨긴다.
 */
object MenuDishTypeLabel {
    val SHOWN_TYPES: List<String> = listOf("국물", "볶음", "구이", "조림", "무침/나물", "면", "밥", "전", "샐러드")

    /** 보여 줄 라벨. 숨기면 `null`. */
    fun of(dishType: String?): String? = dishType?.trim()?.takeIf { it in SHOWN_TYPES }

    /** 화면 읽기 프로그램용: `메뉴 종류 국물`. */
    fun contentDescription(label: String): String = "메뉴 종류 $label"
}

/** Phase 151: 펼친 카드 냉장고 재료의 `양 부족 가능` 표시(Phase 150 `insufficient`). */
object InsufficientIngredientLabel {
    const val LABEL = "양 부족 가능"

    fun isShown(ingredient: AvailableIngredient): Boolean = ingredient.insufficient

    /**
     * `이 메뉴로 요리했어요` 줄(냉장고 품목)이 양 부족 재료와 맞는지. 맞춘 품목 id가 같거나,
     * id가 없으면 이름(정규화)이 같으면 맞는 것으로 본다.
     */
    fun matchesItem(menuIngredients: List<AvailableIngredient>, item: FoodItem): Boolean {
        val key = Phase144Names.key(item.name)
        return menuIngredients.any { ing ->
            ing.insufficient && (
                ing.matchedItemId == item.id ||
                    (ing.matchedItemId == null && Phase144Names.key(ing.name) == key)
                )
        }
    }
}

/**
 * Phase 151: 조리 시간 조건보다 긴 메뉴 표시 규칙. 저장된 추천 조건은 추천 뒤에 바뀔 수 있어 쓰지 않는다.
 * Phase 153: 응답의 이번 추천 요청 조건(Phase 152 `request_conditions.max_cook_minutes`)으로 카드에 연결했다([MenuCookTimeLabel]).
 */
object CookTimeOverCondition {
    const val LABEL = "조건보다 김"

    fun isOver(cookMinutes: Int?, maxCookMinutes: Int?): Boolean =
        cookMinutes != null && maxCookMinutes != null && maxCookMinutes > 0 && cookMinutes > maxCookMinutes
}
