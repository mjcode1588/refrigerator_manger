package com.fridge.manager.ui.main

import com.fridge.manager.core.di.AppModule
import com.fridge.manager.core.network.MenuRecommendationDto
import com.fridge.manager.core.network.ValidationErrorMessages
import com.fridge.manager.data.repository.toMenuRecommendationDomain
import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.MenuPreferences
import com.fridge.manager.domain.model.RecommendedMenu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 149 — 못 먹는 재료 정리·검증·바뀜 확인·마지막 수정 날짜, 서버 추천 이유 우선, 요리했어요 기록 메뉴 위치·다시 시도. */
class Phase149PoliciesTest {

    // --- 목록 정리 ---

    @Test
    fun normalizeTrimsDropsEmptyAndDedupesCaseInsensitivelyKeepingOrder() {
        assertEquals(
            listOf("새우", "Milk", "땅콩"),
            AvoidIngredients.normalize(listOf("  새우 ", "", "   ", "Milk", "milk", "새우", "땅콩", "MILK ")),
        )
    }

    @Test
    fun validateLimitsTwentyItemsAfterCleanup() {
        val twenty = (1..20).map { "재료$it" }
        assertNull(AvoidIngredients.validate(twenty))
        // 중복·빈 값은 정리 뒤에 세므로 20개 안
        assertNull(AvoidIngredients.validate(twenty + listOf("재료1", " ", "")))
        assertEquals(AvoidIngredients.TOO_MANY_MESSAGE, AvoidIngredients.validate(twenty + "재료21"))
        assertEquals("최대 20개까지 적을 수 있어요", AvoidIngredients.TOO_MANY_MESSAGE)
    }

    @Test
    fun validateRejectsOverFiftyCharsAndMultiLine() {
        assertNull(AvoidIngredients.validate(listOf("가".repeat(50))))
        assertEquals(AvoidIngredients.TOO_LONG_MESSAGE, AvoidIngredients.validate(listOf("가".repeat(51))))
        assertEquals(AvoidIngredients.TOO_LONG_MESSAGE, AvoidIngredients.validate(listOf("새\n우")))
    }

    @Test
    fun addHandlesEmptyDuplicateLongAndFull() {
        val empty = AvoidIngredients.add(listOf("새우"), "   ")
        assertFalse(empty.added)
        assertNull(empty.message)

        val dup = AvoidIngredients.add(listOf("Shrimp"), " shrimp ")
        assertFalse(dup.added)
        assertEquals(AvoidIngredients.DUPLICATE_MESSAGE, dup.message)

        val long = AvoidIngredients.add(emptyList(), "가".repeat(51))
        assertEquals(AvoidIngredients.TOO_LONG_MESSAGE, long.message)

        val full = AvoidIngredients.add((1..20).map { "재료$it" }, "새우")
        assertFalse(full.added)
        assertEquals(AvoidIngredients.TOO_MANY_MESSAGE, full.message)

        val ok = AvoidIngredients.add(listOf("새우"), "  땅콩 ")
        assertTrue(ok.added)
        assertEquals(listOf("새우", "땅콩"), ok.list)
    }

    @Test
    fun singleLineReplacesNewlines() {
        assertEquals("새우 게", AvoidIngredients.singleLine("새우\n게"))
    }

    @Test
    fun removeIsCaseInsensitive() {
        assertEquals(listOf("새우"), AvoidIngredients.remove(listOf("새우", "Milk"), "milk"))
    }

    @Test
    fun examplesHideAlreadyAdded() {
        assertEquals(
            listOf("게", "호두", "우유", "밀가루", "돼지고기"),
            AvoidIngredients.visibleExamples(listOf("새우", " 땅콩 ")),
        )
        assertEquals(7, AvoidIngredients.visibleExamples(emptyList()).size)
    }

    @Test
    fun countCaptionUsesCleanedCount() {
        assertEquals("2 / 20개", AvoidIngredients.countCaption(listOf("새우", "새우", "땅콩", " ")))
    }

    // --- 바뀜 확인 ---

    @Test
    fun changedDetectionComparesCleanedListInOrder() {
        val saved = listOf("새우", "땅콩")
        assertFalse(AvoidIngredients.isChanged(listOf("새우", "땅콩"), saved))
        assertFalse(AvoidIngredients.isChanged(listOf(" 새우", "땅콩", "새우"), saved))
        assertTrue(AvoidIngredients.isChanged(listOf("땅콩", "새우"), saved))
        assertTrue(AvoidIngredients.isChanged(listOf("새우"), saved))
        assertFalse("unknown saved value is not a change", AvoidIngredients.isChanged(listOf("새우"), null))
    }

    @Test
    fun saveEnabledOnlyWhenChangedAndNotSaving() {
        val saved = listOf("새우")
        assertFalse(AvoidIngredients.canSave(listOf("새우"), saved, isSaving = false))
        assertTrue(AvoidIngredients.canSave(listOf("새우", "게"), saved, isSaving = false))
        assertFalse(AvoidIngredients.canSave(listOf("새우", "게"), saved, isSaving = true))
    }

    @Test
    fun encodeDecodeRoundTrip() {
        val list = listOf("새우", "땅콩")
        assertEquals(list, AvoidIngredients.decode(AvoidIngredients.encode(list)))
        assertEquals(emptyList<String>(), AvoidIngredients.decode(AvoidIngredients.encode(emptyList())))
    }

    // --- 마지막 수정 날짜 ---

    @Test
    fun footerDateUsesKst() {
        assertEquals("마지막 수정: 12월 18일", AvoidIngredients.lastUpdatedText("2026-12-18T03:00:00Z"))
        // UTC 12/17 15:30 = KST 12/18 00:30
        assertEquals("마지막 수정: 12월 18일", AvoidIngredients.lastUpdatedText("2026-12-17T15:30:00Z"))
        assertEquals("마지막 수정: 1월 1일", AvoidIngredients.lastUpdatedText("2026-12-31T16:00:00Z"))
    }

    @Test
    fun footerHiddenWhenMissingOrInvalid() {
        assertNull(AvoidIngredients.lastUpdatedText(null))
        assertNull(AvoidIngredients.lastUpdatedText(" "))
        assertNull(AvoidIngredients.lastUpdatedText("어제"))
    }

    // --- 조건 창 한 줄·상태 ---

    @Test
    fun conditionLineShowsCountOrSettingsLink() {
        assertEquals("못 먹는 재료 2개 적용 중", AvoidIngredientsConditionLine.text(2))
        assertEquals("못 먹는 재료 설정", AvoidIngredientsConditionLine.text(0))
        assertEquals("못 먹는 재료 설정", AvoidIngredientsConditionLine.text(null))
    }

    @Test
    fun stateOnlyExposesCurrentHousehold() {
        val st = AvoidIngredientsState(householdId = 1, saved = MenuPreferences(listOf("새우"), null))
        assertEquals(listOf("새우"), st.savedFor(1)?.avoidIngredients)
        assertNull(st.savedFor(2))
        assertNull(st.savedFor(null))
    }

    @Test
    fun validationMessageNamesAvoidIngredientsField() {
        val body = ValidationErrorMessages.fromRawBody(
            """{"detail":[{"type":"too_long","loc":["body","avoid_ingredients"],"msg":"List should have at most 20 items"}]}""",
        )
        assertEquals("못 먹는 재료는 한 번에 최대 20개까지 보낼 수 있어요.", body?.message)
        val item = ValidationErrorMessages.fromRawBody(
            """{"detail":[{"type":"string_too_long","loc":["body","avoid_ingredients",3],"msg":"String should have at most 50 characters"}]}""",
        )
        assertEquals("못 먹는 재료는 50자 이하로 입력해 주세요.", item?.message)
    }

    // --- 서버 추천 이유 우선 ---

    private fun menu(
        title: String,
        reasonLine: String? = null,
        expiring: List<String> = emptyList(),
    ) = RecommendedMenu(
        title = title,
        summary = "",
        cookMinutes = 20,
        difficulty = "쉬움",
        recipeUrl = null,
        recipeSource = "웹 레시피",
        usedExpiringItems = expiring,
        availableIngredients = expiring.map { AvailableIngredient(it, "1개", null, null, null, 1) },
        missingIngredients = emptyList(),
        estimatedMissingCostNearbyKrw = null,
        estimatedMissingCostOnlineKrw = null,
        reasonLine = reasonLine,
    )

    @Test
    fun reasonLinePrefersServerValue() {
        val m = menu("두부조림", reasonLine = "임박 재료 활용 · 두부 D-1 · 15분 요리", expiring = listOf("두부"))
        assertEquals("임박 재료 활용 · 두부 D-1 · 15분 요리", MenuReasonText.of(m, emptyList()))
    }

    @Test
    fun reasonLineFallsBackWhenServerValueMissingOrBlank() {
        val old = menu("두부조림", reasonLine = null, expiring = listOf("두부"))
        assertEquals("임박 재료 활용 · 두부 D-1", MenuReasonText.of(old, emptyList()))
        val blank = menu("두부조림", reasonLine = "  ", expiring = listOf("두부"))
        assertEquals("임박 재료 활용 · 두부 D-1", MenuReasonText.of(blank, emptyList()))
        assertNull(MenuReasonText.of(menu("계란밥"), emptyList()))
    }

    @Test
    fun dtoMapsOptionalReasonLine() {
        val json = AppModule.provideJson()
        val dto = json.decodeFromString(
            MenuRecommendationDto.serializer(),
            """
            {"id":5,"household_id":1,"model_name":"m","resolved_region":"서울","created_at":"2026-12-18T00:00:00Z",
             "menus":[{"title":"A","summary":"s","reason_line":" 냉장고 재료만 "},{"title":"B","summary":"s"},
                      {"title":"C","summary":"s","reason_line":""}]}
            """.trimIndent(),
        )
        val domain = dto.toMenuRecommendationDomain()
        assertEquals("냉장고 재료만", domain.menus[0].reasonLine)
        assertNull(domain.menus[1].reasonLine)
        assertNull(domain.menus[2].reasonLine)
    }

    // --- 요리했어요 기록: 메뉴 위치·키·다시 시도 ---

    @Test
    fun menuIndexIsServerPositionNotSortedPosition() {
        val a = menu("A")
        val b = menu("B")
        val c = menu("C")
        val server = listOf(a, b, c)
        val sortedForUi = server.sortedByDescending { it.title }
        assertEquals("C", sortedForUi[0].title)
        assertEquals(2, CookedMenuIndex.serverIndexOf(server, sortedForUi[0]))
        assertEquals(0, CookedMenuIndex.serverIndexOf(server, sortedForUi[2]))
        assertNull(CookedMenuIndex.serverIndexOf(server, menu("D")))
    }

    @Test
    fun menuIndexUsesIdentityForEqualMenus() {
        val first = menu("같은 메뉴")
        val second = menu("같은 메뉴")
        assertEquals(1, CookedMenuIndex.serverIndexOf(listOf(first, second), second))
    }

    @Test
    fun recordRequestMakesKeyOnce() {
        var n = 0
        val req = CookedMenuRecordRequest.create(CookedMenuRef(7, 1)) { "key-${++n}" }
        assertEquals("key-1", req.idempotencyKey)
        assertEquals(CookedMenuRef(7, 1), req.ref)
        assertTrue(IdempotencyKeys.isValid(CookedMenuRecordRequest.create(CookedMenuRef(7, 1)).idempotencyKey))
    }

    @Test
    fun recordRetriesOnceOnlyForTransientErrors() {
        assertEquals(2, CookedMenuRecordPolicy.MAX_ATTEMPTS)
        assertTrue(CookedMenuRecordPolicy.shouldRetry(0, null))
        assertTrue(CookedMenuRecordPolicy.shouldRetry(0, 503))
        assertTrue(CookedMenuRecordPolicy.shouldRetry(0, 409))
        assertFalse(CookedMenuRecordPolicy.shouldRetry(1, null))
        assertFalse(CookedMenuRecordPolicy.shouldRetry(0, 404))
        assertFalse(CookedMenuRecordPolicy.shouldRetry(0, 400))
    }
}
