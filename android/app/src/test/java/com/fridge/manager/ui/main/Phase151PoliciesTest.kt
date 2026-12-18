package com.fridge.manager.ui.main

import com.fridge.manager.core.di.AppModule
import com.fridge.manager.core.network.MenuRecommendationDto
import com.fridge.manager.data.repository.toMenuRecommendationDomain
import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.RecommendedMenu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 151 — 메뉴 종류 라벨, 양 부족 재료 표시·요리했어요 기본값, 조리 시간 조건보다 김 규칙. */
class Phase151PoliciesTest {

    private fun ing(name: String, matchedId: Long? = null, insufficient: Boolean = false) = AvailableIngredient(
        name = name,
        requiredAmount = "1개",
        matchedItemId = matchedId,
        fridgeQuantity = null,
        fridgeUnit = null,
        daysUntilExpiry = null,
        insufficient = insufficient,
    )

    private fun menu(available: List<AvailableIngredient>) = RecommendedMenu(
        title = "된장찌개",
        summary = "",
        cookMinutes = 20,
        difficulty = "쉬움",
        recipeUrl = null,
        recipeSource = "웹 레시피",
        usedExpiringItems = emptyList(),
        availableIngredients = available,
        missingIngredients = emptyList(),
        estimatedMissingCostNearbyKrw = null,
        estimatedMissingCostOnlineKrw = null,
    )

    private fun food(id: Long, name: String, quantity: Double, unit: String = "개") = FoodItem(
        id = id,
        householdId = 1,
        locationId = 1,
        locationPath = "냉장고 > 냉장실",
        name = name,
        category = "ETC",
        quantity = quantity,
        unit = unit,
        expiryDate = null,
        expiryType = "NONE",
        dDay = null,
        expiryState = ExpiryState.NONE,
        status = "ACTIVE",
        memo = null,
        updatedAt = null,
    )

    // --- DTO 선택 필드 ---

    @Test
    fun dtoParsesDishTypeAndInsufficientWhenPresentAbsentOrFalse() {
        val dto = AppModule.provideJson().decodeFromString(
            MenuRecommendationDto.serializer(),
            """
            {"id":7,"household_id":1,"model_name":"m","resolved_region":"서울","created_at":"2026-12-18T00:00:00Z",
             "fallback_notice":"조리 시간이 긴 메뉴 2개를 뺐어요",
             "menus":[
               {"title":"A","summary":"s","dish_type":" 국물 ","reason_line":"임박 재료 활용 · 두부 D-1 · 양 부족 가능",
                "available_ingredients":[{"name":"두부","insufficient":true},{"name":"파"},{"name":"양파","insufficient":false}]},
               {"title":"B","summary":"s"},
               {"title":"C","summary":"s","dish_type":"찜요리","future_field":1},
               {"title":"D","summary":"s","dish_type":""}
             ]}
            """.trimIndent(),
        )
        val domain = dto.toMenuRecommendationDomain()
        assertEquals("조리 시간이 긴 메뉴 2개를 뺐어요", domain.fallbackNotice)
        val a = domain.menus[0]
        assertEquals("국물", a.dishType)
        assertEquals("임박 재료 활용 · 두부 D-1 · 양 부족 가능", a.reasonLine)
        assertEquals(listOf(true, false, false), a.availableIngredients.map { it.insufficient })
        assertNull(domain.menus[1].dishType)
        assertEquals("찜요리", domain.menus[2].dishType)
        assertNull(domain.menus[3].dishType)
    }

    // --- 메뉴 종류 라벨 ---

    @Test
    fun dishTypeLabelShowsKnownTypesAndHidesOtherBlankUnknown() {
        listOf("국물", "볶음", "구이", "조림", "무침/나물", "면", "밥", "전", "샐러드").forEach {
            assertEquals(it, MenuDishTypeLabel.of(it))
        }
        assertEquals("볶음", MenuDishTypeLabel.of(" 볶음 "))
        assertNull(MenuDishTypeLabel.of("기타"))
        assertNull(MenuDishTypeLabel.of(null))
        assertNull(MenuDishTypeLabel.of(""))
        assertNull(MenuDishTypeLabel.of("   "))
        assertNull(MenuDishTypeLabel.of("찜요리"))
        assertNull(MenuDishTypeLabel.of("무침"))
    }

    @Test
    fun dishTypeContentDescriptionNamesMenuKind() {
        assertEquals("메뉴 종류 국물", MenuDishTypeLabel.contentDescription("국물"))
    }

    // --- 양 부족 재료 ---

    @Test
    fun insufficientLabelShownOnlyForFlaggedIngredient() {
        assertEquals("양 부족 가능", InsufficientIngredientLabel.LABEL)
        assertTrue(InsufficientIngredientLabel.isShown(ing("두부", insufficient = true)))
        assertFalse(InsufficientIngredientLabel.isShown(ing("두부")))
    }

    @Test
    fun cookedSheetDefaultsInsufficientRowsToAllUsed() {
        val m = menu(
            listOf(
                ing("두부", matchedId = 1, insufficient = true),
                ing("계란", insufficient = true),
                ing("감자", matchedId = 3),
            ),
        )
        val items = listOf(food(1, "두부", 3.0), food(2, "계란", 10.0), food(3, "감자", 4.0))
        val rows = CookedMenuUsage.buildRows(m, items).associateBy { it.itemId }
        assertTrue(rows.getValue(1).insufficient)
        assertTrue(rows.getValue(2).insufficient)
        assertFalse(rows.getValue(3).insufficient)

        assertEquals(CookedUsageMode.ALL, CookedMenuUsage.defaultChoice(rows.getValue(1)).mode)
        assertEquals(CookedUsageMode.ALL, CookedMenuUsage.defaultChoice(rows.getValue(2)).mode)
        assertTrue(CookedMenuUsage.defaultChoice(rows.getValue(1)).checked)
        // 양 부족이 아니면 Phase 144 그대로(수량 1 초과면 일부 씀)
        assertEquals(CookedUsageMode.PARTIAL, CookedMenuUsage.defaultChoice(rows.getValue(3)).mode)

        val actions = CookedMenuUsage.buildActions(rows.values.toList(), emptyMap())
        assertTrue(actions.filter { it.itemId != 3L }.all { it is CookedUsageAction.Finish })
    }

    @Test
    fun insufficientMatchByIdDoesNotLeakToOtherItemWithSameName() {
        val m = menu(listOf(ing("두부", matchedId = 1, insufficient = true)))
        assertTrue(InsufficientIngredientLabel.matchesItem(m.availableIngredients, food(1, "두부", 2.0)))
        assertFalse(InsufficientIngredientLabel.matchesItem(m.availableIngredients, food(9, "두부", 2.0)))
    }

    // --- 조리 시간 조건보다 김 ---

    @Test
    fun cookTimeOverOnlyWhenBothKnownAndLonger() {
        assertEquals("조건보다 김", CookTimeOverCondition.LABEL)
        assertTrue(CookTimeOverCondition.isOver(cookMinutes = 40, maxCookMinutes = 30))
        assertFalse(CookTimeOverCondition.isOver(cookMinutes = 30, maxCookMinutes = 30))
        assertFalse(CookTimeOverCondition.isOver(cookMinutes = 20, maxCookMinutes = 30))
        assertFalse(CookTimeOverCondition.isOver(cookMinutes = null, maxCookMinutes = 30))
        assertFalse(CookTimeOverCondition.isOver(cookMinutes = 40, maxCookMinutes = null))
        assertFalse(CookTimeOverCondition.isOver(cookMinutes = 40, maxCookMinutes = 0))
    }
}
