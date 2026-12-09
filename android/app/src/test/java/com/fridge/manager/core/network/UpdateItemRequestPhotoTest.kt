package com.fridge.manager.core.network

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 32: 품목 수정 PATCH 의 사진 필드 직렬화 (앱과 같은 Json 설정). */
class UpdateItemRequestPhotoTest {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private fun encode(req: UpdateItemRequest): JsonObject =
        json.parseToJsonElement(json.encodeToString(req)).jsonObject

    @Test
    fun `untouched photo sends no image fields`() {
        val body = encode(UpdateItemRequest(name = "우유"))
        assertFalse(body.containsKey("detail_image_key"))
        assertFalse(body.containsKey("thumb_image_key"))
        assertFalse(body.containsKey("clear_images"))
    }

    @Test
    fun `replaced photo sends both keys`() {
        val body = encode(
            UpdateItemRequest(name = "우유")
                .copy(detailImageKey = "households/1/items/a_detail.webp", thumbImageKey = "households/1/items/a_thumb.webp"),
        )
        assertEquals("households/1/items/a_detail.webp", body["detail_image_key"]!!.jsonPrimitive.content)
        assertEquals("households/1/items/a_thumb.webp", body["thumb_image_key"]!!.jsonPrimitive.content)
        assertFalse(body.containsKey("clear_images"))
    }

    @Test
    fun `removed photo sends clear_images`() {
        val body = encode(UpdateItemRequest(clearImages = true))
        assertTrue(body["clear_images"]!!.jsonPrimitive.boolean)
        assertFalse(body.containsKey("detail_image_key"))
    }
}
