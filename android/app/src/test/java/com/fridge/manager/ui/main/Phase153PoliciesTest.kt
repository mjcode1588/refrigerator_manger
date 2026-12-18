package com.fridge.manager.ui.main

import com.fridge.manager.core.di.AppModule
import com.fridge.manager.core.network.MenuRecommendationDto
import com.fridge.manager.data.repository.toMenuRecommendationDomain
import com.fridge.manager.domain.menu.TodayMenuLogic
import com.fridge.manager.domain.model.MenuCookedRecord
import com.fridge.manager.domain.model.MenuRequestConditions
import com.fridge.manager.domain.model.RecommendedMenu
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 153 — 요리했어요 가구 고정, 재료 처리 없이 기록만, `request_conditions`·`조건보다 김`. */
class Phase153PoliciesTest {

    // --- 가구 고정 ---

    @Test
    fun firstAttemptPinsCurrentHousehold() {
        assertEquals(CookedHouseholdPin.Decision.Proceed(3), CookedHouseholdPin.decide(pinned = null, current = 3))
    }

    @Test
    fun firstAttemptWithoutHouseholdDoesNothing() {
        assertEquals(CookedHouseholdPin.Decision.NoHousehold, CookedHouseholdPin.decide(pinned = null, current = null))
    }

    @Test
    fun retryOnSameHouseholdUsesPinnedHousehold() {
        assertEquals(CookedHouseholdPin.Decision.Proceed(3), CookedHouseholdPin.decide(pinned = 3, current = 3))
    }

    @Test
    fun retryAfterHouseholdSwitchIsDropped() {
        assertEquals(CookedHouseholdPin.Decision.HouseholdChanged, CookedHouseholdPin.decide(pinned = 3, current = 4))
        assertEquals(CookedHouseholdPin.Decision.HouseholdChanged, CookedHouseholdPin.decide(pinned = 3, current = null))
        assertEquals("가구가 바뀌어 다시 시도하지 않았어요", CookedHouseholdPin.CHANGED_MESSAGE)
    }

    // --- 재료 처리 없이 기록만 ---

    @Test
    fun recordOnlyEnabledWhenNotApplyingAndRefValid() {
        assertTrue(CookedRecordOnly.isEnabled(CookedMenuRef(9, 0), isApplying = false))
        assertTrue(CookedRecordOnly.isEnabled(CookedMenuRef(9, 2), isApplying = false))
    }

    @Test
    fun recordOnlyDisabledWhileApplyingOrRefInvalid() {
        assertFalse(CookedRecordOnly.isEnabled(CookedMenuRef(9, 0), isApplying = true))
        assertFalse(CookedRecordOnly.isEnabled(CookedMenuRef(9, -1), isApplying = false))
        assertFalse(CookedRecordOnly.isEnabled(CookedMenuRef(0, 1), isApplying = false))
        assertFalse(CookedRecordOnly.isEnabled(null, isApplying = false))
    }

    @Test
    fun recordOnlyOffersOneRetryForTransientFailures() {
        assertTrue(CookedRecordOnly.offerRetry(isRetry = false, httpCode = null))
        assertTrue(CookedRecordOnly.offerRetry(isRetry = false, httpCode = 503))
        assertTrue(CookedRecordOnly.offerRetry(isRetry = false, httpCode = 409))
        assertFalse(CookedRecordOnly.offerRetry(isRetry = true, httpCode = null))
        assertFalse(CookedRecordOnly.offerRetry(isRetry = false, httpCode = 404))
        assertFalse(CookedRecordOnly.offerRetry(isRetry = false, httpCode = 400))
    }

    @Test
    fun recordOnlyMessagesAndLabel() {
        assertEquals("재료 처리 없이 기록만", CookedRecordOnly.BUTTON_LABEL)
        assertEquals("요리 기록을 남겼어요", CookedRecordOnly.SUCCESS_MESSAGE)
        assertEquals("기록하지 못했어요", CookedRecordOnly.FAILED_MESSAGE)
    }

    @Test
    fun recordOnlySendUsesGivenHouseholdAndSameKey(): Unit = runBlocking {
        val sent = mutableListOf<List<Any>>()
        val request = CookedMenuRecordRequest.create(CookedMenuRef(9, 2)) { "key-1" }
        repeat(2) {
            val record = CookedRecordOnly.send(7, request) { hh, rec, idx, key ->
                sent += listOf(hh, rec, idx, key)
                MenuCookedRecord(id = 1, recommendationId = rec, menuIndex = idx, menuTitle = "두부조림", alreadyRecorded = it == 1)
            }
            assertEquals(it == 1, record.alreadyRecorded)
        }
        assertEquals(listOf(listOf<Any>(7L, 9L, 2, "key-1"), listOf<Any>(7L, 9L, 2, "key-1")), sent)
    }

    // --- request_conditions ---

    private fun parse(extra: String) = AppModule.provideJson().decodeFromString(
        MenuRecommendationDto.serializer(),
        """
        {"id":7,"household_id":1,"model_name":"m","resolved_region":"서울","created_at":"2026-12-18T00:00:00Z",
         "menus":[{"title":"A","summary":"s","cook_minutes":40}]$extra}
        """.trimIndent(),
    ).toMenuRecommendationDomain()

    @Test
    fun requestConditionsParsedWhenPresent() {
        val rec = parse(
            ""","request_conditions":{"servings":3,"max_cook_minutes":30,"fridge_only":true,"prioritize_expiring":false}""",
        )
        assertEquals(MenuRequestConditions(servings = 3, maxCookMinutes = 30, fridgeOnly = true, prioritizeExpiring = false), rec.requestConditions)
    }

    @Test
    fun requestConditionsAbsentOnOldResults() {
        assertNull(parse("").requestConditions)
        assertNull(parse(""","request_conditions":null""").requestConditions)
    }

    @Test
    fun requestConditionsNullMaxCookMinutesMeansNoLimit() {
        val rec = parse(
            ""","request_conditions":{"servings":2,"max_cook_minutes":null,"fridge_only":false,"prioritize_expiring":true}""",
        )
        val c = rec.requestConditions!!
        assertNull(c.maxCookMinutes)
        assertEquals(2, c.servings)
        assertTrue(c.prioritizeExpiring)
        assertEquals("40분", MenuCookTimeLabel.text(rec.menus[0].cookMinutes, c.maxCookMinutes))
    }

    // --- 조건보다 김 ---

    @Test
    fun cookTimeLabelShowsOverConditionOnlyWhenLonger() {
        assertEquals("40분(조건보다 김)", MenuCookTimeLabel.text(40, 30))
        assertEquals("30분", MenuCookTimeLabel.text(30, 30))
        assertEquals("20분", MenuCookTimeLabel.text(20, 30))
        assertEquals("40분", MenuCookTimeLabel.text(40, null))
        assertEquals("40분", MenuCookTimeLabel.text(40, 0))
        assertNull(MenuCookTimeLabel.text(null, 30))
    }

    @Test
    fun cardSummaryUsesCookTimeLabel() {
        val menu = RecommendedMenu(
            title = "된장찌개",
            summary = "",
            cookMinutes = 40,
            difficulty = "쉬움",
            recipeUrl = null,
            recipeSource = "웹 레시피",
            usedExpiringItems = emptyList(),
            availableIngredients = emptyList(),
            missingIngredients = emptyList(),
            estimatedMissingCostNearbyKrw = null,
            estimatedMissingCostOnlineKrw = null,
        )
        assertEquals("40분 · 보유 재료 0개", TodayMenuLogic.menuCardSummary(menu, fridgeOnly = false).text)
        assertEquals(
            "40분(조건보다 김) · 보유 재료 0개",
            TodayMenuLogic.menuCardSummary(menu, false, MenuCookTimeLabel.text(menu.cookMinutes, 30)).text,
        )
    }
}
