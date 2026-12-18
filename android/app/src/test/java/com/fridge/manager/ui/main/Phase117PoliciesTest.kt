package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.item.LotInputResult
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.ItemLot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class Phase117PoliciesTest {

    private fun lot(id: Long) =
        ItemLot(id = id, quantity = 1.0, expiryDate = null, dDay = null, expiryState = ExpiryState.NONE)

    @Test
    fun lotActionKeysAreScopedByItemAndLot() {
        assertEquals("7:3", LotActionKeys.lot(7L, 3L))
        assertEquals("lot-open:3", LotActionKeys.open(3L))
        assertEquals("lot-edit:3", LotActionKeys.edit(3L))
        assertEquals("lot-discard:3", LotActionKeys.discard(3L))
        assertEquals("lot-add:7", LotActionKeys.add(7L))
    }

    @Test
    fun consumePlanRoundsRemainingAndRejectsTinyConsumption() {
        // 0.004만 먹은 입력: 반올림하면 남은 양이 그대로라 기록할 수 없다
        val tiny = ConsumeAmountPlan.plan(1.0, "0.996", "0.004")
        assertEquals(1.0, tiny.remaining, 0.0)
        assertFalse(tiny.isValid)
        val normal = ConsumeAmountPlan.plan(2.0, "1.234", "0.766")
        assertEquals(1.23, normal.remaining, 0.0)
        assertTrue(normal.isValid)
        // 남은 양을 해석할 수 없으면 기록하지 않음
        assertFalse(ConsumeAmountPlan.plan(2.0, "abc", "1").isValid)
    }

    @Test
    fun consumePlanAllEatenWhenRemainingRoundsToZero() {
        val plan = ConsumeAmountPlan.plan(1.0, "0.004", "0.996")
        assertEquals(0.0, plan.remaining, 0.0)
        assertTrue(plan.isValid)
        assertEquals(ConsumeAmountPlan.ALL_EATEN_MESSAGE, ConsumeAmountPlan.lotSuccessMessage(plan.remaining))
    }

    @Test
    fun lotSuccessMessageUsesRoundedValue() {
        assertEquals(0.0, ConsumeAmountPlan.roundedRemaining(0.003)!!, 0.0)
        assertEquals(0.0, ConsumeAmountPlan.roundedRemaining(-1.0)!!, 0.0)
        assertNull(ConsumeAmountPlan.roundedRemaining(null))
        assertEquals("묶음을 다 먹었어요.", ConsumeAmountPlan.lotSuccessMessage(ConsumeAmountPlan.roundedRemaining(0.004)))
        assertEquals("묶음을 다 먹었어요.", ConsumeAmountPlan.lotSuccessMessage(null))
        assertEquals("먹고 남은 양을 기록했습니다.", ConsumeAmountPlan.lotSuccessMessage(0.5))
    }

    @Test
    fun staleErrorsSyncOnLotQuantity422Only() {
        assertTrue(LotStaleErrors.shouldSync(404, null))
        assertTrue(LotStaleErrors.shouldSync(409, "LOT_NOT_ACTIVE"))
        assertTrue(LotStaleErrors.shouldSync(422, "INVALID_REMAINING_QUANTITY"))
        assertTrue(LotStaleErrors.shouldSync(422, "INVALID_OPEN_QUANTITY"))
        assertFalse(LotStaleErrors.shouldSync(422, "VALIDATION_ERROR"))
        assertFalse(LotStaleErrors.shouldSync(422, null))
        assertFalse(LotStaleErrors.shouldSync(500, null))
        assertTrue(LotStaleErrors.needsErrorCode(422))
        assertFalse(LotStaleErrors.needsErrorCode(404))
    }

    @Test
    fun targetLookupFindsLotByIdOrNullWhenGone() {
        val lots = listOf(lot(1L), lot(2L))
        assertSame(lots[1], LotTargetLookup.find(lots, 2L))
        assertNull(LotTargetLookup.find(lots, 3L))
        assertNull(LotTargetLookup.find(lots, null))
    }

    @Test
    fun rowA11yLabels() {
        assertEquals("묶음 작업 열기", LotRowA11y.clickLabel(false))
        assertEquals("묶음 작업 닫기", LotRowA11y.clickLabel(true))
        assertEquals("접힘", LotRowA11y.stateDescription(selected = false, busy = false))
        assertEquals("펼침, 처리 중", LotRowA11y.stateDescription(selected = true, busy = true))
    }

    @Test
    fun parseDateRejectsOutsideServerRange() {
        assertEquals(LocalDate.of(1900, 1, 1), ItemLots.parseDate("1900-01-01"))
        assertEquals(LocalDate.of(9999, 12, 31), ItemLots.parseDate("9999-12-31"))
        assertNull(ItemLots.parseDate("1899-12-31"))
        assertNull(ItemLots.parseDate("0001-01-01"))
        assertNull(ItemLots.parseDate("+10000-01-01"))
        assertEquals(ItemLots.DATE_RANGE_MESSAGE, ItemLots.dateErrorMessage("1899-12-31", "형식"))
        assertEquals("형식", ItemLots.dateErrorMessage("2026-13-01", "형식"))
    }

    @Test
    fun lotInputsShowRangeMessage() {
        val add = ItemLots.buildAddLotInput("1", "1800-01-01", "", "EXPIRY")
        assertEquals(LotInputResult.Invalid("1900-01-01~9999-12-31 사이 날짜를 입력해 주세요."), add)
        // Phase 155: `2026/01/01` 은 이제 받으므로 달력에 없는 날짜로 형식 오류를 본다
        val bad = ItemLots.buildAddLotInput("1", "2026-13-01", "", "EXPIRY")
        assertEquals(LotInputResult.Invalid("날짜를 YYYY-MM-DD 형식으로 입력해 주세요."), bad)
    }
}
