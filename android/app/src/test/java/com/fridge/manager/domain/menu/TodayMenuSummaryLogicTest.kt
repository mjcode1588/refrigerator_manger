package com.fridge.manager.domain.menu

import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.MissingIngredient
import com.fridge.manager.domain.model.PriceOption
import com.fridge.manager.domain.model.RecommendedMenu
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 41 — `오늘 메뉴` 화면 단순화용 요약 문구 로직. */
class TodayMenuSummaryLogicTest {

    private fun option(store: String, price: Int?, channel: String = "NEARBY") = PriceOption(
        channel = channel,
        storeName = store,
        productName = "상품",
        priceKrw = price,
        priceDisplay = price?.let { "${it}원" } ?: "가격 미확인",
        distanceOrDelivery = null,
        url = null,
        note = null,
    )

    private fun missing(
        name: String,
        nearby: List<PriceOption> = emptyList(),
        online: List<PriceOption> = emptyList(),
    ) = MissingIngredient(
        name = name,
        requiredAmount = "1개",
        category = "ETC",
        nearbyMartOptions = nearby,
        onlineShoppingOptions = online,
    )

    private fun available(name: String) = AvailableIngredient(
        name = name,
        requiredAmount = "1개",
        matchedItemId = null,
        fridgeQuantity = null,
        fridgeUnit = null,
        daysUntilExpiry = null,
    )

    private fun menu(
        cookMinutes: Int? = 25,
        availableCount: Int = 6,
        missing: List<MissingIngredient> = emptyList(),
        nearbyCost: Int? = null,
        onlineCost: Int? = null,
    ) = RecommendedMenu(
        title = "두부 김치찌개",
        summary = "",
        cookMinutes = cookMinutes,
        difficulty = "쉬움",
        recipeUrl = null,
        recipeSource = "만개의레시피",
        usedExpiringItems = emptyList(),
        availableIngredients = (1..availableCount).map { available("재료$it") },
        missingIngredients = missing,
        estimatedMissingCostNearbyKrw = nearbyCost,
        estimatedMissingCostOnlineKrw = onlineCost,
    )

    @Test
    fun conditionSummary_default() {
        assertEquals(
            "2인분 · 30분 이내 · 임박 재료 우선",
            TodayMenuLogic.conditionSummary(2, 30, true, "", 0, false),
        )
    }

    @Test
    fun conditionSummary_appendsSelectionFridgeOnlyAndStyle() {
        assertEquals(
            "4인분 · 시간 제한 없음 · 주재료 3개 · 냉장고 재료만 · 얼큰한 국물",
            TodayMenuLogic.conditionSummary(4, null, false, "  얼큰한 국물 ", 3, true),
        )
    }

    // Phase 226: 이번만 뺄 재료가 있으면 끝에 `N개 빼고`
    @Test
    fun conditionSummary_appendsExcludeCount() {
        assertEquals(
            "2인분 · 30분 이내 · 임박 재료 우선 · 2개 빼고",
            TodayMenuLogic.conditionSummary(2, 30, true, "", 0, false, excludeCount = 2),
        )
        assertEquals(
            "4인분 · 시간 제한 없음 · 주재료 3개 · 냉장고 재료만 · 얼큰한 국물 · 1개 빼고",
            TodayMenuLogic.conditionSummary(4, null, false, "  얼큰한 국물 ", 3, true, excludeCount = 1),
        )
        assertEquals(
            "2인분 · 30분 이내 · 임박 재료 우선",
            TodayMenuLogic.conditionSummary(2, 30, true, "", 0, false, excludeCount = 0),
        )
    }

    @Test
    fun recommendationTimeLabel_todayYesterdayAndOlder_inKst() {
        // 2026-12-14 20:00 KST
        val now = Instant.parse("2026-12-14T11:00:00Z")
        assertEquals("오늘 오후 6:20", TodayMenuLogic.recommendationTimeLabel("2026-12-14T09:20:00Z", now))
        assertEquals("어제 오후 7:05", TodayMenuLogic.recommendationTimeLabel("2026-12-13T10:05:00Z", now))
        assertEquals("12월 12일", TodayMenuLogic.recommendationTimeLabel("2026-12-12T03:00:00Z", now))
    }

    @Test
    fun recommendationTimeLabel_usesKstDateNotUtcDate() {
        // UTC로는 12/13 16:30이지만 KST로는 12/14 01:30 → 오늘
        val now = Instant.parse("2026-12-14T11:00:00Z")
        assertEquals("오늘 오전 1:30", TodayMenuLogic.recommendationTimeLabel("2026-12-13T16:30:00Z", now))
    }

    @Test
    fun recommendationTimeLabel_unparseable_returnsNull() {
        assertNull(TodayMenuLogic.recommendationTimeLabel("어제쯤"))
        assertNull(TodayMenuLogic.recommendationTimeLabel(null))
    }

    @Test
    fun menuCardSummary_withMissing() {
        val summary = TodayMenuLogic.menuCardSummary(
            menu(missing = listOf(missing("청양고추"), missing("육수"))),
            fridgeOnly = false,
        )
        assertEquals("25분 · 보유 재료 6개 · 부족 2개", summary.text)
        assertFalse(summary.noShoppingNeeded)
    }

    @Test
    fun menuCardSummary_noMissing_marksNoShopping() {
        val summary = TodayMenuLogic.menuCardSummary(menu(cookMinutes = null, availableCount = 4), fridgeOnly = false)
        assertEquals("보유 재료 4개", summary.text)
        assertTrue(summary.noShoppingNeeded)
    }

    @Test
    fun menuCardSummary_fridgeOnly_hidesMissingCount() {
        val summary = TodayMenuLogic.menuCardSummary(menu(missing = listOf(missing("육수"))), fridgeOnly = true)
        assertEquals("25분 · 보유 재료 6개", summary.text)
        assertTrue(summary.noShoppingNeeded)
    }

    @Test
    fun cheapestPriceLabel_picksLowestAcrossChannels() {
        val ing = missing(
            "청양고추",
            nearby = listOf(option("이마트", 3980), option("GS25", null)),
            online = listOf(option("쿠팡", 1500, "ONLINE")),
        )
        assertEquals("쿠팡 1,500원", TodayMenuLogic.cheapestPriceLabel(ing))
    }

    @Test
    fun cheapestPriceLabel_tiePrefersNearby_andIgnoresZeroOrMissingPrice() {
        val tie = missing(
            "육수",
            nearby = listOf(option("이마트", 2000)),
            online = listOf(option("쿠팡", 2000, "ONLINE")),
        )
        assertEquals("이마트 2,000원", TodayMenuLogic.cheapestPriceLabel(tie))
        val none = missing("소금", nearby = listOf(option("GS25", null), option("CU", 0)))
        assertNull(TodayMenuLogic.cheapestPriceLabel(none))
    }

    @Test
    fun estimatedMissingCost_usesLowerSide() {
        assertEquals(5480, TodayMenuLogic.estimatedMissingCost(menu(nearbyCost = 6200, onlineCost = 5480)))
        assertEquals(6200, TodayMenuLogic.estimatedMissingCost(menu(nearbyCost = 6200, onlineCost = null)))
        assertNull(TodayMenuLogic.estimatedMissingCost(menu()))
    }

    @Test
    fun toggleExpandedMenu_onlyOneOpenAtATime() {
        assertEquals(1, TodayMenuLogic.toggleExpandedMenu(0, 1))
        assertNull(TodayMenuLogic.toggleExpandedMenu(1, 1))
        assertEquals(2, TodayMenuLogic.toggleExpandedMenu(null, 2))
    }
}
