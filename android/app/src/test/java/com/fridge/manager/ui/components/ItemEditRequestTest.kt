package com.fridge.manager.ui.components

import com.fridge.manager.core.network.UpdateItemRequest
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 79: 수정 시트는 바뀐 필드만 보낸다. */
class ItemEditRequestTest {
    private val item = FoodItem(
        id = 7, householdId = 1, locationId = 3, locationPath = "냉장고", name = "우유", category = "DAIRY",
        quantity = 2.0, unit = "팩", expiryDate = "2026-12-20", expiryType = "USE_BY", dDay = 5,
        expiryState = ExpiryState.SAFE, status = "ACTIVE", memo = "반 남음",
    )
    private val initial = ItemEditFields.fromItem(item)

    @Test
    fun `untouched sheet sends nothing`() {
        val req = buildItemUpdateRequest(initial, initial, lotLocked = false)
        assertTrue(req.hasNoChanges())
    }

    @Test
    fun `memo only edit does not resend quantity or expiry`() {
        val req = buildItemUpdateRequest(initial, initial.copy(memo = "  새 메모 "), lotLocked = false)
        assertEquals(UpdateItemRequest(memo = "새 메모"), req)
    }

    @Test
    fun `changed fields are sent`() {
        val edited = initial.copy(
            name = " 저지방 우유 ", category = "ETC", locationId = 4, quantity = 1.505, unit = "병",
            expiryType = "BEST_BEFORE", expiryDate = "2026-12-25",
        )
        val req = buildItemUpdateRequest(initial, edited, lotLocked = false)
        assertEquals("저지방 우유", req.name)
        assertEquals("ETC", req.category)
        assertEquals(4L, req.locationId)
        assertEquals(1.5, req.quantity!!, 0.0)
        assertEquals("병", req.unit)
        assertEquals("BEST_BEFORE", req.expiryType)
        assertEquals("2026-12-25", req.expiryDate)
        assertFalse(req.clearExpiryDate)
        assertNull(req.memo)
        assertFalse(req.clearMemo)
    }

    @Test
    fun `clear flags only when user cleared the value`() {
        val req = buildItemUpdateRequest(initial, initial.copy(expiryDate = " ", memo = ""), lotLocked = false)
        assertTrue(req.clearExpiryDate)
        assertNull(req.expiryDate)
        assertTrue(req.clearMemo)
        assertNull(req.memo)

        // 원래 비어 있던 값은 비어 있어도 지우기 요청을 보내지 않는다
        val empty = ItemEditFields.fromItem(item.copy(expiryDate = null, memo = null))
        val untouched = buildItemUpdateRequest(empty, empty.copy(expiryDate = "", memo = " "), lotLocked = false)
        assertTrue(untouched.hasNoChanges())
    }

    @Test
    fun `switching to NONE clears date`() {
        val req = buildItemUpdateRequest(initial, initial.copy(expiryType = "NONE"), lotLocked = false)
        assertEquals("NONE", req.expiryType)
        assertTrue(req.clearExpiryDate)
    }

    @Test
    fun `lot locked item never sends quantity or expiry date`() {
        val edited = initial.copy(quantity = 9.0, expiryDate = "2027-01-01", memo = "x")
        val req = buildItemUpdateRequest(initial, edited, lotLocked = true)
        assertNull(req.quantity)
        assertNull(req.expiryDate)
        assertFalse(req.clearExpiryDate)
        assertEquals("x", req.memo)
    }

    @Test
    fun `same quantity after formatting is unchanged and category compare ignores case`() {
        val req = buildItemUpdateRequest(initial, initial.copy(quantity = 2.0, category = "dairy"), lotLocked = false)
        assertTrue(req.hasNoChanges())
    }

    @Test
    fun `clear images is passed through`() {
        val req = buildItemUpdateRequest(initial, initial, lotLocked = false, clearImages = true)
        assertEquals(UpdateItemRequest(clearImages = true), req)
        assertFalse(req.hasNoChanges())
    }

    @Test
    fun `quantity field validation shows reasons`() {
        assertEquals(1.5, validateQuantityText("1,5").value!!, 0.0)
        assertNull(validateQuantityText("1,5").error)
        assertEquals("수량은 0보다 커야 해요.", validateQuantityText("0").error)
        assertEquals("수량은 0보다 커야 해요.", validateQuantityText("-1").error)
        assertEquals("수량은 0보다 커야 해요.", validateQuantityText("0.004").error)
        assertEquals("숫자로 입력해 주세요. 예: 1.5", validateQuantityText("NaN").error)
        assertEquals("수량을 입력해 주세요.", validateQuantityText(" ").error)
        assertEquals("수량은 99,999,999.99 이하로 입력해 주세요.", validateQuantityText("100000000").error)
        assertEquals(99_999_999.99, validateQuantityText("99999999.99").value!!, 0.0)
    }
}
