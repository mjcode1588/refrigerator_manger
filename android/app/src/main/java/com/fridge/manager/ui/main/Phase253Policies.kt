package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.RecommendedMenu

/**
 * Phase 253: 서버가 실제 요리 목록에서 대신 만든 메뉴(서버 `dish_catalog.is_catalog_fallback_menu` 와 같은 검사).
 *
 * 이런 메뉴는 양념·부재료·분량을 적지 않았다(부족 재료 없음, 필요량 `적당량`). 그래서 `장보기 불필요`,
 * `추가 장보기 없이 지금 바로 만들 수 있어요` 처럼 다 갖췄다고 말하는 표시는 숨기고 레시피 링크를 앞에 둔다.
 */
object MenuCatalogFallback {
    /** 서버 `CATALOG_FALLBACK_RECIPE_SOURCE` */
    const val RECIPE_SOURCE = "만개의레시피 검색"

    /** 서버 `CATALOG_FALLBACK_SUMMARY_HEAD` */
    const val SUMMARY_HEAD = "냉장고에 있는 재료("

    /** 서버 `CATALOG_FALLBACK_SUMMARY_TAIL` 의 끝부분(서버는 `)로 만들 수 있는 요리예요. 만드는 법은 …` 전체로 본다). */
    const val SUMMARY_TAIL = "레시피 링크에서 확인해 주세요."

    /** 서버 `CATALOG_FALLBACK_AMOUNT` — 분량을 모를 때의 기본값이라 화면에 보이지 않는다. */
    const val UNKNOWN_AMOUNT = "적당량"

    /** 초록 `추가 장보기 없이…` 상자 자리에 보이는 안내 */
    const val SEASONING_NOTE = "양념과 부재료는 레시피에서 확인해 주세요"

    /** 레시피 출처가 검색 링크일 때 붙는 꼬리말(`만개의레시피 검색`) */
    private const val SEARCH_SUFFIX = " 검색"

    fun isFallback(menu: RecommendedMenu): Boolean =
        isFallback(menu.recipeSource, menu.summary)

    fun isFallback(recipeSource: String, summary: String): Boolean =
        recipeSource == RECIPE_SOURCE && summary.startsWith(SUMMARY_HEAD) && summary.endsWith(SUMMARY_TAIL)

    /**
     * 레시피 링크 글자. 출처가 `… 검색`이면 정해진 레시피가 아니라 검색 결과로 가므로 `…에서 레시피 찾기`,
     * 아니면 지금까지처럼 `… 보기`.
     */
    fun recipeLinkLabel(recipeSource: String): String {
        val source = recipeSource.trim()
        return if (source.endsWith(SEARCH_SUFFIX) && source.length > SEARCH_SUFFIX.length) {
            "${source.removeSuffix(SEARCH_SUFFIX)}에서 레시피 찾기"
        } else {
            "$source 보기"
        }
    }

    /** 대신 만든 메뉴의 큰 레시피 버튼을 화면 낭독기가 읽는 글(요리 이름 포함). */
    fun recipeButtonDescription(title: String, recipeSource: String): String =
        "${title.trim()} ${recipeLinkLabel(recipeSource)}"

    /** 보유 재료 칩에 필요량을 보일지 — 비었거나 `적당량`이면 숨긴다. */
    fun visibleAmount(amount: String?): String? =
        amount?.trim()?.takeIf { it.isNotEmpty() && it != UNKNOWN_AMOUNT }
}

/** Phase 253: 장보기 바로 추가 칸의 안내 글. 큰 글씨(1.3배~)에서는 긴 글이 잘려 짧은 글로 바꾼다. */
object ShoppingQuickAddPlaceholder {
    const val SHORT = "살 것 입력"

    fun text(householdName: String, fontScale: Float): String =
        if (LargeFontRowLayout.useStackedRow(fontScale)) SHORT else "$householdName 살 것을 입력하고 바로 추가..."
}

/**
 * Phase 253: 내가 방금 장보기에 추가한 품목이 보이게 목록을 맨 위로 올린다.
 *
 * 새 품목은 목록 맨 앞에 들어가는데, 키가 있는 지연 목록은 지금 보이는 첫 칸을 그대로 붙잡아 두므로 새 행이
 * 화면 위쪽 밖에 생긴다. 내가 추가했을 때만 올린다(수정·다른 가족의 변경·새로고침에는 올리지 않음).
 * 저장 성공 알림이 목록 갱신보다 먼저 올 수 있어, 잠깐([windowMs]) 동안 새 id 가 나타나면 한 번 더 올린다.
 */
object ShoppingOwnAddScroll {
    /** 저장 성공을 확인한 뒤(바로 추가·상세 추가) 목록 갱신을 기다리는 시간 */
    const val AFTER_SUCCESS_WINDOW_MS = 4_000L

    /** 결과를 화면이 받지 않는 추가(`최근 다 먹은 것` 칩)를 누른 뒤 새 행을 기다리는 시간 */
    const val AFTER_TAP_WINDOW_MS = 12_000L

    /** 이전에 없던 살 것 id 가 생겼는지(순서 변경·삭제는 아님). */
    fun hasNewId(before: Collection<Long>, after: Collection<Long>): Boolean {
        if (after.isEmpty()) return false
        val known = before.toHashSet()
        return after.any { it !in known }
    }
}

/** Phase 253: 목록을 아직 한 번도 읽지 않았을 때 `비어 있어요` 대신 보이는 조용한 안내. */
object InitialListLoading {
    const val TEXT = "불러오는 중이에요…"

    /** 가구가 정해졌는데 그 가구의 목록을 아직 읽지 않았으면 불러오는 중이다(가구가 없으면 기다릴 것이 없음). */
    fun isLoading(householdId: Long?, loadedIds: Set<Long>?): Boolean = householdId != null && loadedIds == null

    /** 불러오는 중이고 보여 줄 것이 없을 때만 안내를 보인다(이미 보이는 목록은 그대로 둔다). */
    fun showPlaceholder(isInitialLoading: Boolean, listEmpty: Boolean): Boolean = isInitialLoading && listEmpty
}

/**
 * Phase 253: 추천이 끝나면 결과 카드가 보이게 내린다. 결과는 오늘 메뉴 목록의 맨 끝 칸이다
 * (`menu_recommendation_content` 뒤에 칸을 추가하면 [ITEMS_AFTER_RESULT] 도 함께 고친다).
 */
object MenuResultScroll {
    const val ITEMS_AFTER_RESULT = 0

    /** 결과 칸의 위치. 목록이 비었으면 `null`. */
    fun resultIndex(totalItemsCount: Int): Int? =
        (totalItemsCount - 1 - ITEMS_AFTER_RESULT).takeIf { it >= 0 }

    /** 방금 끝난 추천([pendingId])이 화면에 고른 추천([shownId])이 됐을 때 내린다. */
    fun shouldScroll(pendingId: Long?, shownId: Long?): Boolean = pendingId != null && pendingId == shownId
}
