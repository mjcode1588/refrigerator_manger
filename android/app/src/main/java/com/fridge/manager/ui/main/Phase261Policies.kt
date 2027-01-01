package com.fridge.manager.ui.main

/**
 * Phase 261: 동네 기능을 없앴다 — 추천 결과 위 한 줄에서 지역 표시를 뺐다.
 *
 * - 요청한 가족의 별명이 있으면 `○○님이 받은 추천`, 냉장고 재료만 쓴 추천이면 `냉장고 재료 전용`을 붙인다.
 * - 둘 다 없으면 보여 줄 글이 없으므로 `null`(줄을 그리지 않는다).
 */
object RecommendationMetaLine {
    fun text(requestedByNickname: String?, fridgeOnly: Boolean): String? {
        val requester = requestedByNickname?.trim()?.takeIf { it.isNotEmpty() }?.let { "${it}님이 받은 추천" }
        val mode = "냉장고 재료 전용".takeIf { fridgeOnly }
        return listOfNotNull(requester, mode).joinToString(" · ").takeIf { it.isNotEmpty() }
    }
}
