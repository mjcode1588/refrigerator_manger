package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.RecommendedMenu
import com.fridge.manager.domain.model.ShoppingItem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Phase 144 — 이 메뉴로 요리했어요, 자주 등록한 품목 칩, 장보기→냉장고 품목별 장소·유통기한. */
class Phase144PoliciesTest {

    private fun ing(name: String, matchedId: Long? = null, days: Int? = null) = AvailableIngredient(
        name = name,
        requiredAmount = "1개",
        matchedItemId = matchedId,
        fridgeQuantity = null,
        fridgeUnit = null,
        daysUntilExpiry = days,
    )

    private fun menu(available: List<AvailableIngredient>, pantry: List<String> = emptyList()) = RecommendedMenu(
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
        pantrySeasonings = pantry,
    )

    private fun food(
        id: Long,
        name: String,
        dDay: Int?,
        quantity: Double = 1.0,
        unit: String = "개",
        category: String = "ETC",
        status: String = "ACTIVE",
        locationId: Long = 1,
        updatedAt: String? = null,
    ) = FoodItem(
        id = id,
        householdId = 1,
        locationId = locationId,
        locationPath = "냉장고 > 냉장실",
        name = name,
        category = category,
        quantity = quantity,
        unit = unit,
        expiryDate = null,
        expiryType = "NONE",
        dDay = dDay,
        expiryState = ExpiryState.NONE,
        status = status,
        memo = null,
        updatedAt = updatedAt,
    )

    private fun shopping(id: Long, name: String) = ShoppingItem(
        id = id,
        householdId = 1,
        name = name,
        category = "ETC",
        quantity = 1.0,
        unit = "개",
        memo = null,
        isPurchased = true,
        purchasedBy = null,
        purchasedByNickname = null,
        purchasedAt = null,
        createdBy = 1,
        createdAt = "2026-12-18T00:00:00Z",
        updatedAt = "2026-12-18T00:00:00Z",
    )

    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    private fun rec(name: String, daysAgo: Long, locationId: Long? = 1, quantity: Double = 1.0) = RegistrationRecord(
        name = name,
        category = "ETC",
        locationId = locationId,
        unit = "개",
        quantity = quantity,
        atMs = now - daysAgo * day,
    )

    // ---- 1. 이 메뉴로 요리했어요: 줄 만들기·정렬·양념 제외 ----

    @Test
    fun cookedRows_matchByIdThenName_sortExpiringFirst() {
        val items = listOf(
            food(1, "두부", dDay = 3),
            food(2, "애호박", dDay = 1),
            food(3, "양파", dDay = null),
            food(4, "대파", dDay = 1),
        )
        val rows = CookedMenuUsage.buildRows(
            menu(listOf(ing("두부", matchedId = 1), ing("애호박"), ing("양파"), ing("대 파"))),
            items,
        )
        assertEquals(listOf("대파", "애호박", "두부", "양파"), rows.map { it.name })
        assertEquals("냉장실 · 1개", rows.first().stockLabel)
    }

    @Test
    fun cookedRows_excludeSeasoningsSauceCategoryInactiveAndUnmatched() {
        val items = listOf(
            food(1, "간장", dDay = 10),
            food(2, "고추장", dDay = 30, category = "SAUCE"),
            food(3, "두부", dDay = 2),
            food(4, "참기름", dDay = 100),
            food(5, "우유", dDay = 1, status = "CONSUMED"),
            food(6, "멸치", dDay = 50),
        )
        val rows = CookedMenuUsage.buildRows(
            menu(
                listOf(ing("간장"), ing("고추장"), ing("두부"), ing("참기름"), ing("우유"), ing("감자"), ing("멸치")),
                pantry = listOf("멸치"),
            ),
            items,
        )
        assertEquals(listOf(3L), rows.map { it.itemId })
    }

    @Test
    fun cookedRows_dedupeSameItemAndFallBackToNameWhenMatchedIdGone() {
        val items = listOf(food(7, "두부", dDay = 2))
        val rows = CookedMenuUsage.buildRows(
            menu(listOf(ing("두부", matchedId = 99), ing("두부", matchedId = 7))),
            items,
        )
        assertEquals(1, rows.size)
        assertEquals(7L, rows.single().itemId)
    }

    // ---- 1. 기본 다 씀/일부 씀, 스테퍼 범위 ----

    @Test
    fun defaultChoice_allForSingleItemPartialForMore() {
        val one = CookedUsageRow(1, "두부", 1, "냉장실", 1.0, "모")
        val three = CookedUsageRow(2, "계란", 2, "냉장실", 3.0, "개")
        assertEquals(CookedUsageMode.ALL, CookedMenuUsage.defaultChoice(one).mode)
        assertTrue(CookedMenuUsage.defaultChoice(one).checked)
        val partial = CookedMenuUsage.defaultChoice(three)
        assertEquals(CookedUsageMode.PARTIAL, partial.mode)
        assertEquals(2.0, partial.remaining, 0.0001)
    }

    @Test
    fun stepper_wholeAndHalfStepsWithBounds() {
        assertEquals(1.0, CookedUsageStepper.step(3.0, "개"), 0.0)
        assertEquals(0.5, CookedUsageStepper.step(2.0, "kg"), 0.0)
        assertEquals(0.5, CookedUsageStepper.step(1.5, "개"), 0.0)
        // 1개는 남길 수 있는 양이 없다
        assertFalse(CookedUsageStepper.canPartial(1.0, "개"))
        assertTrue(CookedUsageStepper.canPartial(1.0, "L"))
        assertEquals(0.5, CookedUsageStepper.initialRemaining(1.0, "L"), 0.0)
        // 범위: 0보다 크고 지금 수량보다 작다
        assertEquals(2.0, CookedUsageStepper.increase(2.0, 3.0, "개"), 0.0)
        assertEquals(1.0, CookedUsageStepper.decrease(1.0, 3.0, "개"), 0.0)
        assertFalse(CookedUsageStepper.canIncrease(2.0, 3.0, "개"))
        assertFalse(CookedUsageStepper.canDecrease(1.0, 3.0, "개"))
        assertEquals(1.5, CookedUsageStepper.increase(1.0, 2.0, "kg"), 0.0)
        assertEquals(1.5, CookedUsageStepper.clamp(9.0, 2.0, "kg"), 0.0)
    }

    @Test
    fun buildActions_onlyCheckedRowsAndRemainDeltaIsIdempotent() {
        val rows = listOf(
            CookedUsageRow(1, "두부", 1, "냉장실", 1.0, "모"),
            CookedUsageRow(2, "계란", 2, "냉장실", 3.0, "개"),
            CookedUsageRow(3, "양파", 5, "냉장실", 2.0, "개"),
        )
        val choices = mapOf(3L to CookedUsageChoice(checked = false, mode = CookedUsageMode.ALL, remaining = 1.0))
        val actions = CookedMenuUsage.buildActions(rows, choices)
        assertEquals(2, actions.size)
        assertEquals(CookedUsageAction.Finish(1, "두부"), actions[0])
        val remain = actions[1] as CookedUsageAction.Remain
        assertEquals(2.0, remain.remaining, 0.0)
        assertEquals(-1.0, remain.deltaFrom(3.0)!!, 0.0)
        // 이미 남은 양 이하이면(앞선 시도가 저장됨) 보내지 않는다
        assertNull(remain.deltaFrom(2.0))
        assertNull(remain.deltaFrom(1.0))
        assertEquals(2, CookedMenuUsage.checkedCount(rows, choices))
        assertEquals("재료 2개 사용 처리", CookedMenuUsage.applyLabel(2))
        assertEquals("된장찌개 재료 사용 처리", CookedMenuUsage.title("된장찌개"))
    }

    @Test
    fun choicesCodec_roundTrips() {
        val choices = mapOf(
            1L to CookedUsageChoice(true, CookedUsageMode.PARTIAL, 1.5),
            2L to CookedUsageChoice(false, CookedUsageMode.ALL, 0.0),
        )
        assertEquals(choices, CookedMenuUsage.decodeChoices(CookedMenuUsage.encodeChoices(choices)))
        assertTrue(CookedMenuUsage.decodeChoices("garbage;1,x").isEmpty())
        assertTrue(CookedMenuUsage.decodeChoices(null).isEmpty())
    }

    // ---- 1. 결과 문구 ----

    @Test
    fun resultMessage_successAndPartialFailure() {
        assertEquals("재료 3개를 정리했어요", CookedMenuUsage.resultMessage(3, 0))
        assertEquals("3개 중 1개를 정리하지 못했어요", CookedMenuUsage.resultMessage(3, 1))
        val outcome = CookedUsageOutcome(2, listOf(CookedUsageAction.Finish(1, "두부")))
        assertEquals("2개 중 1개를 정리하지 못했어요", outcome.message)
    }

    // ---- 2. 자주 등록한 품목 칩 ----

    @Test
    fun frequentRanking_countThenRecencyDedupedByNormalizedName() {
        val records = listOf(
            rec("우유", 30, quantity = 1.0),
            rec(" 우유 ", 2, locationId = 5, quantity = 2.0),
            rec("계란", 1),
            rec("두부", 10),
            rec("두부", 20),
            rec("오래된", 100),
        )
        val ranked = FrequentItemRanking.rank(records, now)
        assertEquals(listOf("우유", "두부", "계란"), ranked.map { it.name })
        val milk = ranked.first()
        assertEquals(2, milk.count)
        assertEquals(5L, milk.locationId)
        assertEquals(2.0, milk.quantity, 0.0)
    }

    @Test
    fun frequentRanking_limitsToEight() {
        val records = (1..12).map { rec("품목$it", it.toLong()) }
        val ranked = FrequentItemRanking.rank(records, now)
        assertEquals(FrequentItemRanking.MAX_ITEMS, ranked.size)
        assertEquals("품목1", ranked.first().name)
        assertTrue(FrequentItemRanking.rank(emptyList(), now).isEmpty())
    }

    @Test
    fun frequentRanking_activeItemsFillGapsWithoutDoubleCounting() {
        val history = listOf(rec("우유", 1))
        val active = listOf(
            food(1, "우유", 3, updatedAt = "2026-12-18T00:00:00Z"),
            food(2, "두부", 3, updatedAt = "2026-12-17T09:00:00+09:00"),
            food(3, "깨진시각", 3, updatedAt = "not-a-date"),
        )
        val merged = FrequentItemRanking.withActiveItems(history, active)
        assertEquals(listOf("우유", "두부"), merged.map { it.name })
        assertEquals(
            LocalDate.of(2026, 12, 17).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(),
            merged[1].atMs,
        )
        assertNull(FrequentItemRanking.parseMs(null))
        assertEquals(0L, FrequentItemRanking.parseMs("1970-01-01T00:00:00"))
    }

    @Test
    fun frequentAppend_dropsOldAndCapsRecords() {
        val old = rec("오래된", 120)
        val many = (1..FrequentItemRanking.MAX_RECORDS + 5).map { rec("품목$it", 1) }
        val next = FrequentItemRanking.append(listOf(old), many, now)
        assertEquals(FrequentItemRanking.MAX_RECORDS, next.size)
        assertFalse(next.any { it.name == "오래된" })
    }

    @Test
    fun frequentLocation_appliedOnlyWhenStillExists() {
        val item = FrequentItemRanking.rank(listOf(rec("우유", 1, locationId = 9)), now).single()
        assertEquals(9L, FrequentItemRanking.locationToApply(item, listOf(1L, 9L)))
        assertNull(FrequentItemRanking.locationToApply(item, listOf(1L)))
    }

    @Test
    fun frequentApply_fillsFieldsKeepsPhotoAndExpiry() {
        val draft = AddItemDraftState(today = { LocalDate.of(2026, 12, 18) })
        draft.expiryDate = "2026-12-30"
        draft.memo = "메모"
        val item = FrequentItem("우유", "DAIRY", 9, "L", 2.0, count = 3, lastAtMs = now)
        draft.applyFrequentItem(item, listOf(9L))
        assertEquals("우유", draft.name)
        assertEquals("DAIRY", draft.category)
        assertEquals(9L, draft.locationId)
        assertEquals("L", draft.unit)
        assertEquals(2.0, draft.quantity, 0.0)
        assertEquals("2026-12-30", draft.expiryDate)
        assertEquals("메모", draft.memo)
    }

    // ---- 3. 장보기 → 냉장고: 기본 장소·요청 만들기 ----

    @Test
    fun defaultLocation_lastUsedForSameNameElseFallback() {
        val records = listOf(rec("우유", 10, locationId = 2), rec("우 유", 1, locationId = 3), rec("두부", 1, locationId = 4))
        assertEquals(3L, PurchasedMoveSheet.defaultLocation("우유", records, listOf(1L, 2L, 3L), fallback = 1L))
        // 마지막 장소가 사라졌으면 그 전 장소
        assertEquals(2L, PurchasedMoveSheet.defaultLocation("우유", records, listOf(1L, 2L), fallback = 1L))
        assertEquals(1L, PurchasedMoveSheet.defaultLocation("계란", records, listOf(1L, 2L, 3L), fallback = 1L))
    }

    @Test
    fun buildEntries_perItemLocationExpiryAndMerge() {
        val items = listOf(shopping(10, "우유"), shopping(11, "두부"), shopping(12, "간장"))
        val noExpiryTarget = food(50, "간장", null)
        val entries = PurchasedMoveSheet.buildEntries(
            items = items,
            chosenLocations = mapOf(10L to 3L, 11L to 99L),
            chosenExpiry = mapOf(10L to "2026-12-25", 12L to "2027-01-01"),
            mergeTargets = mapOf(12L to noExpiryTarget),
            validLocationIds = listOf(1L, 2L, 3L),
            defaultLocationOf = { 2L },
        )
        assertEquals(listOf(3L, 2L, 2L), entries.map { it.locationId })
        assertEquals("2026-12-25", entries[0].expiryDate)
        assertEquals("USE_BY", entries[0].expiryType)
        assertNull(entries[1].expiryDate)
        assertEquals("NONE", entries[1].expiryType)
        // 기한 없는 품목에 합치면 기한을 보내지 않는다
        assertEquals(50L, entries[2].mergeIntoItemId)
        assertNull(entries[2].expiryDate)
        assertEquals("구매한 3개 냉장고에 넣기", PurchasedMoveSheet.title(3))
        assertEquals("3개 냉장고에 넣기", PurchasedMoveSheet.buttonLabel(3))
    }

    @Test
    fun pastExpiryAndExpiryCodec() {
        val today = LocalDate.of(2026, 12, 18)
        val entries = PurchasedMoveSheet.buildEntries(
            items = listOf(shopping(1, "우유"), shopping(2, "두부")),
            chosenLocations = emptyMap(),
            chosenExpiry = mapOf(1L to "2026-12-10", 2L to "2026-12-18"),
            mergeTargets = emptyMap(),
            validLocationIds = listOf(1L),
            defaultLocationOf = { 1L },
        )
        assertEquals("2026-12-10", PurchasedMoveSheet.earliestPastExpiry(entries, today))
        assertNull(PurchasedMoveSheet.earliestPastExpiry(entries.drop(1), today))
        val map = mapOf(1L to "2026-12-25", 2L to "2027-01-01")
        val raw = PurchasedMoveSheet.encodeExpiry(map)
        assertEquals(map, PurchasedMoveSheet.decodeExpiry(raw))
        assertArrayEquals(LongArray(0), PurchasedMoveSheet.encodeExpiry(mapOf(3L to "bad")))
    }
}
