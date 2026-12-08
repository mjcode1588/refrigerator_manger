package com.fridge.manager.domain.menu

import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.AiQuotaBucket
import com.fridge.manager.domain.model.AiUsageBreakdown
import com.fridge.manager.domain.model.AiUsageSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AiUsageLogicTest {

    private fun bucket(
        key: String,
        status: String = "AVAILABLE",
        configured: Boolean = true,
        tokenLimit: Long = 2_000_000,
        tokensUsed: Long = 184_320,
        tokenUsagePercent: Double = 9.2,
        requestLimit: Int? = null,
        requestsUsed: Int = 0,
        searchLimit: Int = 0,
        searchesUsed: Int = 0,
        resetsAt: String? = "2026-12-09T00:00:00Z",
    ) = AiQuotaBucket(
        bucket = key,
        label = key,
        modelName = when (key) {
            "openai_bulk" -> "gpt-5.6-luna"
            "openai_premium" -> "gpt-6-luna"
            else -> "gemini-3.8-flash"
        },
        configured = configured,
        tokenLimit = tokenLimit,
        tokensUsed = tokensUsed,
        tokensRemaining = (tokenLimit - tokensUsed).coerceAtLeast(0),
        tokenUsagePercent = tokenUsagePercent,
        requestLimit = requestLimit,
        requestsUsed = requestsUsed,
        requestsRemaining = requestLimit?.let { (it - requestsUsed).coerceAtLeast(0) },
        searchLimit = searchLimit,
        searchesUsed = searchesUsed,
        searchesRemaining = (searchLimit - searchesUsed).coerceAtLeast(0),
        status = status,
        resetsAt = resetsAt,
    )

    private fun status(activeProviders: List<String>?) = AiMenuStatus(
        aiMenuMode = "live",
        pipelineMode = "fast",
        openaiModel = "gpt-5.6-luna",
        fallbackModels = emptyList(),
        apiKeyConfigured = true,
        daisoMcpEnabled = true,
        activeProviders = activeProviders,
    )

    // --- 상태 판정 ----------------------------------------------------------

    @Test
    fun `server status wins when present`() {
        assertEquals(AiQuotaStatus.LOW, AiUsageLogic.resolveStatus(bucket("openai_premium", status = "low")))
        assertEquals(AiQuotaStatus.EXHAUSTED, AiUsageLogic.resolveStatus(bucket("openai_bulk", status = "EXHAUSTED")))
        assertEquals(AiQuotaStatus.UNCONFIGURED, AiUsageLogic.resolveStatus(bucket("gemini_free", status = "UNCONFIGURED")))
    }

    @Test
    fun `fallback status follows api spec thresholds when server status missing`() {
        assertEquals(
            AiQuotaStatus.UNCONFIGURED,
            AiUsageLogic.resolveStatus(bucket("gemini_free", status = "", configured = false)),
        )
        assertEquals(
            AiQuotaStatus.AVAILABLE,
            AiUsageLogic.resolveStatus(bucket("openai_bulk", status = "", tokenLimit = 1000, tokensUsed = 799)),
        )
        assertEquals(
            AiQuotaStatus.LOW,
            AiUsageLogic.resolveStatus(bucket("openai_bulk", status = "", tokenLimit = 1000, tokensUsed = 800)),
        )
        assertEquals(
            AiQuotaStatus.EXHAUSTED,
            AiUsageLogic.resolveStatus(bucket("openai_bulk", status = "", tokenLimit = 1000, tokensUsed = 900)),
        )
        // 요청 한도 90% 도달도 EXHAUSTED
        assertEquals(
            AiQuotaStatus.EXHAUSTED,
            AiUsageLogic.resolveStatus(
                bucket("gemini_free", status = "?", tokenLimit = 1000, tokensUsed = 10, requestLimit = 20, requestsUsed = 18),
            ),
        )
        // 웹검색 한도 소진만으로는 EXHAUSTED 아님
        assertEquals(
            AiQuotaStatus.AVAILABLE,
            AiUsageLogic.resolveStatus(
                bucket("gemini_free", status = "", tokenLimit = 1000, tokensUsed = 10, searchLimit = 20, searchesUsed = 20),
            ),
        )
    }

    @Test
    fun `preference options are disabled when only inactive buckets back them`() {
        val quotas = listOf(
            bucket("openai_bulk", status = "AVAILABLE"),
            bucket("openai_premium", status = "EXHAUSTED"),
            bucket("gemini_free", status = "UNCONFIGURED", configured = false),
        )
        assertTrue(AiUsageLogic.isPreferenceEnabled(AiProviderPreference.AUTO, quotas))
        assertTrue(AiUsageLogic.isPreferenceEnabled(AiProviderPreference.OPENAI_BULK, quotas))
        assertFalse(AiUsageLogic.isPreferenceEnabled(AiProviderPreference.GEMINI_FREE, quotas))
        assertFalse(AiUsageLogic.isPreferenceEnabled(AiProviderPreference.BALANCED_PREMIUM, quotas))
        // 구버전 서버(quotas 없음)는 모두 활성
        AiProviderPreference.entries.forEach { assertTrue(AiUsageLogic.isPreferenceEnabled(it, emptyList())) }
    }

    @Test
    fun `generate button requires a non-empty active provider list on Phase 24 servers`() {
        assertTrue(AiUsageLogic.hasActiveProvider(null))
        assertTrue(AiUsageLogic.hasActiveProvider(status(null)))
        assertTrue(AiUsageLogic.hasActiveProvider(status(listOf("gemini_free"))))
        assertFalse(AiUsageLogic.hasActiveProvider(status(emptyList())))
    }

    @Test
    fun `earliest reset picks minimum instant optionally within buckets`() {
        val quotas = listOf(
            bucket("openai_bulk", resetsAt = "2026-12-09T00:00:00Z"),
            bucket("gemini_free", resetsAt = "2026-12-08T08:00:00Z"),
            bucket("openai_premium", resetsAt = "not-a-date"),
        )
        assertEquals("2026-12-08T08:00:00Z", AiUsageLogic.earliestResetAt(quotas))
        assertEquals("2026-12-09T00:00:00Z", AiUsageLogic.earliestResetAt(quotas, listOf("openai_bulk")))
        assertNull(AiUsageLogic.earliestResetAt(emptyList()))
    }

    @Test
    fun `provider preference wire values round trip`() {
        assertEquals(
            listOf("auto", "openai_bulk", "gemini_free", "balanced_premium"),
            AiProviderPreference.entries.map { it.wire },
        )
        assertEquals(AiProviderPreference.GEMINI_FREE, AiProviderPreference.fromWire("gemini_free"))
        assertEquals(AiProviderPreference.BALANCED_PREMIUM, AiProviderPreference.fromWire(" BALANCED_PREMIUM "))
        assertEquals(AiProviderPreference.AUTO, AiProviderPreference.fromWire("unknown"))
        assertEquals(AiProviderPreference.AUTO, AiProviderPreference.fromWire(null))
    }

    // --- 실패 분류 / 429 AI_FREE_QUOTA_EXHAUSTED (ViewModel 분기 로직) -------------

    @Test
    fun `failure classification uses error code not http status`() {
        assertEquals(MenuFailureKind.FREE_QUOTA_EXHAUSTED, AiUsageLogic.classifyFailure("AI_FREE_QUOTA_EXHAUSTED", 429))
        assertEquals(MenuFailureKind.DAILY_LIMIT_REACHED, AiUsageLogic.classifyFailure("AI_DAILY_LIMIT_REACHED", 429))
        assertEquals(MenuFailureKind.FREE_QUOTA_EXHAUSTED, AiUsageLogic.classifyFailure("AI_FREE_QUOTA_EXHAUSTED", 502))
        assertEquals(
            MenuFailureKind.NO_FRIDGE_ONLY_MENU_FOUND,
            AiUsageLogic.classifyFailure("NO_FRIDGE_ONLY_MENU_FOUND", 422),
        )
        assertEquals(MenuFailureKind.DAILY_LIMIT_REACHED, AiUsageLogic.classifyFailure(null, 429))
        assertEquals(MenuFailureKind.OTHER, AiUsageLogic.classifyFailure("RATE_LIMITED", 429))
        assertEquals(MenuFailureKind.OTHER, AiUsageLogic.classifyFailure(null, 500))
    }

    @Test
    fun `parses free quota error envelope details`() {
        val body = """
            {"error": {"code": "AI_FREE_QUOTA_EXHAUSTED",
              "message": "오늘 사용할 수 있는 무료 AI 사용량을 모두 사용했습니다.",
              "request_id": "a1b2c3d4e5f6",
              "details": {"exhausted_buckets": ["openai_bulk", "gemini_free"], "strict_free_tier_guard": true,
                          "provider_preference": "auto", "resets_at": "2026-12-09T00:00:00Z", "quota_consumed": false}}}
        """.trimIndent()
        val notice = AiUsageLogic.parseFreeQuotaError(body)!!
        assertEquals("오늘 사용할 수 있는 무료 AI 사용량을 모두 사용했습니다.", notice.message)
        assertEquals("2026-12-09T00:00:00Z", notice.resetsAt)
        assertEquals(listOf("openai_bulk", "gemini_free"), notice.exhaustedBuckets)
        assertEquals("auto", notice.providerPreference)

        assertNull(AiUsageLogic.parseFreeQuotaError("""{"error": {"code": "AI_DAILY_LIMIT_REACHED"}}"""))
        assertNull(AiUsageLogic.parseFreeQuotaError("not json"))
        assertNull(AiUsageLogic.parseFreeQuotaError(null))
    }

    @Test
    fun `async FAILED notice is completed from latest quotas`() {
        val quotas = listOf(
            bucket("openai_bulk", status = "EXHAUSTED", resetsAt = "2026-12-09T00:00:00Z"),
            bucket("openai_premium", status = "EXHAUSTED", resetsAt = "2026-12-09T00:00:00Z"),
            bucket("gemini_free", status = "EXHAUSTED", resetsAt = "2026-12-08T08:00:00Z"),
        )
        val notice = AiUsageLogic.buildFreeQuotaNotice(null, "실행 중 무료 한도 소진", quotas)
        assertEquals("실행 중 무료 한도 소진", notice.message)
        assertEquals("2026-12-08T08:00:00Z", notice.resetsAt)
        assertEquals(listOf("openai_bulk", "openai_premium", "gemini_free"), notice.exhaustedBuckets)
    }

    @Test
    fun `parsed error details take precedence over quotas`() {
        val parsed = AiUsageLogic.parseFreeQuotaError(
            """{"error": {"code": "AI_FREE_QUOTA_EXHAUSTED", "message": "m",
                "details": {"exhausted_buckets": ["openai_bulk"], "resets_at": "2026-12-09T00:00:00Z"}}}""",
        )
        val notice = AiUsageLogic.buildFreeQuotaNotice(parsed, "fallback", listOf(bucket("gemini_free", status = "EXHAUSTED")))
        assertEquals("m", notice.message)
        assertEquals("2026-12-09T00:00:00Z", notice.resetsAt)
        assertEquals(listOf("openai_bulk"), notice.exhaustedBuckets)
    }

    @Test
    fun `alternatives exclude current and unusable preferences`() {
        val quotas = listOf(
            bucket("openai_bulk", status = "EXHAUSTED"),
            bucket("openai_premium", status = "LOW"),
            bucket("gemini_free", status = "AVAILABLE"),
        )
        assertEquals(
            listOf(AiProviderPreference.GEMINI_FREE, AiProviderPreference.BALANCED_PREMIUM),
            AiUsageLogic.alternativePreferences(AiProviderPreference.AUTO, quotas),
        )
        assertTrue(AiUsageLogic.alternativePreferences(AiProviderPreference.AUTO, emptyList()).isEmpty())
    }

    // --- 잔여량 포맷 ---------------------------------------------------------

    @Test
    fun `token progress text matches dashboard format`() {
        assertEquals("184,320 / 2,000,000 토큰 · 9.2%", AiUsageLogic.tokenProgressText(bucket("openai_bulk")))
        assertEquals("0.0%", AiUsageLogic.formatPercent(-3.0))
        assertEquals("100.0%", AiUsageLogic.formatPercent(120.0))
    }

    @Test
    fun `request and search lines are hidden when limits are null or zero`() {
        val bulk = bucket("openai_bulk", requestLimit = null, searchLimit = 0)
        assertNull(AiUsageLogic.requestProgressText(bulk))
        assertNull(AiUsageLogic.searchProgressText(bulk))

        val gemini = bucket("gemini_free", requestLimit = 20, requestsUsed = 6, searchLimit = 20, searchesUsed = 4)
        assertEquals("요청 6 / 20회 · 14회 남음", AiUsageLogic.requestProgressText(gemini))
        assertEquals("웹검색 4 / 20회 · 16회 남음", AiUsageLogic.searchProgressText(gemini))
    }

    @Test
    fun `progress fraction is clamped and safe for zero limits`() {
        assertEquals(0.5f, AiUsageLogic.progressFraction(50, 100), 0.0001f)
        assertEquals(1f, AiUsageLogic.progressFraction(150, 100), 0.0001f)
        assertEquals(0f, AiUsageLogic.progressFraction(10, 0), 0.0001f)
        assertEquals(0f, AiUsageLogic.progressFraction(10, null), 0.0001f)
    }

    @Test
    fun `remaining tokens short label`() {
        assertEquals("181만 토큰 남음", AiUsageLogic.remainingTokensShort(1_815_680))
        assertEquals("9,999 토큰 남음", AiUsageLogic.remainingTokensShort(9_999))
    }

    @Test
    fun `usage summary line lists tokens searches and models`() {
        val summary = AiUsageSummary(
            totalTokens = 21_480,
            inputTokens = 16_920,
            outputTokens = 4_560,
            searchCalls = 2,
            modelsUsed = listOf("gemini-3.8-flash", "gpt-5.6-luna"),
            breakdown = listOf(AiUsageBreakdown("gemini_free", "gemini-3.8-flash", "RECIPE_RESEARCH", 2, 3820, 1210, 5030, 2)),
        )
        assertEquals(
            "21,480 토큰 · 검색 2회 · gemini-3.8-flash, gpt-5.6-luna",
            AiUsageLogic.usageSummaryLine(summary),
        )
        assertNull(AiUsageLogic.usageSummaryLine(AiUsageSummary()))
        assertNull(AiUsageLogic.usageSummaryLine(null))
        assertEquals("레시피 검색", AiUsageLogic.taskRoleLabel("RECIPE_RESEARCH"))
        assertEquals("최종 추천 생성", AiUsageLogic.taskRoleLabel("SYNTHESIS"))
    }

    @Test
    fun `reset time is converted to KST relative label`() {
        val now = Instant.parse("2026-12-08T11:00:00Z") // KST 12월 8일 오후 8:00
        assertEquals("오늘 오후 10:00 초기화", AiUsageLogic.formatResetKst("2026-12-08T13:00:00Z", now))
        assertEquals("내일 오전 9:00 초기화", AiUsageLogic.formatResetKst("2026-12-09T00:00:00Z", now))
        assertEquals("12월 10일 오후 5:00 초기화", AiUsageLogic.formatResetKst("2026-12-10T08:00:00Z", now))
        assertEquals("내일 오전 9:00 초기화", AiUsageLogic.formatResetKst("2026-12-09T00:00:00+00:00", now))
        assertNull(AiUsageLogic.formatResetKst(null, now))
        assertNull(AiUsageLogic.formatResetKst("garbage", now))
    }

    @Test
    fun `bucket role labels and unconfigured guide`() {
        assertEquals("대량 작업 버킷", AiUsageLogic.bucketRoleLabel("openai_bulk"))
        assertEquals("최소 사용 보호 버킷", AiUsageLogic.bucketRoleLabel("openai_premium"))
        assertEquals("Gemini 무료 API 버킷", AiUsageLogic.bucketRoleLabel("gemini_free"))
        assertTrue(AiUsageLogic.unconfiguredGuide("gemini_free").contains("Gemini API 키"))
        assertTrue(AiUsageLogic.unconfiguredGuide("openai_bulk").contains("OpenAI API 키"))
    }
}
