package com.fridge.manager.data.repository

import com.fridge.manager.core.network.AiMenuStatusDto
import com.fridge.manager.core.network.AiMenuUsageDto
import com.fridge.manager.core.network.MenuRecommendationDto
import com.fridge.manager.core.network.MenuRecommendationRequestDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 24 API 계약(`04-api-spec.md`) snake_case JSON 키 ↔ Android DTO/도메인 매핑 검증. */
class AiUsagePhase24MappingTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `request encodes provider_preference with snake_case key`() {
        val body = MenuRecommendationRequestDto(
            servings = 2,
            selectedItemIds = listOf(105, 108),
            providerPreference = "gemini_free",
        )
        val encoded = json.parseToJsonElement(
            json.encodeToString(MenuRecommendationRequestDto.serializer(), body),
        ).jsonObject
        assertEquals("gemini_free", encoded.getValue("provider_preference").jsonPrimitive.content)
        assertFalse(encoded.containsKey("providerPreference"))
    }

    @Test
    fun `status response maps quotas routing guard and active providers`() {
        val sample = """
            {
              "ai_menu_mode": "live", "pipeline_mode": "fast", "openai_model": "gpt-5.6-luna",
              "fallback_models": [], "api_key_configured": true, "daiso_mcp_enabled": true,
              "daily_limit": 1, "used_today": 0, "remaining_today": 1,
              "resets_at": "2026-12-08T15:00:00Z", "today_recommendation_id": null,
              "routing_strategy": "auto", "strict_free_tier_guard": true,
              "active_providers": ["openai_bulk", "openai_premium", "gemini_free"],
              "quotas": [
                {"bucket": "openai_bulk", "label": "OpenAI 대량 (무료)", "model_name": "gpt-5.6-luna", "configured": true,
                 "token_limit": 2000000, "tokens_used": 184320, "tokens_remaining": 1815680, "token_usage_percent": 9.2,
                 "request_limit": null, "requests_used": 11, "requests_remaining": null,
                 "search_limit": 0, "searches_used": 0, "searches_remaining": 0,
                 "status": "AVAILABLE", "resets_at": "2026-12-09T00:00:00Z"},
                {"bucket": "openai_premium", "label": "OpenAI 상위 (무료)", "model_name": "gpt-6-luna", "configured": true,
                 "token_limit": 250000, "tokens_used": 205000, "tokens_remaining": 45000, "token_usage_percent": 82.0,
                 "request_limit": null, "requests_used": 4, "requests_remaining": null,
                 "search_limit": 0, "searches_used": 0, "searches_remaining": 0,
                 "status": "LOW", "resets_at": "2026-12-09T00:00:00Z"},
                {"bucket": "gemini_free", "label": "Gemini 무료", "model_name": "gemini-3.8-flash", "configured": true,
                 "token_limit": 1000000, "tokens_used": 30120, "tokens_remaining": 969880, "token_usage_percent": 3.0,
                 "request_limit": 20, "requests_used": 6, "requests_remaining": 14,
                 "search_limit": 20, "searches_used": 4, "searches_remaining": 16,
                 "status": "AVAILABLE", "resets_at": "2026-12-09T08:00:00Z"}
              ]
            }
        """.trimIndent()

        val status = json.decodeFromString(AiMenuStatusDto.serializer(), sample).toAiMenuStatusDomain()

        assertEquals("auto", status.routingStrategy)
        assertTrue(status.strictFreeTierGuard)
        assertEquals(listOf("openai_bulk", "openai_premium", "gemini_free"), status.activeProviders)
        assertEquals(listOf("openai_bulk", "openai_premium", "gemini_free"), status.quotas.map { it.bucket })

        val bulk = status.quotas[0]
        assertEquals("gpt-5.6-luna", bulk.modelName)
        assertEquals(2_000_000L, bulk.tokenLimit)
        assertEquals(1_815_680L, bulk.tokensRemaining)
        assertEquals(9.2, bulk.tokenUsagePercent, 0.0001)
        assertNull(bulk.requestLimit)
        assertNull(bulk.requestsRemaining)
        assertEquals(0, bulk.searchLimit)

        val premium = status.quotas[1]
        assertEquals("gpt-6-luna", premium.modelName)
        assertEquals(250_000L, premium.tokenLimit)
        assertEquals("LOW", premium.status)

        val gemini = status.quotas[2]
        assertEquals("gemini-3.8-flash", gemini.modelName)
        assertEquals(20, gemini.requestLimit)
        assertEquals(14, gemini.requestsRemaining)
        assertEquals(16, gemini.searchesRemaining)
        assertEquals("2026-12-09T08:00:00Z", gemini.resetsAt)
    }

    @Test
    fun `legacy status without Phase 24 fields keeps backward compatible defaults`() {
        val legacy = """
            {"ai_menu_mode": "stub", "pipeline_mode": "fast", "openai_model": "gpt-6-luna",
             "daily_limit": 1, "used_today": 0, "remaining_today": 1}
        """.trimIndent()
        val status = json.decodeFromString(AiMenuStatusDto.serializer(), legacy).toAiMenuStatusDomain()
        assertTrue(status.quotas.isEmpty())
        assertNull(status.activeProviders)
        assertNull(status.routingStrategy)
        assertTrue(status.strictFreeTierGuard)
    }

    @Test
    fun `quota bucket derives missing remaining and percent values`() {
        val sample = """
            {"ai_menu_mode": "live", "pipeline_mode": "fast", "openai_model": "gpt-5.6-luna",
             "quotas": [{"bucket": "gemini_free", "configured": true, "token_limit": 1000, "tokens_used": 250,
                         "request_limit": 20, "requests_used": 25, "search_limit": 20, "searches_used": 4}]}
        """.trimIndent()
        val bucket = json.decodeFromString(AiMenuStatusDto.serializer(), sample).toAiMenuStatusDomain().quotas.single()
        assertEquals("gemini_free", bucket.label)
        assertEquals(750L, bucket.tokensRemaining)
        assertEquals(25.0, bucket.tokenUsagePercent, 0.0001)
        assertEquals(0, bucket.requestsRemaining)
        assertEquals(16, bucket.searchesRemaining)
        assertEquals("", bucket.status)
    }

    @Test
    fun `usage endpoint maps quotas recent runs and reset metadata`() {
        val sample = """
            {
              "routing_strategy": "auto", "strict_free_tier_guard": true,
              "quota_reset_timezone": "UTC", "resets_at": "2026-12-09T00:00:00Z",
              "quotas": [
                {"bucket": "openai_bulk", "label": "OpenAI 대량 (무료)", "model_name": "gpt-5.6-luna", "configured": true,
                 "token_limit": 2000000, "tokens_used": 184320, "tokens_remaining": 1815680, "token_usage_percent": 9.2,
                 "request_limit": null, "requests_used": 11, "requests_remaining": null,
                 "search_limit": 0, "searches_used": 0, "searches_remaining": 0,
                 "status": "AVAILABLE", "resets_at": "2026-12-09T00:00:00Z"}
              ],
              "recent_runs": [
                {"recommendation_id": 43, "status": "SUCCEEDED", "provider_preference": "auto",
                 "requested_by_nickname": "엄마", "created_at": "2026-12-08T11:00:00Z",
                 "usage_summary": {"total_tokens": 21480, "input_tokens": 16920, "output_tokens": 4560,
                                   "search_calls": 2, "models_used": ["gemini-3.8-flash", "gpt-5.6-luna"], "breakdown": []}}
              ]
            }
        """.trimIndent()

        val usage = json.decodeFromString(AiMenuUsageDto.serializer(), sample).toAiUsageOverviewDomain()

        assertEquals("auto", usage.routingStrategy)
        assertTrue(usage.strictFreeTierGuard)
        assertEquals("UTC", usage.quotaResetTimezone)
        assertEquals("2026-12-09T00:00:00Z", usage.resetsAt)
        assertEquals(1, usage.quotas.size)
        val run = usage.recentRuns.single()
        assertEquals(43L, run.recommendationId)
        assertEquals("SUCCEEDED", run.status)
        assertEquals("auto", run.providerPreference)
        assertEquals("엄마", run.requestedByNickname)
        assertEquals(21_480L, run.usageSummary.totalTokens)
        assertEquals(2, run.usageSummary.searchCalls)
        assertEquals(listOf("gemini-3.8-flash", "gpt-5.6-luna"), run.usageSummary.modelsUsed)
        assertTrue(run.usageSummary.breakdown.isEmpty())
    }

    @Test
    fun `recommendation response maps usage_summary with breakdown`() {
        val sample = """
            {
              "id": 43, "household_id": 1, "status": "SUCCEEDED", "model_name": "gpt-5.6-luna",
              "resolved_region": "서울", "menus": [], "created_at": "2026-12-08T11:00:00Z",
              "usage_summary": {
                "total_tokens": 21480, "input_tokens": 16920, "output_tokens": 4560, "search_calls": 2,
                "models_used": ["gemini-3.8-flash", "gpt-5.6-luna"],
                "breakdown": [
                  {"provider": "gemini_free", "model_name": "gemini-3.8-flash", "task_role": "RECIPE_RESEARCH",
                   "request_count": 2, "input_tokens": 3820, "output_tokens": 1210, "total_tokens": 5030, "search_calls": 2},
                  {"provider": "openai_bulk", "model_name": "gpt-5.6-luna", "task_role": "SYNTHESIS",
                   "request_count": 1, "input_tokens": 13100, "output_tokens": 3350, "total_tokens": 16450, "search_calls": 0}
                ]
              }
            }
        """.trimIndent()

        val rec = json.decodeFromString(MenuRecommendationDto.serializer(), sample).toMenuRecommendationDomain()
        val summary = rec.usageSummary!!
        assertEquals(21_480L, summary.totalTokens)
        assertEquals(16_920L, summary.inputTokens)
        assertEquals(4_560L, summary.outputTokens)
        assertEquals(2, summary.searchCalls)
        assertEquals(2, summary.breakdown.size)
        val first = summary.breakdown[0]
        assertEquals("gemini_free", first.provider)
        assertEquals("gemini-3.8-flash", first.modelName)
        assertEquals("RECIPE_RESEARCH", first.taskRole)
        assertEquals(2, first.requestCount)
        assertEquals(5_030L, first.totalTokens)
        assertEquals("SYNTHESIS", summary.breakdown[1].taskRole)
    }

    @Test
    fun `recommendation without usage_summary maps to null`() {
        val sample = """
            {"id": 1, "household_id": 1, "model_name": "stub", "resolved_region": "서울",
             "menus": [], "created_at": "2026-12-01T00:00:00Z"}
        """.trimIndent()
        val rec = json.decodeFromString(MenuRecommendationDto.serializer(), sample).toMenuRecommendationDomain()
        assertNull(rec.usageSummary)
    }
}
