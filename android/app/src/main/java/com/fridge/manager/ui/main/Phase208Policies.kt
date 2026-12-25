package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.item.SameItemMatcher
import com.fridge.manager.domain.model.ShoppingItem

/**
 * Phase 208: 장보기 목록을 글로 공유한다(카카오톡·문자 등). 앱을 열지 않는 가족이나 마트에 간 사람에게 보내는 용도.
 * 아직 사지 않은 것만 담는다.
 */
object ShoppingShareText {
    const val CONTENT_DESCRIPTION = "장보기 목록 공유"
    const val CHOOSER_TITLE = "장보기 목록 공유"

    fun build(items: List<ShoppingItem>): String? {
        val toBuy = items.filter { !it.isPurchased }
        if (toBuy.isEmpty()) return null
        val lines = toBuy.map { item ->
            val memo = item.memo?.trim().orEmpty()
            val base = "- ${item.name.trim()} ${ItemLots.quantityLabel(item.quantity, item.unit)}"
            if (memo.isEmpty()) base else "$base ($memo)"
        }
        return (listOf("장보기 (${toBuy.size}개)") + lines).joinToString("\n")
    }
}

/**
 * Phase 208: 장보기에 바로 추가할 때 같은 이름이 이미 장보기에 있거나 냉장고에 있으면 알려 준다(두 번 사는 일 방지).
 * 이름은 등록 탭의 같은 품목 찾기와 같은 규칙([SameItemMatcher.normalizeName])으로 정확히 같을 때만.
 */
object ShoppingAlreadyHave {
    const val ON_LIST = "이미 장보기에 있어요"

    /** [inStock]: 냉장고에 있는 품목의 (이름, `장소 · 수량` 문구). */
    fun hint(input: String, unpurchasedNames: List<String>, inStock: List<Pair<String, String>>): String? {
        val key = SameItemMatcher.normalizeName(input)
        if (key.isEmpty()) return null
        if (unpurchasedNames.any { SameItemMatcher.normalizeName(it) == key }) return ON_LIST
        val matches = inStock.filter { SameItemMatcher.normalizeName(it.first) == key }
        val first = matches.firstOrNull() ?: return null
        val more = if (matches.size > 1) " 외 ${matches.size - 1}곳" else ""
        return "냉장고에 있어요 · ${first.second}$more"
    }
}

/** Phase 208: 품목 상세 창의 `장보기에 추가`(아직 남아 있을 때도 미리 장보기에 넣는다). */
object DetailAddToShopping {
    const val LABEL = "장보기에 추가"
}
