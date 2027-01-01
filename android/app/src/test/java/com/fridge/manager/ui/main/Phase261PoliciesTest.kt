package com.fridge.manager.ui.main

import com.fridge.manager.core.network.HouseholdDto
import com.fridge.manager.core.network.MenuRecommendationDto
import com.fridge.manager.core.network.MenuRecommendationRequestDto
import com.fridge.manager.data.repository.toMenuRecommendationDomain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Phase 261: 동네 기능 삭제 — 요청에 동네를 싣지 않고, 서버가 보내는 지역 값은 읽기만 하고 쓰지 않는다. */
class Phase261PoliciesTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `추천 요청 본문에 region_override 가 없다`() {
        val request = MenuRecommendationRequestDto(
            servings = 4,
            maxCookMinutes = 30,
            stylePreference = "얼큰하게",
            excludeIngredients = listOf("두부"),
            selectedItemIds = listOf(1L, 2L),
            fridgeOnly = true,
            providerPreference = "auto",
        )
        // 기본값까지 모두 실어도(encodeDefaults) 동네 키는 없다
        for (format in listOf(json, Json { encodeDefaults = true; explicitNulls = true })) {
            val body = format.encodeToString(MenuRecommendationRequestDto.serializer(), request)
            val keys = format.parseToJsonElement(body).jsonObject.keys
            assertFalse(body, keys.contains("region_override"))
            assertFalse(body, keys.any { it.contains("region") })
            assertFalse(body, body.contains("region"))
        }
    }

    @Test
    fun `서버가 resolved_region 을 보내도 안 보내도 추천을 읽는다`() {
        val withRegion = """
            {"id":7,"household_id":1,"requested_by_nickname":"엄마","model_name":"m",
             "resolved_region":"서울 강남구 역삼동","menus":[],"created_at":"2026-12-31T00:00:00Z"}
        """.trimIndent()
        val withoutRegion = """
            {"id":8,"household_id":1,"model_name":"m","menus":[],"created_at":"2026-12-31T00:00:00Z"}
        """.trimIndent()
        val a = json.decodeFromString(MenuRecommendationDto.serializer(), withRegion).toMenuRecommendationDomain()
        val b = json.decodeFromString(MenuRecommendationDto.serializer(), withoutRegion).toMenuRecommendationDomain()
        assertEquals(7L, a.id)
        assertEquals("엄마", a.requestedByNickname)
        assertEquals(8L, b.id)
        // 화면이 쓰는 값에는 지역이 어디에도 없다
        assertFalse(a.toString(), a.toString().contains("역삼동"))
    }

    @Test
    fun `가구 응답의 region_name 과 preferred_marts 는 있어도 없어도 읽는다`() {
        val old = """{"id":1,"name":"우리집","role":"OWNER","region_name":"서울","preferred_marts":"쿠팡","created_at":"2026-12-15T00:00:00Z"}"""
        val new = """{"id":1,"name":"우리집","role":"OWNER","created_at":"2026-12-15T00:00:00Z"}"""
        assertEquals("우리집", json.decodeFromString(HouseholdDto.serializer(), old).name)
        assertEquals("우리집", json.decodeFromString(HouseholdDto.serializer(), new).name)
    }

    @Test
    fun `추천 결과 위 한 줄에는 지역이 없다`() {
        assertEquals("엄마님이 받은 추천", RecommendationMetaLine.text("엄마", fridgeOnly = false))
        assertEquals("엄마님이 받은 추천 · 냉장고 재료 전용", RecommendationMetaLine.text(" 엄마 ", fridgeOnly = true))
        assertEquals("냉장고 재료 전용", RecommendationMetaLine.text(null, fridgeOnly = true))
        // 보여 줄 글이 없으면 줄을 그리지 않는다(예전에는 지역만 보였다)
        assertNull(RecommendationMetaLine.text(null, fridgeOnly = false))
        assertNull(RecommendationMetaLine.text("  ", fridgeOnly = false))
    }
}
