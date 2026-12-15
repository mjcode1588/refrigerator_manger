package com.fridge.manager.ui.main

import com.fridge.manager.core.di.AppModule
import com.fridge.manager.core.network.UpdateShoppingItemRequest
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** Phase 92: 검색어 공백, 마지막 수량 줄이기 확인, 수정 저장 결과, 장보기 바뀐 필드만 전송·표시, 장소 선택 유지, 날짜 해석 실패. */
class Phase92PoliciesTest {

    // ── 검색 ──

    @Test
    fun `검색어 앞뒤 공백은 무시한다`() {
        assertTrue(InventorySearch.matches("  우유 ", "서울우유", null))
        assertTrue(InventorySearch.matches(" 반찬", "두부", "반찬용"))
        assertTrue(InventorySearch.matches("   ", "아무거나", null))
        assertFalse(InventorySearch.matches(" 계란 ", "우유", "메모"))
    }

    // ── 수량 −/+ ──

    @Test
    fun `수량 1에서 빼면 확인 창, 그 밖은 바로 조정`() {
        assertEquals(QuantityStepDecision.CONFIRM_CONSUME_ALL, QuantityStepDecision.decide(1.0, -1.0))
        assertEquals(QuantityStepDecision.CONFIRM_CONSUME_ALL, QuantityStepDecision.decide(0.5, -1.0))
        assertEquals(QuantityStepDecision.ADJUST, QuantityStepDecision.decide(2.0, -1.0))
        assertEquals(QuantityStepDecision.ADJUST, QuantityStepDecision.decide(1.0, 1.0))
        assertTrue(QuantityStepDecision.confirmMessage("우유").contains("'우유'"))
    }

    // ── 품목 수정 저장 ──

    @Test
    fun `수정 저장은 성공했을 때만 시트를 닫고 실패하면 문구를 남긴다`() {
        assertEquals(ItemEditSaveOutcome(closeSheet = true, errorText = null), ItemEditSaveOutcome.of(null))
        val failed = ItemEditSaveOutcome.of("품목 수정에 실패했습니다.")
        assertFalse(failed.closeSheet)
        assertEquals("품목 수정에 실패했습니다.", failed.errorText)
    }

    // ── 장보기 수정 범위 ──

    private val base = ShoppingEditFields(name = "우유", category = "DAIRY", quantity = 1.0, unit = "개", memo = "1+1")

    @Test
    fun `바꾼 필드만 보낸다`() {
        val req = ShoppingItemUpdate.build(base, base.copy(quantity = 2.0), latest = base)
        assertEquals(UpdateShoppingItemRequest(quantity = 2.0), req)
    }

    @Test
    fun `손대지 않은 필드는 다른 가족이 바꾼 값을 되돌리지 않는다`() {
        // 시트를 연 뒤 다른 가족이 메모를 바꿈 — 나는 이름만 바꿈
        val latest = base.copy(memo = "2개 사기")
        val req = ShoppingItemUpdate.build(base, base.copy(name = "저지방 우유"), latest = latest)
        assertEquals(UpdateShoppingItemRequest(name = "저지방 우유"), req)
    }

    @Test
    fun `메모는 사용자가 지웠을 때만 clear_memo`() {
        val cleared = ShoppingItemUpdate.build(base, base.copy(memo = "  "), latest = base)
        assertTrue(cleared.clearMemo)
        assertNull(cleared.memo)
        // 처음부터 메모가 없었으면 지우기 요청을 보내지 않는다
        val noMemo = base.copy(memo = "")
        val untouched = ShoppingItemUpdate.build(noMemo, noMemo.copy(unit = "팩"), latest = noMemo)
        assertFalse(untouched.clearMemo)
        assertEquals("팩", untouched.unit)
    }

    @Test
    fun `최신 값과 같거나 공백만 다른 값은 보내지 않는다`() {
        val latest = base.copy(quantity = 3.0)
        val req = ShoppingItemUpdate.build(base, base.copy(name = " 우유 ", category = "dairy", quantity = 3.0), latest = latest)
        assertTrue(ShoppingItemUpdate.hasNoChanges(req))
    }

    @Test
    fun `바뀐 필드만 JSON 에 실린다`() {
        val json = AppModule.provideJson()
        val body = json.encodeToString(ShoppingItemUpdate.build(base, base.copy(unit = "팩"), latest = null))
        assertEquals("""{"unit":"팩"}""", body)
    }

    // ── 장보기 표시 ──

    @Test
    fun `구매 시각은 오늘이면 시각만, 아니면 날짜도 보여 준다`() {
        val now = Instant.parse("2026-12-15T03:00:00Z") // KST 12:00
        assertEquals("10:30", ShoppingPurchasedTime.format("2026-12-15T01:30:00Z", now))
        // UTC 로는 같은 날이지만 KST 로는 전날
        assertEquals("12/14 23:10", ShoppingPurchasedTime.format("2026-12-14T14:10:00Z", now))
        assertNull(ShoppingPurchasedTime.format("잘못된 값", now))
        assertNull(ShoppingPurchasedTime.format(null, now))
    }

    @Test
    fun `큰 수량도 지수 표기 없이 보여 준다`() {
        assertEquals("99999999.99 개", ShoppingQuantityText.format(99_999_999.99, "개"))
        assertEquals("1.5 팩", ShoppingQuantityText.format(1.5, "팩"))
        assertEquals("2 개", ShoppingQuantityText.format(2.0, "개"))
    }

    @Test
    fun `옮기기 시트 장소 선택은 남아 있으면 유지한다`() {
        assertEquals(3L, MoveLocationSelection.resolve(3L, listOf(1L, 2L, 3L)))
        assertEquals(1L, MoveLocationSelection.resolve(9L, listOf(1L, 2L)))
        assertEquals(1L, MoveLocationSelection.resolve(null, listOf(1L, 2L)))
        assertNull(MoveLocationSelection.resolve(3L, emptyList()))
    }

    @Test
    fun `복원 직후 목록이 비어 있으면 시트를 닫지 않는다`() {
        assertFalse(SheetTargetPresence.shouldClose(targetId = 5, seenInList = false, foundNow = false))
        assertTrue(SheetTargetPresence.shouldClose(targetId = 5, seenInList = true, foundNow = false))
        assertFalse(SheetTargetPresence.shouldClose(targetId = 5, seenInList = true, foundNow = true))
        assertFalse(SheetTargetPresence.shouldClose(targetId = null, seenInList = true, foundNow = false))
    }

    // ── 날짜 해석 ──

    @Test
    fun `서버 날짜 형식이 어긋나면 기한 없음으로 본다`() {
        val useCase = CalculateDDayUseCase()
        val today = LocalDate.of(2026, 12, 15)
        assertEquals(null to ExpiryState.NONE, useCase("2026/12/20", today = today))
        assertEquals(null to ExpiryState.NONE, useCase("2026-12-20T00:00:00Z", today = today))
        assertEquals(5 to ExpiryState.SAFE, useCase(" 2026-12-20 ", today = today))
    }
}
