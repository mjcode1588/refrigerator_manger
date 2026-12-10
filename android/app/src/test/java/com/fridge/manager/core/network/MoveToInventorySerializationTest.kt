package com.fridge.manager.core.network

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 38: `move-to-inventory` 합치기 요청·응답 직렬화 (앱과 같은 Json 설정, `06-item-lots.md` 4.12절). */
class MoveToInventorySerializationTest {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private fun encodeEntries(vararg entries: MoveShoppingItemEntryDto) =
        json.parseToJsonElement(json.encodeToString(MoveToInventoryRequestDto(items = entries.toList())))
            .jsonObject["items"]!!.jsonArray.map { it.jsonObject }

    @Test
    fun `merge_into_item_id 가 null 이면 키를 보내지 않는다 (기존 요청과 같음)`() {
        val entry = encodeEntries(MoveShoppingItemEntryDto(shoppingItemId = 10, locationId = 3, expiryDate = "2026-12-17")).single()
        assertFalse(entry.containsKey("merge_into_item_id"))
        assertEquals(setOf("shopping_item_id", "location_id", "expiry_date"), entry.keys)
    }

    @Test
    fun `merge_into_item_id 는 snake_case 로 보낸다`() {
        val entries = encodeEntries(
            MoveShoppingItemEntryDto(shoppingItemId = 10, locationId = 3, expiryType = "NONE", mergeIntoItemId = 7),
            MoveShoppingItemEntryDto(shoppingItemId = 11, locationId = 3),
        )
        assertEquals(7L, entries[0]["merge_into_item_id"]!!.jsonPrimitive.long)
        assertEquals("NONE", entries[0]["expiry_type"]!!.jsonPrimitive.content)
        assertFalse(entries[1].containsKey("merge_into_item_id"))
    }

    @Test
    fun `응답 merged_item_ids 를 읽는다`() {
        val res = json.decodeFromString<MoveToInventoryResponseDto>(
            """{"moved_count": 3, "created_item_ids": [21], "merged_item_ids": [7, 9]}""",
        )
        assertEquals(3, res.movedCount)
        assertEquals(listOf(21L), res.createdItemIds)
        assertEquals(listOf(7L, 9L), res.mergedItemIds)
    }

    @Test
    fun `구버전 서버 응답(merged_item_ids 없음)은 빈 목록`() {
        val res = json.decodeFromString<MoveToInventoryResponseDto>("""{"moved_count": 2, "created_item_ids": [1, 2]}""")
        assertTrue(res.mergedItemIds.isEmpty())
    }
}
