package com.fridge.manager.ui.main

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Phase 72: 두 번 눌러 생기는 중복 방지, 가구 전환 뒤 늦은 결과 거르기, KST 기본 날짜. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActionGuardsTest {

    @Test
    fun `in-flight flag rejects second start until finished`() {
        val flag = InFlightFlag()
        assertFalse(flag.active.value)
        assertTrue(flag.tryStart())
        assertTrue(flag.active.value)
        assertFalse(flag.tryStart())
        flag.finish()
        assertFalse(flag.active.value)
        assertTrue(flag.tryStart())
    }

    @Test
    fun `double tap while request is pending runs the action once`() = runTest {
        val flag = InFlightFlag()
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        fun tap() = async {
            if (!flag.tryStart()) return@async
            try {
                calls++
                gate.await()
            } finally {
                flag.finish()
            }
        }
        val first = tap()
        runCurrent()
        val second = tap()
        runCurrent()
        gate.complete(Unit)
        first.await()
        second.await()
        assertEquals(1, calls)
        assertFalse(flag.active.value)
    }

    @Test
    fun `household check passes only for the current household`() = runTest {
        var current: Long? = 1L
        val check = CurrentHouseholdCheck { current }
        assertTrue(check.isCurrent(1L))
        current = 2L
        assertFalse(check.isCurrent(1L))
        current = null
        assertFalse(check.isCurrent(1L))
    }

    @Test
    fun `late result of household A is dropped after switching to B`() = runTest {
        var current: Long? = 1L
        val check = CurrentHouseholdCheck { current }
        var shown: String? = null
        val response = CompletableDeferred<String>()
        val job = async {
            val startedIn = current!!
            val code = response.await()
            check.ifCurrent(startedIn) { shown = code }
        }
        runCurrent()
        current = 2L // 응답을 기다리는 동안 가구 전환
        response.complete("A-INVITE")
        assertFalse(job.await())
        assertNull(shown)
    }

    @Test
    fun `result is applied when household did not change`() = runTest {
        val check = CurrentHouseholdCheck { 7L }
        var shown: String? = null
        assertTrue(check.ifCurrent(7L) { shown = "ok" })
        assertEquals("ok", shown)
    }

    @Test
    fun `default expiry date uses KST even when UTC is still the previous day`() {
        // 2026-12-15 16:00 UTC = 2026-12-16 01:00 KST
        val clock = Clock.fixed(Instant.parse("2026-12-15T16:00:00Z"), ZoneOffset.UTC)
        assertEquals(LocalDate.of(2026, 12, 16), kstDate(clock))
        val draft = AddItemDraftState(today = { kstDate(clock) })
        assertEquals("2026-12-23", draft.expiryDate)
    }
}
