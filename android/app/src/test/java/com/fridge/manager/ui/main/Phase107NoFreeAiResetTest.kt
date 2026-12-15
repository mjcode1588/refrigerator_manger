package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.AiQuotaBucket
import org.junit.Assert.assertEquals
import org.junit.Test

/** Phase 107 — 한도 0 으로 끈 AI 칸은 무료 AI 없음 안내의 초기화 시각 후보가 아니다. */
class Phase107NoFreeAiResetTest {

    private fun bucket(name: String, tokenLimit: Long, status: String, resetsAt: String?) = AiQuotaBucket(
        bucket = name,
        label = name,
        modelName = name,
        configured = true,
        tokenLimit = tokenLimit,
        tokensUsed = 0,
        tokensRemaining = 0,
        tokenUsagePercent = 0.0,
        requestLimit = null,
        requestsUsed = 0,
        requestsRemaining = null,
        searchLimit = 0,
        searchesUsed = 0,
        searchesRemaining = 0,
        status = status,
        resetsAt = resetsAt,
    )

    /** 한도 0 으로 끈 칸은 서버가 EXHAUSTED 로 보내도 초기화 시각 후보가 아니다(서버 earliest_usable_reset 과 같음) */
    @Test
    fun noFreeAiResetIgnoresZeroLimitBuckets() {
        val quotas = listOf(
            bucket("gemini_pro", tokenLimit = 0, status = "EXHAUSTED", resetsAt = "2026-12-15T01:00:00Z"),
            bucket("gemini_flash", tokenLimit = 1_000, status = "EXHAUSTED", resetsAt = "2026-12-15T08:00:00Z"),
        )
        assertEquals("2026-12-15T08:00:00Z", NoFreeAiReset.resetAt(quotas))
        // 한도 있는 소진 칸이 없으면 예전처럼 전체 중 최솟값
        val onlyZero = listOf(
            bucket("gemini_pro", tokenLimit = 0, status = "EXHAUSTED", resetsAt = "2026-12-15T01:00:00Z"),
            bucket("groq", tokenLimit = 1_000, status = "AVAILABLE", resetsAt = "2026-12-15T03:00:00Z"),
        )
        assertEquals("2026-12-15T01:00:00Z", NoFreeAiReset.resetAt(onlyZero))
    }
}
