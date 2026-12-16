package com.fridge.manager.ui.main

import com.fridge.manager.core.network.UpdateLocationRequest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 136: 두 기기 동시 수정 — 바뀐 칸만 전송, 수량 차이 요청, `−`로 0이 될 때 소비량. */
class Phase136PoliciesTest {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private inline fun <reified T> encode(value: T): JsonObject =
        json.parseToJsonElement(json.encodeToString(value)).jsonObject

    // ---- 보관 장소 ----

    private val loc = LocationEditFields(name = "냉장실", storageType = "FRIDGE", icon = null, parentId = 1L)

    @Test
    fun location_unchanged_sendsNothing() {
        val c = LocationEditChanges.of(loc, loc.copy(name = " 냉장실 "))
        assertNull(c.name)
        assertNull(c.storageType)
        assertFalse(c.changeParent)
        assertNull(c.parentId)
        assertNull(c.icon)
        val body = encode(UpdateLocationRequest(parentId = c.parentId, changeParent = c.changeParent, name = c.name))
        assertTrue("empty body: $body", body.isEmpty())
    }

    @Test
    fun location_onlyNameChanged_doesNotSendParentOrType() {
        val c = LocationEditChanges.of(loc, loc.copy(name = "김치냉장고"))
        assertEquals("김치냉장고", c.name)
        assertNull(c.storageType)
        assertFalse(c.changeParent)
        assertNull(c.parentId)
    }

    @Test
    fun location_parentChanged_sendsParentAndFlag() {
        val toRoot = LocationEditChanges.of(loc, loc.copy(parentId = null))
        assertTrue(toRoot.changeParent)
        assertNull(toRoot.parentId)
        assertNull(toRoot.name)
        val moved = LocationEditChanges.of(loc, loc.copy(parentId = 7L))
        assertTrue(moved.changeParent)
        assertEquals(7L, moved.parentId)
    }

    @Test
    fun location_typeAndIcon_followIconRule() {
        val c = LocationEditChanges.of(loc, loc.copy(storageType = "FREEZER", icon = "ac_unit"))
        assertEquals("FREEZER", c.storageType)
        assertEquals("ac_unit", c.icon)
        // 아이콘을 기본(유형 따라)으로 되돌리면 "" 로 지운다(Phase 88)
        val withIcon = loc.copy(icon = "kitchen")
        assertEquals("", LocationEditChanges.of(withIcon, withIcon.copy(icon = null)).icon)
        assertNull(LocationEditChanges.of(withIcon, withIcon.copy(icon = "KITCHEN")).icon)
    }

    // ---- 카테고리 ----

    private val cat = CategoryEditFields(name = "채소", icon = "eco", colorHex = "#00685F")

    @Test
    fun category_onlyChangedFields() {
        val none = CategoryEditChanges.of(cat, cat.copy(colorHex = "#00685f"))
        assertEquals(CategoryEditChanges(null, null, null), none)
        val name = CategoryEditChanges.of(cat, cat.copy(name = " 채소/과일 "))
        assertEquals(CategoryEditChanges("채소/과일", null, null), name)
        val iconColor = CategoryEditChanges.of(cat, cat.copy(icon = "label", colorHex = "#FF0000"))
        assertEquals(CategoryEditChanges(null, "label", "#FF0000"), iconColor)
    }

    @Test
    fun category_blankNameIsNotSent() {
        assertNull(CategoryEditChanges.of(cat, cat.copy(name = "  ")).name)
    }

    // ---- 동네·단골 마트 ----

    @Test
    fun settings_onlyChangedFields_partialRequest() {
        val c = LocationSettingsChanges.of("서울 마포구", "이마트", " 서울 마포구 ", "쿠팡")
        assertNull(c.regionName)
        assertEquals("쿠팡", c.preferredMarts)
        val body = encode(c.toRequest())
        assertEquals(setOf("preferred_marts", "partial"), body.keys)
        assertTrue(body.getValue("partial").jsonPrimitive.content.toBoolean())
    }

    @Test
    fun settings_clearedFieldSendsEmptyString() {
        val c = LocationSettingsChanges.of("서울 마포구", null, "  ", "")
        assertEquals("", c.regionName)
        assertNull(c.preferredMarts)
        val body = encode(c.toRequest())
        assertEquals("", body.getValue("region_name").jsonPrimitive.content)
        assertFalse(body.containsKey("preferred_marts"))
    }

    // ---- 수량 차이 ----

    @Test
    fun quantityDelta_sendsOnlyDelta() {
        val minus = encode(QuantityDeltaRequest.of(-1.0))
        assertEquals(setOf("quantity_delta"), minus.keys)
        assertEquals(-1.0, minus.getValue("quantity_delta").jsonPrimitive.double, 0.0)
        val plus = encode(QuantityDeltaRequest.of(1.0))
        assertFalse(plus.containsKey("quantity"))
        assertEquals(1.0, plus.getValue("quantity_delta").jsonPrimitive.double, 0.0)
    }

    @Test
    fun quantityDelta_staleCodesResync() {
        assertTrue(LotStaleErrors.shouldSync(422, LotStaleErrors.INVALID_QUANTITY_DELTA))
        assertTrue(LotStaleErrors.shouldSync(409, LotStaleErrors.ITEM_NOT_ACTIVE))
        assertTrue(LotStaleErrors.shouldSync(404, null))
        assertFalse(LotStaleErrors.shouldSync(422, "VALIDATION_ERROR"))
    }

    // ---- `−`로 0이 될 때 ----

    @Test
    fun minusToZero_consumesDisplayedQuantity() {
        assertEquals(1.0, MinusConsumeAmount.of(1.0)!!, 0.0)
        assertEquals(0.5, MinusConsumeAmount.of(0.5)!!, 0.0)
        assertEquals(0.33, MinusConsumeAmount.of(0.333)!!, 0.0)
        assertNull(MinusConsumeAmount.of(0.0))
        assertEquals(QuantityStepDecision.CONFIRM_CONSUME_ALL, QuantityStepDecision.decide(1.0, -1.0))
    }

    @Test
    fun consumeResult_partialOnlyWhenStillActive() {
        assertTrue(ConsumeResultKind.isPartial("ACTIVE"))
        assertFalse(ConsumeResultKind.isPartial("CONSUMED"))
    }
}
