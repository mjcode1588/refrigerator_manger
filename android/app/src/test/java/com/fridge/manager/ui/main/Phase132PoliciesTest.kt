package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.ItemLot
import com.fridge.manager.ui.components.ItemEditFields
import com.fridge.manager.ui.components.buildItemUpdateRequest
import com.fridge.manager.ui.components.hasNoChanges
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 132: 수정 시트·상세 시트의 `유통기한 다른 병 추가`.
 * (테스트 이름은 ASCII)
 */
class Phase132PoliciesTest {
    private fun lot(id: Long, qty: Double, expiry: String?) =
        ItemLot(id = id, quantity = qty, expiryDate = expiry, dDay = null, expiryState = ExpiryState.SAFE)

    private fun item(
        lots: List<ItemLot>,
        quantity: Double = lots.sumOf { it.quantity },
        expiry: String? = lots.mapNotNull { it.expiryDate }.minOrNull(),
        status: String = "ACTIVE",
        updatedAt: String? = "2026-12-15T00:00:00Z",
    ) = FoodItem(
        id = 7,
        householdId = 1,
        locationId = 3,
        locationPath = "냉장실",
        name = "우유",
        category = "DAIRY",
        quantity = quantity,
        unit = "병",
        expiryDate = expiry,
        expiryType = "USE_BY",
        dDay = null,
        expiryState = ExpiryState.SAFE,
        status = status,
        memo = null,
        lots = lots,
        updatedAt = updatedAt,
    )

    @Test
    fun entry_visible_and_enabled_for_active_item() {
        val state = AddLotEntryPolicy.state(status = "ACTIVE", lotCount = 1)
        assertTrue(state.visible)
        assertTrue(state.enabled)
        assertNull(state.hint)
    }

    @Test
    fun entry_hidden_for_non_active_or_without_callbacks() {
        assertFalse(AddLotEntryPolicy.state(status = "CONSUMED", lotCount = 1).visible)
        assertFalse(AddLotEntryPolicy.state(status = "DISCARDED", lotCount = 1).visible)
        assertFalse(AddLotEntryPolicy.state(status = "ACTIVE", lotCount = 1, hasCallbacks = false).visible)
    }

    @Test
    fun entry_disabled_with_hint_at_server_cap_of_50() {
        val below = AddLotEntryPolicy.state(status = "ACTIVE", lotCount = 49)
        assertTrue(below.enabled)
        // 등록 때 묶음 수 상한(20)이 아니라 서버 보관 중 묶음 상한(50)으로 막는다
        assertTrue(AddLotEntryPolicy.state(status = "ACTIVE", lotCount = 20).enabled)
        val atCap = AddLotEntryPolicy.state(status = "ACTIVE", lotCount = 50)
        assertTrue(atCap.visible)
        assertFalse(atCap.enabled)
        assertEquals("묶음은 최대 50개까지예요", atCap.hint)
    }

    @Test
    fun entry_disabled_while_add_in_flight() {
        val state = AddLotEntryPolicy.state(status = "ACTIVE", lotCount = 1, saving = true)
        assertTrue(state.visible)
        assertFalse(state.enabled)
        assertNull(state.hint)
    }

    @Test
    fun rebase_waits_until_item_refreshed() {
        val before = item(listOf(lot(1, 1.0, "2026-12-20")))
        val snapshot = LotAddRebase.Snapshot.of(before)
        assertFalse(LotAddRebase.itemRefreshed(snapshot, before))
        val after = item(
            listOf(lot(1, 1.0, "2026-12-20"), lot(2, 2.0, "2026-12-18")),
            updatedAt = "2026-12-15T00:01:00Z",
        )
        assertTrue(LotAddRebase.itemRefreshed(snapshot, after))
    }

    @Test
    fun rebased_sheet_does_not_overwrite_new_quantity_or_expiry() {
        val before = item(listOf(lot(1, 1.0, "2026-12-20")))
        val opened = ItemEditFields.fromItem(before)
        // 사용자가 이름만 바꾼 상태에서 묶음을 추가함
        val after = item(listOf(lot(1, 1.0, "2026-12-20"), lot(2, 2.0, "2026-12-18")))
        val rebased = LotAddRebase.rebaseInitial(opened, after)
        assertEquals(3.0, rebased.quantity!!, 0.0)
        assertEquals("2026-12-18", rebased.expiryDate)
        assertEquals(opened.name, rebased.name)

        // 입력칸도 새 값으로 다시 채워지고, 잠기지 않은(묶음 0·1개) 경우에도 바뀌지 않았으니 보내지 않는다
        val edited = rebased.copy(
            name = "저지방 우유",
            quantity = LotAddRebase.quantityText(after).toDouble(),
            expiryDate = LotAddRebase.expiryText(after),
        )
        val unlocked = buildItemUpdateRequest(rebased, edited, lotLocked = false)
        assertNull(unlocked.quantity)
        assertNull(unlocked.expiryDate)
        assertFalse(unlocked.clearExpiryDate)
        assertEquals("저지방 우유", unlocked.name)
    }

    @Test
    fun stale_form_values_not_sent_while_pending_or_lot_locked() {
        val before = item(listOf(lot(1, 1.0, "2026-12-20")))
        val opened = ItemEditFields.fromItem(before)
        // 결과를 기다리는 중(아직 옛 품목): 옛 입력칸 값(사용자가 바꾼 1.5병)이 새 합계를 덮어쓰지 않는다
        val staleEdit = opened.copy(quantity = 1.5, expiryDate = "2026-12-25")
        val locked = LotAddRebase.lockQuantityExpiry(lotLocked = false, pending = true)
        assertTrue(locked)
        val request = buildItemUpdateRequest(opened, staleEdit, lotLocked = locked)
        assertNull(request.quantity)
        assertNull(request.expiryDate)
        assertFalse(request.clearExpiryDate)
        assertTrue(request.hasNoChanges())
        // 묶음 2개 이상이면 기다림이 끝나도 잠김
        assertTrue(LotAddRebase.lockQuantityExpiry(lotLocked = true, pending = false))
        assertFalse(LotAddRebase.lockQuantityExpiry(lotLocked = false, pending = false))
    }

    @Test
    fun edit_sheet_hint_texts() {
        val multi = item(listOf(lot(1, 1.0, "2026-12-20"), lot(2, 2.0, "2026-12-18")))
        assertEquals("합계 3병 · 대표 기한 ~12/18", EditSheetLotHint.summary(multi))
        assertTrue(EditSheetLotHint.locked(2).contains("묶음별로 관리"))
        val noExpiry = item(listOf(lot(1, 1.5, null)), expiry = null)
        assertEquals("합계 1.5병", EditSheetLotHint.summary(noExpiry))
    }
}
