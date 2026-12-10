package com.fridge.manager.core.network

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 36: 묶음 관련 요청·응답 직렬화 (앱과 같은 Json 설정, `06-item-lots.md` 4절). */
class ItemLotSerializationTest {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private inline fun <reified T> encode(value: T): JsonObject =
        json.parseToJsonElement(json.encodeToString(value)).jsonObject

    @Test
    fun `품목 생성 - lots 가 없으면 키를 보내지 않는다`() {
        val body = encode(CreateItemRequest(locationId = 3, name = "김", quantity = 2.0, expiryDate = "2026-12-20"))
        assertFalse(body.containsKey("lots"))
        assertEquals(2.0, body["quantity"]!!.jsonPrimitive.double, 0.0)
    }

    @Test
    fun `품목 생성 - lots 원소는 snake_case, 빈 선택 필드는 생략`() {
        val body = encode(
            CreateItemRequest(
                locationId = 3,
                name = "김",
                unit = "봉",
                expiryType = "BEST_BEFORE",
                lots = listOf(
                    CreateItemLotRequest(quantity = 2.0, expiryDate = "2026-12-20"),
                    CreateItemLotRequest(quantity = 1.0, expiryDate = "2026-12-31", memo = "마트 행사분"),
                ),
            ),
        )
        val lots = body["lots"]!!.jsonArray
        assertEquals(2, lots.size)
        val first = lots[0].jsonObject
        assertEquals(setOf("quantity", "expiry_date"), first.keys)
        assertEquals("2026-12-20", first["expiry_date"]!!.jsonPrimitive.content)
        assertEquals("마트 행사분", lots[1].jsonObject["memo"]!!.jsonPrimitive.content)
    }

    @Test
    fun `품목 소비 - lot_id 는 있을 때만`() {
        assertFalse(encode(ConsumeItemRequest(amount = 1.0)).containsKey("lot_id"))
        assertEquals(41L, encode(ConsumeItemRequest(lotId = 41)).getValue("lot_id").jsonPrimitive.long)
    }

    @Test
    fun `묶음 개봉 - 기본값은 빈 본문, 값은 snake_case`() {
        assertTrue(encode(OpenItemLotRequest()).isEmpty())
        val body = encode(OpenItemLotRequest(quantity = 1.0, expiryDate = "2026-12-13"))
        assertEquals(setOf("quantity", "expiry_date"), body.keys)
    }

    @Test
    fun `묶음 수정 - 바꾼 필드와 clear 플래그만`() {
        val body = encode(UpdateItemLotRequest(quantity = 0.25, clearOpenedAt = true, clearMemo = true))
        assertEquals(setOf("quantity", "clear_opened_at", "clear_memo"), body.keys)
    }

    @Test
    fun `ItemResponse - lots 와 lot_count 를 읽는다`() {
        val raw = """
            {"id":17,"household_id":1,"location_id":3,"location_path":"냉장고 > 위칸","name":"김",
             "category":"ETC","quantity":2.5,"initial_quantity":3,"unit":"봉","expiry_date":"2026-12-13",
             "expiry_type":"BEST_BEFORE","d_day":3,"expiry_state":"SOON","status":"ACTIVE",
             "updated_at":"2026-12-10T11:05:00Z","lot_count":2,
             "lots":[
               {"id":41,"item_id":17,"quantity":0.5,"initial_quantity":1.0,"expiry_date":"2026-12-13",
                "d_day":3,"expiry_state":"SOON","opened_at":"2026-12-10","memo":null,"status":"ACTIVE",
                "created_at":"2026-12-10T11:00:00Z","updated_at":"2026-12-10T11:05:00Z","future_field":1},
               {"id":40,"item_id":17,"quantity":2,"initial_quantity":3,"expiry_date":"2026-12-20",
                "d_day":10,"expiry_state":"SAFE","opened_at":null,"memo":"마트","status":"ACTIVE",
                "created_at":"2026-12-09T11:00:00Z","updated_at":"2026-12-10T11:05:00Z"}
             ]}
        """.trimIndent()
        val dto = json.decodeFromString(ItemDto.serializer(), raw)
        assertEquals(2, dto.lotCount)
        assertEquals(listOf(41L, 40L), dto.lots.map { it.id })
        assertEquals("2026-12-10", dto.lots[0].openedAt)
        assertEquals(3.0, dto.lots[1].initialQuantity!!, 0.0)
    }

    @Test
    fun `구버전 서버 응답 - lots 없으면 빈 목록`() {
        val raw = """
            {"id":1,"household_id":1,"location_id":3,"location_path":"냉장고","name":"우유","category":"DAIRY",
             "quantity":1,"unit":"개","expiry_type":"USE_BY","expiry_state":"NONE","status":"ACTIVE",
             "updated_at":"2026-12-10T11:05:00Z"}
        """.trimIndent()
        val dto = json.decodeFromString(ItemDto.serializer(), raw)
        assertTrue(dto.lots.isEmpty())
        assertEquals(null, dto.lotCount)
    }
}
