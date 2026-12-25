package com.fridge.manager.ui.main

import com.fridge.manager.domain.menu.AiUsageLogic
import com.fridge.manager.domain.model.AiQuotaBucket
import java.time.Instant
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 104 — 활동 기록 KST 날짜, 무료 AI 초기화 시각(설정됨·소진 칸), 자정 뒤 AI 메뉴 상태 다시 불러오기. */
class Phase104PoliciesTest {

    private fun bucket(name: String, configured: Boolean, status: String, resetsAt: String?) = AiQuotaBucket(
        bucket = name,
        label = name,
        modelName = name,
        configured = configured,
        tokenLimit = if (configured) 1_000 else 0,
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

    @Test
    fun activityLogDateUsesKstDate() {
        // 2026-12-14 23:30 UTC = 2026-12-15 08:30 KST → 전날로 보이지 않는다
        assertEquals("2026-12-15", ActivityLogDate.label("2026-12-14T23:30:00Z"))
        assertEquals("2026-12-15", ActivityLogDate.label("2026-12-14T23:30:00.123456Z"))
        // 15:00 UTC 이전은 같은 날
        assertEquals("2026-12-14", ActivityLogDate.label("2026-12-14T14:59:59Z"))
        // 시간대 없는 문자열은 UTC 로 본다
        assertEquals("2026-12-15", ActivityLogDate.label("2026-12-14T15:00:00"))
    }

    /** Phase 221 */
    @Test
    fun activityLogLabelShowsTimeForTodayAndYesterday() {
        // 지금: 2026-12-15 12:00 KST
        val now = java.time.Instant.parse("2026-12-15T03:00:00Z")
        assertEquals("오늘 오전 8:30", ActivityLogDate.labelWithTime("2026-12-14T23:30:00Z", now))
        assertEquals("어제 오후 7:40", ActivityLogDate.labelWithTime("2026-12-14T10:40:00Z", now))
        assertEquals("12월 10일", ActivityLogDate.labelWithTime("2026-12-10T01:00:00Z", now))
        assertEquals("2025-12-20", ActivityLogDate.labelWithTime("2025-12-20T01:00:00Z", now))
        assertEquals("2026-12-14", ActivityLogDate.labelWithTime("2026-12-14 broken", now))
    }

    @Test
    fun activityLogDateFallsBackToFirstTenChars() {
        assertEquals("2026-12-14", ActivityLogDate.label("2026-12-14 broken"))
        assertEquals("", ActivityLogDate.label(""))
    }

    @Test
    fun noFreeAiResetIgnoresUnconfiguredBuckets() {
        val quotas = listOf(
            bucket("openai_bulk", configured = false, status = "UNCONFIGURED", resetsAt = "2026-12-16T00:00:00Z"),
            bucket("gemini_flash", configured = true, status = "EXHAUSTED", resetsAt = "2026-12-15T08:00:00Z"),
        )
        val now = Instant.parse("2026-12-15T03:00:00Z") // 12:00 KST
        val reset = NoFreeAiReset.resetAt(quotas)
        assertEquals("2026-12-15T08:00:00Z", reset)
        assertEquals("오늘 오후 5:00 초기화", AiUsageLogic.formatResetKst(reset, now))
        // 예전 방식(전체 최솟값)이면 설정 안 된 OpenAI 의 09:00 KST 가 나왔다
        val openAiEarlier = listOf(
            bucket("openai_bulk", configured = false, status = "UNCONFIGURED", resetsAt = "2026-12-15T00:00:00Z"),
            bucket("gemini_flash", configured = true, status = "EXHAUSTED", resetsAt = "2026-12-15T08:00:00Z"),
        )
        assertEquals("2026-12-15T08:00:00Z", NoFreeAiReset.resetAt(openAiEarlier))
    }

    @Test
    fun noFreeAiResetPicksEarliestExhaustedAndIgnoresAvailable() {
        val quotas = listOf(
            bucket("gemini_flash", configured = true, status = "exhausted", resetsAt = "2026-12-15T10:00:00Z"),
            bucket("groq", configured = true, status = "EXHAUSTED", resetsAt = "2026-12-15T09:00:00Z"),
            bucket("gemini_pro", configured = true, status = "AVAILABLE", resetsAt = "2026-12-15T01:00:00Z"),
        )
        assertEquals("2026-12-15T09:00:00Z", NoFreeAiReset.resetAt(quotas))
    }

    @Test
    fun noFreeAiResetFallsBackToAllBucketsWhenNoneExhausted() {
        val quotas = listOf(
            bucket("openai_bulk", configured = false, status = "UNCONFIGURED", resetsAt = "2026-12-15T00:00:00Z"),
            bucket("gemini_flash", configured = true, status = "AVAILABLE", resetsAt = "2026-12-15T08:00:00Z"),
            bucket("groq", configured = true, status = "EXHAUSTED", resetsAt = null),
        )
        assertEquals("2026-12-15T00:00:00Z", NoFreeAiReset.resetAt(quotas))
        assertEquals(null, NoFreeAiReset.resetAt(emptyList()))
    }

    @Test
    fun dayReloadLoadsCurrentHouseholdAndSkipsWithoutHousehold(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val loaded = Collections.synchronizedList(mutableListOf<Long>())
            val reload = AiMenuStatusDayReload()

            assertTrue(reload.launchIn(scope, { null }, { loaded += it }))
            withTimeout(5_000) { while (reload.isLoading) delay(10) }
            assertEquals(emptyList<Long>(), loaded.toList())

            assertTrue(reload.launchIn(scope, { 7L }, { loaded += it }))
            withTimeout(5_000) { while (reload.isLoading) delay(10) }
            assertEquals(listOf(7L), loaded.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun dayReloadDoesNotOverlap(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val calls = Collections.synchronizedList(mutableListOf<Long>())
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val reload = AiMenuStatusDayReload()

            assertTrue(
                reload.launchIn(scope, { 3L }) {
                    calls += it
                    started.complete(Unit)
                    release.await()
                },
            )
            withTimeout(5_000) { started.await() }
            assertFalse("불러오는 중에는 겹쳐 부르지 않는다", reload.launchIn(scope, { 3L }) { calls += it })

            release.complete(Unit)
            withTimeout(5_000) { while (reload.isLoading) delay(10) }
            assertTrue("끝나면 다시 부를 수 있다", reload.launchIn(scope, { 3L }) { calls += it })
            withTimeout(5_000) { while (reload.isLoading) delay(10) }
            assertEquals(listOf(3L, 3L), calls.toList())
        } finally {
            scope.cancel()
        }
    }
}
