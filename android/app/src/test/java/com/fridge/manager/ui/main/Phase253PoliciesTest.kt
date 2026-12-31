package com.fridge.manager.ui.main

import com.fridge.manager.domain.menu.TodayMenuLogic
import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.MissingIngredient
import com.fridge.manager.domain.model.RecommendedMenu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 253: 대신 만든 메뉴 표시, 장보기 입력 안내·스크롤, 불러오는 중 안내, 추천 결과 스크롤. */
class Phase253PoliciesTest {

    // 서버 `dish_catalog.rs` 의 글 그대로
    private val fallbackSummary =
        "냉장고에 있는 재료(두부, 김치)로 만들 수 있는 요리예요. 만드는 법은 레시피 링크에서 확인해 주세요."

    private fun menu(
        recipeSource: String = "만개의레시피 검색",
        summary: String = fallbackSummary,
        missing: List<MissingIngredient> = emptyList(),
    ) = RecommendedMenu(
        title = "두부김치",
        summary = summary,
        cookMinutes = 15,
        difficulty = "보통",
        recipeUrl = "https://www.10000recipe.com/recipe/list.html?q=두부김치",
        recipeSource = recipeSource,
        usedExpiringItems = emptyList(),
        availableIngredients = listOf(
            AvailableIngredient("두부", "적당량", matchedItemId = 1, fridgeQuantity = null, fridgeUnit = null, daysUntilExpiry = 2),
            AvailableIngredient("김치", "적당량", matchedItemId = 2, fridgeQuantity = null, fridgeUnit = null, daysUntilExpiry = null),
        ),
        missingIngredients = missing,
        estimatedMissingCostNearbyKrw = null,
        estimatedMissingCostOnlineKrw = null,
    )

    // ---- 대신 만든 메뉴 ----

    @Test
    fun catalogFallback_literalsMatchServer() {
        assertEquals("만개의레시피 검색", MenuCatalogFallback.RECIPE_SOURCE)
        assertEquals("냉장고에 있는 재료(", MenuCatalogFallback.SUMMARY_HEAD)
        assertEquals("레시피 링크에서 확인해 주세요.", MenuCatalogFallback.SUMMARY_TAIL)
        assertEquals("적당량", MenuCatalogFallback.UNKNOWN_AMOUNT)
        assertEquals("양념과 부재료는 레시피에서 확인해 주세요", MenuCatalogFallback.SEASONING_NOTE)
    }

    @Test
    fun catalogFallback_needsSourceHeadAndTail() {
        assertTrue(MenuCatalogFallback.isFallback(menu()))
        // 출처만 검색 링크인 보통 메뉴(모델이 만든 메뉴에 검색 링크를 붙인 것)는 아니다
        assertFalse(MenuCatalogFallback.isFallback(menu(summary = "구수한 두부김치")))
        assertFalse(MenuCatalogFallback.isFallback(menu(recipeSource = "웹 레시피")))
        assertFalse(MenuCatalogFallback.isFallback(menu(recipeSource = "만개의레시피")))
        // 머리말만·꼬리말만 맞으면 아니다
        assertFalse(MenuCatalogFallback.isFallback(menu(summary = "냉장고에 있는 재료(두부)로 만들어요.")))
        assertFalse(MenuCatalogFallback.isFallback(menu(summary = "만드는 법은 레시피 링크에서 확인해 주세요.")))
        // 꼬리말 뒤에 글이 더 있으면 아니다
        assertFalse(MenuCatalogFallback.isFallback(menu(summary = "$fallbackSummary 끝")))
    }

    @Test
    fun catalogFallback_recipeLinkLabel() {
        assertEquals("만개의레시피에서 레시피 찾기", MenuCatalogFallback.recipeLinkLabel("만개의레시피 검색"))
        assertEquals("네이버에서 레시피 찾기", MenuCatalogFallback.recipeLinkLabel("네이버 검색"))
        // 검색 링크가 아니면 지금까지처럼
        assertEquals("웹 레시피 보기", MenuCatalogFallback.recipeLinkLabel("웹 레시피"))
        assertEquals("만개의레시피 보기", MenuCatalogFallback.recipeLinkLabel("만개의레시피"))
        // 띄어쓰기 없는 `…검색`·`검색`만 있는 글은 그대로 둔다
        assertEquals("레시피검색 보기", MenuCatalogFallback.recipeLinkLabel("레시피검색"))
        assertEquals("검색 보기", MenuCatalogFallback.recipeLinkLabel(" 검색"))
        assertEquals(
            "두부김치 만개의레시피에서 레시피 찾기",
            MenuCatalogFallback.recipeButtonDescription(" 두부김치 ", "만개의레시피 검색"),
        )
    }

    @Test
    fun catalogFallback_unknownAmountIsHidden() {
        assertNull(MenuCatalogFallback.visibleAmount("적당량"))
        assertNull(MenuCatalogFallback.visibleAmount(" 적당량 "))
        assertNull(MenuCatalogFallback.visibleAmount(""))
        assertNull(MenuCatalogFallback.visibleAmount(null))
        assertEquals("1모", MenuCatalogFallback.visibleAmount("1모"))
        assertEquals("적당량 2큰술", MenuCatalogFallback.visibleAmount("적당량 2큰술"))
    }

    @Test
    fun cardSummary_fallbackIsNotNoShopping() {
        val fallback = menu()
        // 부족 재료가 없어도, 냉장고 재료만 요청이어도 `장보기 불필요`라고 하지 않는다
        listOf(false, true).forEach { fridgeOnly ->
            val summary = TodayMenuLogic.menuCardSummary(fallback, fridgeOnly = fridgeOnly, catalogFallback = true)
            assertFalse(summary.noShoppingNeeded)
            // 그렇다고 `부족 0개`를 쓰지도 않는다
            assertEquals("15분 · 보유 재료 2개", summary.text)
        }
        // 보통 메뉴는 그대로
        assertTrue(TodayMenuLogic.menuCardSummary(fallback, fridgeOnly = false).noShoppingNeeded)
        val withMissing = menu(
            recipeSource = "웹 레시피",
            summary = "구수해요",
            missing = listOf(MissingIngredient("대파", "1대", "VEGETABLE", emptyList(), emptyList())),
        )
        val normal = TodayMenuLogic.menuCardSummary(withMissing, fridgeOnly = false)
        assertFalse(normal.noShoppingNeeded)
        assertEquals("15분 · 보유 재료 2개 · 부족 1개", normal.text)
        assertTrue(TodayMenuLogic.menuCardSummary(withMissing, fridgeOnly = true).noShoppingNeeded)
    }

    // ---- 장보기 ----

    @Test
    fun quickAddPlaceholder_shortAtLargeFont() {
        assertEquals("우리집 살 것을 입력하고 바로 추가...", ShoppingQuickAddPlaceholder.text("우리집", 1.0f))
        assertEquals("우리집 살 것을 입력하고 바로 추가...", ShoppingQuickAddPlaceholder.text("우리집", 1.29f))
        assertEquals("살 것 입력", ShoppingQuickAddPlaceholder.text("우리집", 1.3f))
        assertEquals("살 것 입력", ShoppingQuickAddPlaceholder.text("우리집", 2.0f))
        assertEquals("우리집 살 것을 입력하고 바로 추가...", ShoppingQuickAddPlaceholder.text("우리집", Float.NaN))
    }

    @Test
    fun ownAddScroll_onlyNewIds() {
        assertTrue(ShoppingOwnAddScroll.hasNewId(listOf(1L, 2L), listOf(3L, 1L, 2L)))
        assertTrue(ShoppingOwnAddScroll.hasNewId(emptyList(), listOf(1L)))
        // 같은 목록·순서 변경·삭제(구매 체크로 빠짐)는 새 품목이 아니다
        assertFalse(ShoppingOwnAddScroll.hasNewId(listOf(1L, 2L), listOf(1L, 2L)))
        assertFalse(ShoppingOwnAddScroll.hasNewId(listOf(1L, 2L), listOf(2L, 1L)))
        assertFalse(ShoppingOwnAddScroll.hasNewId(listOf(1L, 2L), listOf(2L)))
        assertFalse(ShoppingOwnAddScroll.hasNewId(listOf(1L), emptyList()))
        assertTrue(ShoppingOwnAddScroll.AFTER_TAP_WINDOW_MS > ShoppingOwnAddScroll.AFTER_SUCCESS_WINDOW_MS)
    }

    // ---- 불러오는 중 ----

    @Test
    fun initialLoading_onlyBeforeFirstRead() {
        assertEquals("불러오는 중이에요…", InitialListLoading.TEXT)
        assertTrue(InitialListLoading.isLoading(householdId = 1, loadedIds = null))
        assertFalse(InitialListLoading.isLoading(householdId = 1, loadedIds = emptySet()))
        assertFalse(InitialListLoading.isLoading(householdId = 1, loadedIds = setOf(3L)))
        // 가구가 없으면 기다릴 목록이 없다(끝나지 않는 `불러오는 중` 방지)
        assertFalse(InitialListLoading.isLoading(householdId = null, loadedIds = null))

        assertTrue(InitialListLoading.showPlaceholder(isInitialLoading = true, listEmpty = true))
        // 이미 보이는 목록은 그대로 둔다, 다 읽었는데 비었으면 빈 화면 안내
        assertFalse(InitialListLoading.showPlaceholder(isInitialLoading = true, listEmpty = false))
        assertFalse(InitialListLoading.showPlaceholder(isInitialLoading = false, listEmpty = true))
    }

    // ---- 추천 결과 스크롤 ----

    @Test
    fun menuResultScroll_lastItemAndOnlyForFinishedOne() {
        assertEquals(0, MenuResultScroll.ITEMS_AFTER_RESULT)
        assertEquals(4, MenuResultScroll.resultIndex(5))
        assertEquals(0, MenuResultScroll.resultIndex(1))
        assertNull(MenuResultScroll.resultIndex(0))

        assertTrue(MenuResultScroll.shouldScroll(pendingId = 7, shownId = 7))
        // 아직 다른 추천이 보이는 중이거나, 끝난 추천이 없으면(탭에 다시 들어옴) 내리지 않는다
        assertFalse(MenuResultScroll.shouldScroll(pendingId = 7, shownId = 6))
        assertFalse(MenuResultScroll.shouldScroll(pendingId = 7, shownId = null))
        assertFalse(MenuResultScroll.shouldScroll(pendingId = null, shownId = 7))
        assertFalse(MenuResultScroll.shouldScroll(pendingId = null, shownId = null))
    }
}
