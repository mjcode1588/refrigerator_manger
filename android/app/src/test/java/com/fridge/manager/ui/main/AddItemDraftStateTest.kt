package com.fridge.manager.ui.main

import com.fridge.manager.core.media.CompressedItemPhotos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.fridge.manager.domain.item.CreateLotsPlan
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.item.LotDraftRow
import com.fridge.manager.domain.item.LotInput
import com.fridge.manager.domain.item.LotInputResult
import com.fridge.manager.domain.item.SameItemMatcher
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.item.ResolvedItemImport
import org.junit.Test
import java.time.LocalDate

class AddItemDraftStateTest {
    private val today = LocalDate.of(2026, 12, 9)
    private fun newDraft() = AddItemDraftState(today = { today })

    @Test
    fun `fresh draft has defaults and no content`() {
        val draft = newDraft()
        assertFalse(draft.hasContent)
        assertNull(draft.defaultLocationId)
        assertEquals("2026-12-16", draft.expiryDate)
        assertEquals(1.0, draft.quantity, 0.0)
        assertEquals("개", draft.unit)
        assertEquals("USE_BY", draft.expiryType)
    }

    @Test
    fun `any edited field counts as content`() {
        assertTrue(newDraft().apply { name = "우유" }.hasContent)
        assertTrue(newDraft().apply { memo = "반 남음" }.hasContent)
        assertTrue(newDraft().apply { quantity = 2.0 }.hasContent)
        assertTrue(newDraft().apply { unit = "팩" }.hasContent)
        assertTrue(newDraft().apply { expiryType = "NONE" }.hasContent)
        assertTrue(newDraft().apply { expiryDate = "2027-01-01" }.hasContent)
        assertTrue(newDraft().apply { locationId = 3L }.hasContent)
        assertTrue(newDraft().apply { category = "DAIRY" }.hasContent)
        assertTrue(
            newDraft().apply { photos = CompressedItemPhotos(byteArrayOf(1), byteArrayOf(2)) }.hasContent,
        )
        assertFalse(newDraft().apply { name = "   " }.hasContent)
        // 넘겨받은 기본 보관 장소는 사용자 입력이 아니다
        assertFalse(newDraft().apply { defaultLocationId = 5L }.hasContent)
    }

    @Test
    fun `location falls back only when missing or no longer valid`() {
        val draft = newDraft()
        assertEquals(10L, draft.resolveLocationId(listOf(10L, 20L), fallback = 10L))
        draft.locationId = 20L
        assertEquals(20L, draft.resolveLocationId(listOf(10L, 20L), fallback = 10L))
        // 목록 갱신 후에도 같은 장소가 있으면 유지
        assertEquals(20L, draft.resolveLocationId(listOf(20L, 30L), fallback = 30L))
        // 삭제된 장소면 기본값으로 대체 (초안 값 자체는 건드리지 않음)
        assertEquals(30L, draft.resolveLocationId(listOf(30L), fallback = 30L))
        assertEquals(20L, draft.locationId)
    }

    @Test
    fun `category survives a refreshed list and falls back when removed`() {
        val draft = newDraft()
        assertEquals("VEG", draft.resolveCategory(listOf("VEG", "DAIRY")))
        draft.category = "DAIRY"
        assertEquals("DAIRY", draft.resolveCategory(listOf("VEG", "DAIRY")))
        assertEquals("DAIRY", draft.resolveCategory(listOf("MEAT", "DAIRY", "VEG")))
        assertEquals("VEG", draft.resolveCategory(listOf("VEG")))
        assertEquals("ETC", draft.resolveCategory(emptyList()))
    }

    @Test
    fun `clearFields resets inputs but keeps the default location`() {
        val draft = newDraft().apply {
            defaultLocationId = 7L
            name = "우유"
            locationId = 20L
            category = "DAIRY"
            quantity = 3.0
            unit = "팩"
            expiryType = "NONE"
            expiryDate = "2027-01-01"
            memo = "메모"
            scanModeName = "RECEIPT"
            photos = CompressedItemPhotos(byteArrayOf(1), byteArrayOf(2))
            isSubmitting = true
            submitError = "실패"
        }
        draft.clearFields()
        assertEquals(7L, draft.defaultLocationId)
        assertFalse(draft.hasContent)
        assertEquals("", draft.name)
        assertNull(draft.locationId)
        assertNull(draft.category)
        assertNull(draft.scanModeName)
        assertNull(draft.photos)
        assertFalse(draft.isSubmitting)
        assertNull(draft.submitError)
        assertEquals("2026-12-16", draft.expiryDate)
    }

    @Test
    fun `reset clears inputs and the default location`() {
        val draft = newDraft().apply {
            defaultLocationId = 7L
            name = "우유"
        }
        draft.reset()
        assertNull(draft.defaultLocationId)
        assertFalse(draft.hasContent)
    }

    // ---- Phase 36: 등록 탭 묶음 행 ----

    @Test
    fun `묶음 행 추가 수정 삭제와 lots 전송 행 목록`() {
        val draft = newDraft().apply {
            quantity = 2.0
            expiryDate = "2026-12-20"
        }
        assertEquals(1, draft.lotRows.size)

        draft.addLotRow()
        assertTrue(draft.hasContent)
        assertEquals(LotDraftRow(1.0, "2026-12-20"), draft.extraLots.single())

        draft.updateExtraLot(0, LotDraftRow(1.0, "2026-12-31"))
        assertEquals(
            listOf(LotDraftRow(2.0, "2026-12-20"), LotDraftRow(1.0, "2026-12-31")),
            draft.lotRows,
        )
        val plan = ItemLots.buildCreateLots(draft.lotRows, draft.expiryType)
        assertTrue(plan is CreateLotsPlan.Multiple)

        draft.removeExtraLot(0)
        assertTrue(draft.extraLots.isEmpty())
        draft.updateExtraLot(5, LotDraftRow(1.0, "")) // 범위 밖은 무시
        draft.removeExtraLot(5)
        assertTrue(draft.extraLots.isEmpty())
    }

    @Test
    fun `묶음 행은 최대 20개, 초기화하면 비운다`() {
        val draft = newDraft()
        repeat(30) { draft.addLotRow() }
        assertEquals(ItemLots.MAX_LOTS, draft.lotRows.size)
        assertFalse(draft.canAddLotRow)

        draft.clearFields()
        assertTrue(draft.extraLots.isEmpty())
        assertFalse(draft.hasContent)
    }

    // ---- Phase 38: 단위 직접 수정 여부 (같은 품목 찾기) ----

    @Test
    fun `단위를 바꾸지 않으면 찾기용 단위는 null`() {
        val draft = newDraft()
        assertFalse(draft.unitEdited)
        assertNull(draft.unitForMatching)
        // 기본값과 같은 값을 다시 고른 것은 바꾼 것이 아니다
        draft.updateUnit("개")
        assertFalse(draft.unitEdited)
        assertNull(draft.unitForMatching)
    }

    @Test
    fun `단위를 직접 바꾸면 찾기용 단위가 그 값`() {
        val draft = newDraft()
        draft.updateUnit("봉")
        assertTrue(draft.unitEdited)
        assertEquals("봉", draft.unitForMatching)
        // 다시 기본값으로 돌려도 직접 고른 단위로 본다
        draft.updateUnit("개")
        assertEquals("개", draft.unitForMatching)
    }

    @Test
    fun `clearFields 와 reset 은 단위 수정 여부도 되돌린다`() {
        val draft = newDraft()
        draft.updateUnit("봉")
        draft.clearFields()
        assertFalse(draft.unitEdited)
        assertEquals("개", draft.unit)

        draft.updateUnit("팩")
        draft.reset()
        assertFalse(draft.unitEdited)
        assertNull(draft.unitForMatching)
    }

    @Test
    fun `등록 성공 후 입력이 비면 단위 수정 여부도 꺼진다`() {
        val draft = newDraft()
        draft.updateUnit("봉")
        draft.onSubmitSucceeded()
        assertFalse(draft.unitEdited)
    }

    @Test
    fun `AI 가져오기는 단위가 있으면 지정된 것으로, 없으면 기본값 그대로 본다`() {
        fun import(unit: String?) = ResolvedItemImport(
            name = "김",
            categoryCode = null,
            locationId = null,
            quantity = 1.0,
            unit = unit,
            expiryType = "USE_BY",
            expiryDate = null,
            memo = null,
        )
        val draft = newDraft()
        draft.loadImports(listOf(import("봉"), import(null)))
        assertEquals("봉", draft.unitForMatching)
        draft.advanceImportQueue()
        assertFalse(draft.unitEdited)
        assertNull(draft.unitForMatching)
    }

    // ---- Phase 38: 합치기 중간 실패 후 이미 추가된 행 지우기 ----

    private fun threeRowDraft() = newDraft().apply {
        quantity = 2.0
        expiryDate = "2026-12-20"
        addLotRow()
        addLotRow()
        updateExtraLot(0, LotDraftRow(1.0, "2026-12-25"))
        updateExtraLot(1, LotDraftRow(3.0, "2026-12-31"))
    }

    @Test
    fun `앞쪽 1개가 추가된 뒤 실패하면 남은 2개 행만 남는다`() {
        val draft = threeRowDraft()
        draft.dropLeadingLotRows(1)
        assertEquals(
            listOf(LotDraftRow(1.0, "2026-12-25"), LotDraftRow(3.0, "2026-12-31")),
            draft.lotRows,
        )
        assertEquals(1.0, draft.quantity, 0.0)
        assertEquals("2026-12-25", draft.expiryDate)
        assertEquals(listOf(LotDraftRow(3.0, "2026-12-31")), draft.extraLots)
    }

    @Test
    fun `앞쪽 2개가 추가된 뒤 실패하면 마지막 행이 단일 입력이 된다`() {
        val draft = threeRowDraft()
        draft.dropLeadingLotRows(2)
        assertEquals(listOf(LotDraftRow(3.0, "2026-12-31")), draft.lotRows)
        assertTrue(draft.extraLots.isEmpty())
    }

    @Test
    fun `추가된 것이 없으면 행을 그대로 둔다 - 단일 입력 첫 요청 실패 포함`() {
        val multi = threeRowDraft()
        val before = multi.lotRows
        multi.dropLeadingLotRows(0)
        assertEquals(before, multi.lotRows)

        val single = newDraft().apply {
            quantity = 4.0
            expiryDate = "2026-12-22"
        }
        single.dropLeadingLotRows(0)
        assertEquals(listOf(LotDraftRow(4.0, "2026-12-22")), single.lotRows)
    }

    @Test
    fun `행 수 이상을 지우라고 하면 바꾸지 않는다`() {
        val draft = threeRowDraft()
        val before = draft.lotRows
        draft.dropLeadingLotRows(3)
        assertEquals(before, draft.lotRows)
    }

    @Test
    fun `남은 행으로 다시 만든 합치기 요청에는 이미 추가된 묶음이 없다`() {
        val draft = threeRowDraft()
        draft.dropLeadingLotRows(1)
        val target = FoodItem(
            id = 7, householdId = 1, locationId = 3, locationPath = "냉장고", name = "김", category = "ETC",
            quantity = 2.0, unit = "봉", expiryDate = null, expiryType = "BEST_BEFORE", dDay = null,
            expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null,
        )
        val result = SameItemMatcher.buildMergeLots(draft.lotRows, draft.expiryType, target) as LotInputResult.Ok
        assertEquals(listOf(LotInput(1.0, "2026-12-25"), LotInput(3.0, "2026-12-31")), result.value)
    }
}
