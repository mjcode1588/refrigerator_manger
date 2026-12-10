package com.fridge.manager.domain.item

import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.ItemLot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Phase 36: 품목 묶음(로트) 순수 로직 (`06-item-lots.md`). */
class ItemLotsTest {
    private val today = LocalDate.of(2026, 12, 10)

    private fun lot(
        id: Long,
        qty: Double = 1.0,
        expiry: String? = null,
        opened: String? = null,
        memo: String? = null,
    ) = ItemLot(
        id = id,
        quantity = qty,
        expiryDate = expiry,
        dDay = null,
        expiryState = ExpiryState.NONE,
        openedAt = opened,
        memo = memo,
    )

    private fun item(lots: List<ItemLot>) = FoodItem(
        id = 17, householdId = 1, locationId = 3, locationPath = "냉장고 > 위칸",
        name = "김", category = "ETC", quantity = lots.sumOf { it.quantity }, unit = "봉",
        expiryDate = lots.mapNotNull { it.expiryDate }.minOrNull(), expiryType = "BEST_BEFORE",
        dDay = null, expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null, lots = lots,
    )

    // ---- FIFO ----

    @Test
    fun `FIFO - 개봉 먼저, 그다음 기한 빠른 순, 기한 없음은 뒤, 같으면 id 순`() {
        val lots = listOf(
            lot(1, expiry = "2026-12-31"),
            lot(2, expiry = null),
            lot(3, expiry = "2026-12-20"),
            lot(4, expiry = "2026-12-25", opened = "2026-12-10"),
            lot(5, expiry = "2026-12-20"),
            lot(6, expiry = null, opened = "2026-12-09"),
        )
        assertEquals(listOf(4L, 6L, 3L, 5L, 1L, 2L), ItemLots.sortedFifo(lots).map { it.id })
    }

    @Test
    fun `개봉 묶음끼리도 기한 순으로 정렬`() {
        val lots = listOf(
            lot(1, expiry = "2026-12-20", opened = "2026-12-01"),
            lot(2, expiry = "2026-12-13", opened = "2026-12-10"),
        )
        assertEquals(listOf(2L, 1L), ItemLots.sortedFifo(lots).map { it.id })
    }

    // ---- 카드 배지 ----

    @Test
    fun `묶음 2개 이상이면 묶음 N 배지, 개봉 묶음이 있으면 개봉 배지`() {
        val multi = ItemLots.badges(item(listOf(lot(1, expiry = "2026-12-20"), lot(2, opened = "2026-12-10"))))
        assertEquals("묶음 2", multi.lotCountLabel)
        assertTrue(multi.showOpened)

        val single = ItemLots.badges(item(listOf(lot(1, expiry = "2026-12-20"))))
        assertNull(single.lotCountLabel)
        assertFalse(single.showOpened)

        val none = ItemLots.badges(item(emptyList()))
        assertNull(none.lotCountLabel)
        assertFalse(none.showOpened)
    }

    @Test
    fun `묶음 2개 이상이면 품목 단위 수량 기한 수정 불가`() {
        assertTrue(ItemLots.allowsItemLevelQuantityExpiryEdit(0))
        assertTrue(ItemLots.allowsItemLevelQuantityExpiryEdit(1))
        assertFalse(ItemLots.allowsItemLevelQuantityExpiryEdit(2))
    }

    // ---- 표시 문구 ----

    @Test
    fun `묶음 기한 라벨`() {
        assertEquals("~12/13 · D-3", ItemLots.expiryLabel("2026-12-13", 3))
        assertEquals("~12/10 · D-Day", ItemLots.expiryLabel("2026-12-10", 0))
        assertEquals("~12/8 · D+2", ItemLots.expiryLabel("2026-12-08", -2))
        assertEquals("기한 없음", ItemLots.expiryLabel(null, null))
        assertEquals("개봉 12/10", ItemLots.openedLabel("2026-12-10"))
        assertNull(ItemLots.openedLabel(null))
    }

    @Test
    fun `합계 요약과 개봉 다이얼로그 부제`() {
        assertEquals("합계 3봉 · 묶음 2개", ItemLots.totalSummary(3.0, "봉", 2))
        assertEquals("합계 2.5개 · 묶음 3개", ItemLots.totalSummary(2.5, " ", 3))
        assertEquals("1봉 · ~12/20 묶음에서", ItemLots.lotSourceLabel(lot(1, 1.0, "2026-12-20"), "봉"))
        assertEquals("0.5봉 묶음에서", ItemLots.lotSourceLabel(lot(1, 0.5), "봉"))
    }

    // ---- 개봉 ----

    @Test
    fun `개봉 수량 기본값은 min(1, 묶음 수량)`() {
        assertEquals(1.0, ItemLots.defaultOpenQuantity(3.0), 0.0)
        assertEquals(1.0, ItemLots.defaultOpenQuantity(1.0), 0.0)
        assertEquals(0.5, ItemLots.defaultOpenQuantity(0.5), 0.0)
    }

    @Test
    fun `개봉 수량 스테퍼는 기본값과 묶음 수량 사이로 제한`() {
        assertEquals(2.0, ItemLots.stepOpenQuantity(1.0, 1.0, 2.5), 0.0)
        assertEquals(2.5, ItemLots.stepOpenQuantity(2.0, 1.0, 2.5), 0.0)
        assertEquals(1.5, ItemLots.stepOpenQuantity(2.5, -1.0, 2.5), 0.0)
        assertEquals(1.0, ItemLots.stepOpenQuantity(1.0, -1.0, 2.5), 0.0)
        assertEquals(0.5, ItemLots.stepOpenQuantity(0.5, 1.0, 0.5), 0.0)
    }

    @Test
    fun `개봉 후 기한 - 원래 기한 유지는 보내지 않음, N일과 날짜 선택은 날짜로`() {
        val target = lot(41, 1.0, "2026-12-20")
        val keep = ItemLots.buildOpenInput(target, 1.0, OpenExpiryChoice.KeepOriginal, "BEST_BEFORE", today)
        assertEquals(LotInputResult.Ok(OpenLotInput(1.0, null)), keep)

        val days = ItemLots.buildOpenInput(target, 1.0, OpenExpiryChoice.DaysFromToday(3), "BEST_BEFORE", today)
        assertEquals(LotInputResult.Ok(OpenLotInput(1.0, "2026-12-13")), days)

        val date = ItemLots.buildOpenInput(target, 0.5, OpenExpiryChoice.Date(" 2026-12-15 "), "USE_BY", today)
        assertEquals(LotInputResult.Ok(OpenLotInput(0.5, "2026-12-15")), date)
    }

    @Test
    fun `기한 없는 품목은 개봉 후 기한을 보내지 않음`() {
        val result = ItemLots.buildOpenInput(lot(1, 2.0), 1.0, OpenExpiryChoice.DaysFromToday(3), "NONE", today)
        assertEquals(LotInputResult.Ok(OpenLotInput(1.0, null)), result)
    }

    @Test
    fun `개봉 입력 오류`() {
        val target = lot(1, 1.0, "2026-12-20")
        assertTrue(ItemLots.buildOpenInput(target, 1.5, OpenExpiryChoice.KeepOriginal, "USE_BY", today) is LotInputResult.Invalid)
        assertTrue(ItemLots.buildOpenInput(target, 0.0, OpenExpiryChoice.KeepOriginal, "USE_BY", today) is LotInputResult.Invalid)
        assertTrue(ItemLots.buildOpenInput(target, 1.0, OpenExpiryChoice.Date("12/20"), "USE_BY", today) is LotInputResult.Invalid)
        assertTrue(ItemLots.buildOpenInput(target, 1.0, OpenExpiryChoice.DaysFromToday(-1), "USE_BY", today) is LotInputResult.Invalid)
    }

    // ---- 등록 탭 묶음 행 ----

    @Test
    fun `행이 1개면 기존 단일 요청`() {
        val plan = ItemLots.buildCreateLots(listOf(LotDraftRow(2.0, "2026-12-20")), "BEST_BEFORE")
        assertEquals(CreateLotsPlan.Single(LotInput(2.0, "2026-12-20")), plan)
    }

    @Test
    fun `행이 2개 이상이면 lots 로 전송`() {
        val plan = ItemLots.buildCreateLots(
            listOf(LotDraftRow(2.0, "2026-12-20"), LotDraftRow(1.0, " 2026-12-31 "), LotDraftRow(1.0, "")),
            "BEST_BEFORE",
        )
        plan as CreateLotsPlan.Multiple
        assertEquals(
            listOf(LotInput(2.0, "2026-12-20"), LotInput(1.0, "2026-12-31"), LotInput(1.0, null)),
            plan.lots,
        )
        assertEquals(4.0, plan.totalQuantity, 0.0)
    }

    @Test
    fun `기한 없음이면 첫 행만 쓰고 날짜는 비운다`() {
        val plan = ItemLots.buildCreateLots(
            listOf(LotDraftRow(2.0, "2026-12-20"), LotDraftRow(1.0, "2026-12-31")),
            "NONE",
        )
        assertEquals(CreateLotsPlan.Single(LotInput(2.0, null)), plan)
    }

    @Test
    fun `등록 묶음 행 검증 오류`() {
        val badQty = ItemLots.buildCreateLots(listOf(LotDraftRow(1.0, ""), LotDraftRow(0.0, "")), "USE_BY")
        assertEquals(CreateLotsPlan.Invalid("2번째 묶음의 수량은 0보다 커야 해요."), badQty)
        val badDate = ItemLots.buildCreateLots(listOf(LotDraftRow(1.0, "2026-13-01")), "USE_BY")
        assertTrue(badDate is CreateLotsPlan.Invalid)
        val tooMany = ItemLots.buildCreateLots(List(21) { LotDraftRow(1.0, "") }, "USE_BY")
        assertTrue(tooMany is CreateLotsPlan.Invalid)
    }

    // ---- 묶음 추가·수정 ----

    @Test
    fun `묶음 추가 입력`() {
        assertEquals(
            LotInputResult.Ok(LotInput(1.0, "2026-12-31", "마트 행사분")),
            ItemLots.buildAddLotInput("1", "2026-12-31", " 마트 행사분 ", "BEST_BEFORE"),
        )
        assertEquals(
            LotInputResult.Ok(LotInput(2.0, null, null)),
            ItemLots.buildAddLotInput("2", "2026-12-31", "", "NONE"),
        )
        assertTrue(ItemLots.buildAddLotInput("0", "", "", "USE_BY") is LotInputResult.Invalid)
        assertTrue(ItemLots.buildAddLotInput("1", "내일", "", "USE_BY") is LotInputResult.Invalid)
        assertTrue(ItemLots.buildAddLotInput("1", "", "가".repeat(201), "USE_BY") is LotInputResult.Invalid)
    }

    @Test
    fun `묶음 수정은 바뀐 필드만, 비운 칸은 clear 로`() {
        val original = lot(41, 0.5, "2026-12-13", opened = "2026-12-10", memo = "반 남음")
        val unchanged = ItemLots.buildLotUpdate(original, "0.5", "2026-12-13", "2026-12-10", "반 남음", "USE_BY", today)
        assertTrue((unchanged as LotInputResult.Ok).value.isEmpty)

        val changed = ItemLots.buildLotUpdate(original, "0.25", "2026-12-14", "", "", "USE_BY", today)
        assertEquals(
            LotInputResult.Ok(
                LotUpdateInput(
                    quantity = 0.25,
                    expiryDate = "2026-12-14",
                    clearOpenedAt = true,
                    clearMemo = true,
                ),
            ),
            changed,
        )

        val clearedExpiry = ItemLots.buildLotUpdate(original, "0.5", "", "2026-12-10", "반 남음", "USE_BY", today)
        assertEquals(LotInputResult.Ok(LotUpdateInput(clearExpiryDate = true)), clearedExpiry)
    }

    @Test
    fun `묶음 수정 검증 - 미래 개봉일, 잘못된 수량`() {
        val original = lot(1, 1.0, "2026-12-20")
        assertTrue(ItemLots.buildLotUpdate(original, "1", "2026-12-20", "2026-12-11", "", "USE_BY", today) is LotInputResult.Invalid)
        assertTrue(ItemLots.buildLotUpdate(original, "-1", "2026-12-20", "", "", "USE_BY", today) is LotInputResult.Invalid)
        assertTrue(ItemLots.buildLotUpdate(original, "abc", "2026-12-20", "", "", "USE_BY", today) is LotInputResult.Invalid)
    }

    // ---- 알림 ----

    @Test
    fun `가장 빠른 기한 묶음 수량 - 묶음 2개 이상일 때만`() {
        val lots = listOf(lot(1, 1.0, "2026-12-11"), lot(2, 0.5, "2026-12-11"), lot(3, 2.0, "2026-12-31"))
        assertEquals(1.5, ItemLots.earliestLotQuantity(lots, "2026-12-11", { it.quantity }, { it.expiryDate })!!, 0.0)
        assertNull(ItemLots.earliestLotQuantity(lots.take(1), "2026-12-11", { it.quantity }, { it.expiryDate }))
        assertNull(ItemLots.earliestLotQuantity(lots, null, { it.quantity }, { it.expiryDate }))
    }

    @Test
    fun `주격 조사와 기한 문구`() {
        assertEquals("이", ItemLots.subjectParticle("김 1봉"))
        assertEquals("가", ItemLots.subjectParticle("우유 2개"))
        assertEquals("가", ItemLots.subjectParticle("우유"))
        assertEquals("이", ItemLots.subjectParticle("김"))
        assertEquals("이", ItemLots.subjectParticle("쿠키 3"))
        assertEquals("가", ItemLots.subjectParticle("쿠키 2"))
        assertEquals("김 1봉이 내일까지예요", ItemLots.expiryPhrase("김 1봉", 1))
        assertEquals("김 1봉이 오늘까지예요", ItemLots.expiryPhrase("김 1봉", 0))
        assertEquals("우유 2개가 3일 남았어요", ItemLots.expiryPhrase("우유 2개", 3))
        assertEquals("김 1봉의 기한이 2일 지났어요", ItemLots.expiryPhrase("김 1봉", -2))
    }
}
