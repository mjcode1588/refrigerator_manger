package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.AiItemImport
import com.fridge.manager.domain.item.ImportCategory
import com.fridge.manager.domain.item.ImportLocation
import com.fridge.manager.domain.item.ResolvedItemImport
import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.MissingIngredient
import com.fridge.manager.domain.model.PriceOption
import com.fridge.manager.domain.model.RecommendedMenu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Phase 143 — 왜 이 메뉴인지, 부족 재료 메모, 임박 재료 띠, 추천 조건 저장, 추천 버튼 조건, AI 답 클립보드, 용어. */
class Phase143PoliciesTest {

    private fun ing(name: String, days: Int?) = AvailableIngredient(
        name = name,
        requiredAmount = "1개",
        matchedItemId = null,
        fridgeQuantity = null,
        fridgeUnit = null,
        daysUntilExpiry = days,
    )

    private fun menu(
        used: List<String>,
        available: List<AvailableIngredient> = emptyList(),
        expiringUsedCount: Int? = null,
    ) = RecommendedMenu(
        title = "된장찌개",
        summary = "",
        cookMinutes = 20,
        difficulty = "쉬움",
        recipeUrl = null,
        recipeSource = "웹 레시피",
        usedExpiringItems = used,
        availableIngredients = available,
        missingIngredients = emptyList(),
        estimatedMissingCostNearbyKrw = null,
        estimatedMissingCostOnlineKrw = null,
        expiringUsedCount = expiringUsedCount,
    )

    private fun price(store: String, krw: Int?) = PriceOption(
        channel = "MART",
        storeName = store,
        productName = "",
        priceKrw = krw,
        priceDisplay = krw?.toString() ?: "",
        distanceOrDelivery = null,
        url = null,
        note = null,
    )

    private fun missing(
        name: String = "두부",
        amount: String = "200g",
        nearby: List<PriceOption> = emptyList(),
        online: List<PriceOption> = emptyList(),
    ) = MissingIngredient(name, amount, "ETC", nearby, online)

    private fun food(id: Long, name: String, dDay: Int?, status: String = "ACTIVE") = FoodItem(
        id = id,
        householdId = 1,
        locationId = 1,
        locationPath = "냉장",
        name = name,
        category = "ETC",
        quantity = 1.0,
        unit = "개",
        expiryDate = null,
        expiryType = "NONE",
        dDay = dDay,
        expiryState = ExpiryState.NONE,
        status = status,
        memo = null,
    )

    // ---- 1. 왜 이 메뉴인지 ----

    @Test
    fun reasonLine_addsDDayFromAvailableIngredients() {
        val line = MenuReasonLine.build(menu(listOf("두부", "우유"), listOf(ing("우유", 2), ing("두부", 1))))
        assertEquals("임박 재료 활용 · 두부 D-1, 우유 D-2", line)
    }

    @Test
    fun reasonLine_fallsBackToBareNameAndFormatsTodayAndExpired() {
        val line = MenuReasonLine.build(menu(listOf("시금치", "계란", "햄"), listOf(ing("계란", 0), ing("햄", -1))))
        assertEquals("임박 재료 활용 · 시금치, 계란 D-Day, 햄 만료", line)
    }

    @Test
    fun reasonLine_showsAtMostThreeThenPlusN() {
        val line = MenuReasonLine.build(menu(listOf("a", "b", "c", "d", "e")))
        assertEquals("임박 재료 활용 · a, b, c +2", line)
    }

    @Test
    fun reasonLine_usesServerCountWhenLarger() {
        assertEquals("임박 재료 활용 · 두부 +2", MenuReasonLine.build(menu(listOf("두부"), expiringUsedCount = 3)))
        assertEquals("임박 재료 활용 · 두부", MenuReasonLine.build(menu(listOf("두부"), expiringUsedCount = 0)))
    }

    @Test
    fun reasonLine_hiddenWhenEmpty_andIgnoresBlankAndDuplicates() {
        assertNull(MenuReasonLine.build(menu(emptyList())))
        assertNull(MenuReasonLine.build(menu(listOf(" ", ""), expiringUsedCount = 2)))
        assertEquals(
            "임박 재료 활용 · 대파 D-3",
            MenuReasonLine.build(menu(listOf("대파", "대 파"), listOf(ing("대파", 3)))),
        )
    }

    @Test
    fun availableOrder_urgentFirstThenServerOrder() {
        val sorted = AvailableIngredientOrder.sort(
            listOf(ing("양파", 10), ing("두부", 2), ing("간장", null), ing("우유", -1), ing("파", 3)),
        )
        assertEquals(listOf("우유", "두부", "파", "양파", "간장"), sorted.map { it.name })
    }

    // ---- 2. 부족 재료 메모 ----

    @Test
    fun memo_menuAmountAndCheapestPrice() {
        val memo = MissingShoppingMemo.build(
            "된장찌개",
            missing(nearby = listOf(price("홈플러스", 2500), price("이마트", 1980)), online = listOf(price("쿠팡", 2100))),
        )
        assertEquals("된장찌개용 · 200g · 이마트 1,980원", memo)
    }

    @Test
    fun memo_withoutPriceOrAmount() {
        assertEquals("된장찌개용 · 200g", MissingShoppingMemo.build("된장찌개", missing(nearby = listOf(price("이마트", null)))))
        assertEquals("된장찌개용", MissingShoppingMemo.build(" 된장찌개 ", missing(amount = " ")))
        assertNull(MissingShoppingMemo.build("", missing(amount = "")))
    }

    @Test
    fun memo_keepsWithinServerLimit() {
        val memo = MissingShoppingMemo.build("가".repeat(600), missing())!!
        assertEquals(MissingShoppingMemo.MAX_LENGTH, memo.length)
        assertTrue(memo.endsWith("…"))
    }

    @Test
    fun shortcutAndConsumedTexts() {
        assertEquals("장보기 보기", ShoppingShortcutPrompt.ACTION_LABEL)
        assertEquals("'우유'를 다 먹음으로 정리했어요", ConsumedSnackbarText.of("우유"))
        assertEquals("'두부김치'를 다 먹음으로 정리했어요", ConsumedSnackbarText.of("두부김치"))
        assertEquals("'식빵'을 다 먹음으로 정리했어요", ConsumedSnackbarText.of("식빵"))
        assertEquals("'Milk'을 다 먹음으로 정리했어요", ConsumedSnackbarText.of("Milk"))
    }

    // ---- 6. 임박 재료 띠 ----

    @Test
    fun strip_selectsZeroToThreeDaysSorted() {
        val items = listOf(
            food(1, "우유", 2),
            food(2, "두부", 1),
            food(3, "요거트", -1),
            food(4, "양파", 7),
            food(5, "계란", 0),
            food(6, "햄", null),
            food(7, "시금치", 3),
            food(8, "치즈", 1, status = "CONSUMED"),
            food(9, "가지", 3),
        )
        val selected = ExpiringStrip.select(items)
        assertEquals(listOf("계란", "두부", "우유", "가지", "시금치"), selected.map { it.name })
        assertEquals("곧 먹어야 할 재료 · 계란 D-Day · 두부 D-1 · 우유 D-2 (+2)", ExpiringStrip.text(selected))
    }

    @Test
    fun strip_hiddenWhenNothingAndNoPlusWhenThreeOrLess() {
        assertNull(ExpiringStrip.text(ExpiringStrip.select(listOf(food(1, "양파", 10), food(2, "요거트", -2)))))
        assertEquals("곧 먹어야 할 재료 · 두부 D-1", ExpiringStrip.text(listOf(food(1, "두부", 1))))
    }

    @Test
    fun strip_preselectAddsToCurrentWithoutDuplicates() {
        val strip = listOf(food(2, "두부", 1), food(3, "우유", 2))
        assertEquals(listOf(5L, 2L, 3L), ExpiringStrip.preselect(listOf(5L, 2L), strip))
        val many = (1L..30L).toList()
        assertEquals(30, ExpiringStrip.preselect(many, listOf(food(99, "x", 1))).size)
    }

    // ---- 3. 추천 조건 저장 ----

    @Test
    fun conditions_roundTrip() {
        val values = listOf(
            MenuConditionDefaults(),
            MenuConditionDefaults(servings = 4, maxCookMinutes = null, prioritizeExpiring = false, fridgeOnly = true),
            MenuConditionDefaults(servings = 1, maxCookMinutes = 15),
        )
        values.forEach { assertEquals(it, MenuConditionDefaults.decode(it.encode())) }
        assertEquals("v1|servings=2|cook=30|expiring=1|fridge=0", MenuConditionDefaults().encode())
    }

    @Test
    fun conditions_decodeBrokenFallsBack() {
        assertNull(MenuConditionDefaults.decode(null))
        assertNull(MenuConditionDefaults.decode(""))
        assertNull(MenuConditionDefaults.decode("v9|servings=3"))
        assertEquals(
            MenuConditionDefaults(servings = 2, maxCookMinutes = 30, prioritizeExpiring = true, fridgeOnly = true),
            MenuConditionDefaults.decode("v1|servings=99|cook=abc|expiring=x|fridge=1|extra=1|junk"),
        )
        assertEquals(MenuConditionDefaults(), MenuConditionDefaults.decode("v1"))
    }

    // ---- 3·6. 추천 버튼 조건 ----

    @Test
    fun gate_emptyFridgeDisables() {
        assertTrue(MenuGenerateGate.canGenerate(false, false, false, true, 3))
        assertFalse(MenuGenerateGate.canGenerate(false, false, false, true, 0))
        assertFalse(MenuGenerateGate.canGenerate(false, false, true, true, 3))
        assertFalse(MenuGenerateGate.canGenerate(false, false, false, false, 3))
        assertFalse(MenuGenerateGate.canGenerate(false, true, false, true, 3))
        assertFalse(MenuGenerateGate.canGenerate(true, false, false, true, 3))
        assertEquals("냉장고에 재료를 먼저 등록해 주세요", MenuGenerateGate.EMPTY_FRIDGE_TITLE)
        assertEquals("식재료 등록하러 가기", MenuGenerateGate.EMPTY_FRIDGE_ACTION)
    }

    @Test
    fun gate_applyButtonLabel() {
        assertEquals("이 조건으로 추천받기 (오늘 2회 남음)", MenuGenerateGate.applyButtonLabel(3, 2))
        assertEquals("이 조건으로 추천받기 (오늘 0회 남음)", MenuGenerateGate.applyButtonLabel(3, -1))
        assertEquals("이 조건으로 추천받기", MenuGenerateGate.applyButtonLabel(0, 5))
        assertEquals("이 조건으로 추천받기", MenuGenerateGate.applyButtonLabel(null, null))
    }

    // ---- 7. AI 답 클립보드 ----

    @Test
    fun clipboard_foundAnswerLabel() {
        val text = """{"items":[{"name":"우유"},{"name":"두부"},{"name":"계란"}]}"""
        val action = AiAnswerClipboard.onResume(awaitingAiAnswer = true, clipboardText = text)
        action as AiAnswerClipboard.ResumeAction.Found
        assertEquals(3, action.count)
        assertEquals("AI 답을 찾았어요 · 우유 외 2개", action.label)
        assertEquals(text, action.text)
        val single = AiAnswerClipboard.detect("""답변입니다 {"name":"대파"} 끝""")!!
        assertEquals("AI 답을 찾았어요 · 대파", single.label)
    }

    @Test
    fun clipboard_notAnswerExpandsPaste() {
        assertEquals(AiAnswerClipboard.ResumeAction.ExpandPaste, AiAnswerClipboard.onResume(true, null))
        assertEquals(AiAnswerClipboard.ResumeAction.ExpandPaste, AiAnswerClipboard.onResume(true, "  "))
        assertEquals(AiAnswerClipboard.ResumeAction.ExpandPaste, AiAnswerClipboard.onResume(true, "안녕하세요"))
        assertEquals(AiAnswerClipboard.ResumeAction.ExpandPaste, AiAnswerClipboard.onResume(true, """{"items":[]}"""))
    }

    @Test
    fun clipboard_ownPromptIsNotAnAnswer() {
        val prompt = AiItemImport.buildPrompt(
            listOf(ImportCategory("DAIRY", "유제품")),
            listOf(ImportLocation(1, "냉장실", "냉장고 > 냉장실")),
            LocalDate.of(2026, 12, 18),
        )
        assertNull(AiAnswerClipboard.detect(prompt))
        assertEquals(AiAnswerClipboard.ResumeAction.ExpandPaste, AiAnswerClipboard.onResume(true, prompt))
    }

    @Test
    fun clipboard_notAwaitingDoesNothing() {
        assertEquals(
            AiAnswerClipboard.ResumeAction.None,
            AiAnswerClipboard.onResume(false, """{"items":[{"name":"우유"}]}"""),
        )
        assertEquals("AI 답을 복사한 뒤 여기를 누르세요", AiAnswerClipboard.PASTE_HINT)
        assertEquals("채우기", AiAnswerClipboard.FILL_LABEL)
    }

    @Test
    fun draft_awaitingFlagClearedOnFillAndReset_andSaved() {
        val draft = AddItemDraftState(today = { LocalDate.of(2026, 12, 18) })
        draft.awaitingAiAnswer = true
        val restored = AddItemDraftState(today = { LocalDate.of(2026, 12, 18) })
        restored.restoreFrom(AddItemDraftSaved.decode(AddItemDraftSaved.encode(draft.toSnapshot()))!!)
        assertTrue(restored.awaitingAiAnswer)

        draft.loadImports(
            listOf(ResolvedItemImport("우유", null, null, null, null, AiItemImport.EXPIRY_NONE, null, null)),
        )
        assertFalse(draft.awaitingAiAnswer)

        draft.awaitingAiAnswer = true
        draft.reset()
        assertFalse(draft.awaitingAiAnswer)
    }

    // ---- 5. 용어 ----

    @Test
    fun wording_quantityConfirm() {
        assertEquals("다 먹음으로 처리할까요?", QuantityStepDecision.CONFIRM_TITLE)
        assertTrue(QuantityStepDecision.confirmMessage("우유").contains("다 먹음으로 기록"))
    }
}
