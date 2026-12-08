package com.fridge.manager.data.repository

import com.fridge.manager.core.network.MenuRecommendationDto
import com.fridge.manager.core.network.MenuRecommendationRequestDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 23 API 스펙(`04-api-spec.md`) snake_case JSON 키 ↔ Android DTO/도메인 매핑 검증. */
class MenuRecommendationPhase23MappingTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `request encodes selected_item_ids and fridge_only with snake_case keys`() {
        val body = MenuRecommendationRequestDto(
            servings = 2,
            maxCookMinutes = 30,
            selectedItemIds = listOf(105, 108, 112),
            fridgeOnly = true,
        )
        val encoded = json.parseToJsonElement(json.encodeToString(MenuRecommendationRequestDto.serializer(), body))
            .jsonObject
        assertEquals(listOf(105L, 108L, 112L), encoded.getValue("selected_item_ids").jsonArray.map { it.jsonPrimitive.long })
        assertTrue(encoded.getValue("fridge_only").jsonPrimitive.boolean)
        assertFalse(encoded.containsKey("selectedItemIds"))
        assertFalse(encoded.containsKey("fridgeOnly"))
    }

    @Test
    fun `api spec response sample maps all Phase 23 fields to domain`() {
        val sample = """
            {
              "id": 42,
              "household_id": 1,
              "requested_by_nickname": "엄마",
              "model_name": "gpt-6-luna",
              "status": "SUCCEEDED",
              "progress_stage": "완료",
              "error_code": null,
              "error_message": null,
              "resolved_region": "서울 강남구 역삼동",
              "fridge_only": true,
              "selected_item_ids": [105, 108, 112],
              "selected_item_names": ["삼겹살", "배추김치", "양파"],
              "fallback_notice": "선택한 재료만으로 메뉴 구성이 제한되어 냉장고 내 다른 보유 재료를 함께 활용했어요.",
              "menus": [
                {
                  "title": "삼겹살 김치볶음",
                  "summary": "냉장고에 있는 삼겹살과 김치, 양파만으로 빠르게 볶아내는 한 끼입니다.",
                  "cook_minutes": 20,
                  "difficulty": "쉬움",
                  "recipe_url": "https://www.10000recipe.com/recipe/6873683",
                  "recipe_source": "만개의레시피",
                  "youtube_url": "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                  "youtube_video_id": "dQw4w9WgXcQ",
                  "youtube_title": "초간단 삼겹살 김치볶음 황금레시피",
                  "used_expiring_items": ["삼겹살", "양파"],
                  "used_selected_items": ["삼겹살", "배추김치", "양파"],
                  "pantry_seasonings": ["식용유", "설탕", "간장", "후추"],
                  "available_ingredients": [
                    {
                      "name": "삼겹살",
                      "required_amount": "400g",
                      "matched_item_id": 105,
                      "fridge_quantity": 400.0,
                      "fridge_unit": "g",
                      "days_until_expiry": 2
                    }
                  ],
                  "missing_ingredients": [],
                  "estimated_missing_cost_nearby_krw": null,
                  "estimated_missing_cost_online_krw": null
                }
              ],
              "created_at": "2026-12-08T11:00:00Z"
            }
        """.trimIndent()

        val domain = json.decodeFromString(MenuRecommendationDto.serializer(), sample).toMenuRecommendationDomain()

        assertTrue(domain.fridgeOnly)
        assertEquals(listOf(105L, 108L, 112L), domain.selectedItemIds)
        assertEquals(listOf("삼겹살", "배추김치", "양파"), domain.selectedItemNames)
        assertEquals(
            "선택한 재료만으로 메뉴 구성이 제한되어 냉장고 내 다른 보유 재료를 함께 활용했어요.",
            domain.fallbackNotice,
        )
        val menu = domain.menus.single()
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", menu.youtubeUrl)
        assertEquals("dQw4w9WgXcQ", menu.youtubeVideoId)
        assertEquals("초간단 삼겹살 김치볶음 황금레시피", menu.youtubeTitle)
        assertEquals(listOf("삼겹살", "배추김치", "양파"), menu.usedSelectedItems)
        assertEquals(listOf("식용유", "설탕", "간장", "후추"), menu.pantrySeasonings)
        assertTrue(menu.missingIngredients.isEmpty())
        assertEquals(105L, menu.availableIngredients.single().matchedItemId)
    }

    @Test
    fun `legacy response without Phase 23 fields or with nulls stays backward compatible`() {
        val legacy = """
            {
              "id": 7,
              "household_id": 1,
              "model_name": "stub",
              "resolved_region": "서울",
              "fridge_only": null,
              "selected_item_ids": null,
              "fallback_notice": "  ",
              "menus": [
                { "title": "계란말이", "summary": "간단", "youtube_url": null, "pantry_seasonings": null }
              ],
              "created_at": "2026-12-01T00:00:00Z"
            }
        """.trimIndent()

        val domain = json.decodeFromString(MenuRecommendationDto.serializer(), legacy).toMenuRecommendationDomain()

        assertFalse(domain.fridgeOnly)
        assertTrue(domain.selectedItemIds.isEmpty())
        assertTrue(domain.selectedItemNames.isEmpty())
        assertNull(domain.fallbackNotice)
        val menu = domain.menus.single()
        assertNull(menu.youtubeUrl)
        assertNull(menu.youtubeVideoId)
        assertNull(menu.youtubeTitle)
        assertTrue(menu.usedSelectedItems.isEmpty())
        assertTrue(menu.pantrySeasonings.isEmpty())
    }

    @Test
    fun `failed NO_FRIDGE_ONLY_MENU_FOUND polling result is parsed`() {
        val failed = """
            {"id": 9, "household_id": 1, "model_name": "gpt-6-luna", "status": "FAILED",
             "error_code": "NO_FRIDGE_ONLY_MENU_FOUND", "error_message": "냉장고 재료만으로 가능한 메뉴가 없습니다.",
             "resolved_region": "서울", "fridge_only": true, "menus": [], "created_at": "2026-12-08T00:00:00Z"}
        """.trimIndent()
        val domain = json.decodeFromString(MenuRecommendationDto.serializer(), failed).toMenuRecommendationDomain()
        assertEquals("FAILED", domain.status)
        assertEquals("NO_FRIDGE_ONLY_MENU_FOUND", domain.errorCode)
        assertTrue(domain.fridgeOnly)
        assertTrue(domain.menus.isEmpty())
    }
}
