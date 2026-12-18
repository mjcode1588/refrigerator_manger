package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Phase 147 — 요리했어요 다시 시도 전 동기화, 추천 이유 D-day(냉장고 품목 이름), 로그아웃 세대 확인. */
class Phase147PoliciesTest {

    private fun ing(name: String, days: Int?, matched: Long? = null) = AvailableIngredient(
        name = name,
        requiredAmount = "1개",
        matchedItemId = matched,
        fridgeQuantity = null,
        fridgeUnit = null,
        daysUntilExpiry = days,
    )

    private fun inv(id: Long, name: String, dDay: Int?) = ReasonInventoryItem(id, name, dDay)

    // ---- 1. 다시 시도 전 동기화 ----

    @Test
    fun retry_alwaysSyncsFirst() {
        assertTrue(CookedUsageRetryPolicy.mustSyncFirst(isRetry = true, unsyncedAfterConnectionLoss = false))
        assertTrue(CookedUsageRetryPolicy.mustSyncFirst(isRetry = true, unsyncedAfterConnectionLoss = true))
    }

    @Test
    fun firstAttempt_syncsOnlyWhenPreviousAttemptLeftUnsyncedData() {
        assertFalse(CookedUsageRetryPolicy.mustSyncFirst(isRetry = false, unsyncedAfterConnectionLoss = false))
        assertTrue(CookedUsageRetryPolicy.mustSyncFirst(isRetry = false, unsyncedAfterConnectionLoss = true))
    }

    @Test
    fun unsyncedAfter_onlyWhenConnectionLostAndSyncFailed() {
        assertTrue(CookedUsageRetryPolicy.unsyncedAfter(connectionLost = true, syncSucceeded = false))
        assertFalse(CookedUsageRetryPolicy.unsyncedAfter(connectionLost = true, syncSucceeded = true))
        assertFalse(CookedUsageRetryPolicy.unsyncedAfter(connectionLost = false, syncSucceeded = false))
    }

    @Test
    fun retryDelta_afterSyncUsesServerQuantity_noDoubleSubtract() {
        // 처음: 3개 → 남은 양 1개(−2). 서버엔 저장됐지만 응답이 끊김. 동기화 뒤 최신 수량 1 이면 다시 보낼 것이 없다.
        val action = CookedUsageAction.Remain(itemId = 1, name = "두부", remaining = 1.0)
        assertEquals(-2.0, action.deltaFrom(3.0)!!, 0.0001)
        assertEquals(null, action.deltaFrom(1.0))
    }

    @Test
    fun messages_areDefined() {
        assertEquals("연결을 확인한 뒤 다시 시도해 주세요.", CookedUsageRetryPolicy.SYNC_FAILED_MESSAGE)
        assertEquals("이미 처리 중이에요.", CookedUsageRetryPolicy.BUSY_MESSAGE)
    }

    // ---- 2. 추천 이유 D-day ----

    @Test
    fun reasonLine_resolvesInventoryNameToShortAiNameAndDDay() {
        val line = MenuReasonLine.build(
            usedExpiringItems = listOf("국산 두부 1모", "서울우유 1L"),
            availableIngredients = listOf(ing("두부", null, matched = 10), ing("우유", null, matched = 11)),
            inventory = listOf(inv(10, "국산 두부 1모", 1), inv(11, "서울우유 1L", 2)),
        )
        assertEquals("임박 재료 활용 · 두부 D-1, 우유 D-2", line)
    }

    @Test
    fun reasonLine_inventoryMatchIgnoresSpaceAndCase_usesEarliestDDay() {
        val resolved = ExpiringNameResolver.resolve(
            "Greek Yogurt",
            emptyList(),
            listOf(inv(1, "greekyogurt", 5), inv(2, "GREEK  yogurt", 0), inv(3, "Greek Yogurt", null)),
        )
        assertEquals(ResolvedExpiring("Greek Yogurt", 0), resolved)
    }

    @Test
    fun reasonLine_inventoryWithoutDDay_fallsBackToMatchedIngredientDDay() {
        val resolved = ExpiringNameResolver.resolve(
            "국산 두부 1모",
            listOf(ing("두부", 3, matched = 10)),
            listOf(inv(10, "국산 두부 1모", null)),
        )
        assertEquals(ResolvedExpiring("두부", 3), resolved)
    }

    @Test
    fun reasonLine_noLinkedIngredient_showsInventoryName() {
        val line = MenuReasonLine.build(
            usedExpiringItems = listOf("국산 두부 1모"),
            availableIngredients = listOf(ing("두부", 4, matched = null)),
            inventory = listOf(inv(10, "국산 두부 1모", 1)),
        )
        assertEquals("임박 재료 활용 · 국산 두부 1모 D-1", line)
    }

    @Test
    fun reasonLine_notInInventory_fallsBackToIngredientNameMatch() {
        val line = MenuReasonLine.build(
            usedExpiringItems = listOf("우유", "햄"),
            availableIngredients = listOf(ing("우유", 2)),
            inventory = listOf(inv(10, "국산 두부 1모", 1)),
        )
        assertEquals("임박 재료 활용 · 우유 D-2, 햄", line)
    }

    @Test
    fun reasonInventoryItem_fromFoodItems() {
        val food = FoodItem(
            id = 7, householdId = 1, locationId = 1, locationPath = "냉장", name = "두부", category = "ETC",
            quantity = 1.0, unit = "모", expiryDate = null, expiryType = "NONE", dDay = 2,
            expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null,
        )
        assertEquals(listOf(ReasonInventoryItem(7, "두부", 2)), ReasonInventoryItem.from(listOf(food)))
    }

    // ---- 3. 로그아웃 세대 ----

    @Test
    fun generation_writeSkippedAfterAdvance() {
        val gen = SessionGeneration()
        val token = gen.current()
        val written = mutableListOf<String>()
        gen.advance { written.clear() }
        assertFalse(gen.runIfCurrent(token) { written += "old" })
        assertTrue(written.isEmpty())
        assertTrue(gen.runIfCurrent(gen.current()) { written += "new" })
        assertEquals(listOf("new"), written)
    }

    @Test
    fun generation_writeWithCurrentTokenRuns() {
        val gen = SessionGeneration()
        val token = gen.current()
        var ran = false
        assertTrue(gen.runIfCurrent(token) { ran = true })
        assertTrue(ran)
    }

    @Test
    fun generation_advanceWaitsForRunningWrite() {
        // 쓰는 중에 지우기가 끼어들지 못한다(같은 잠금) — 지우기는 쓰기가 끝난 뒤에 실행돼 기록이 남지 않는다
        val gen = SessionGeneration()
        val token = gen.current()
        val store = mutableListOf<String>()
        val inWrite = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val writer = pool.submit {
                gen.runIfCurrent(token) {
                    inWrite.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    store += "old"
                }
            }
            assertTrue(inWrite.await(5, TimeUnit.SECONDS))
            val clearer = pool.submit { gen.advance { store.clear() } }
            release.countDown()
            writer.get(5, TimeUnit.SECONDS)
            clearer.get(5, TimeUnit.SECONDS)
            assertTrue(store.isEmpty())
            assertFalse(gen.runIfCurrent(token) { store += "late" })
            assertTrue(store.isEmpty())
        } finally {
            pool.shutdownNow()
        }
    }
}
