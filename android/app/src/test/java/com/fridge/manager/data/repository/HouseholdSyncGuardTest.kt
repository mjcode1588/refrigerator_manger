package com.fridge.manager.data.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 69 — 가구별 변경 번호(순수 JVM).
 * 계약: 목록 요청을 보낸 뒤 변경이 끝나면 늦게 도착한 응답으로 캐시를 바꾸지 않는다.
 */
class HouseholdSyncGuardTest {

    /** 캐시 흉내: 품목 id → 수량 */
    private val cache = mutableMapOf(1L to 3.0)

    /** 저장소의 syncItems 와 같은 순서: 번호 읽기 → 요청(응답 대기) → 번호가 같을 때만 교체 */
    private suspend fun sync(guard: HouseholdSyncGuard, hh: Long, response: CompletableDeferred<Map<Long, Double>>): Boolean {
        val seen = guard.epoch(hh)
        val remote = response.await()
        return guard.replaceIfUnchanged(hh, seen) {
            cache.clear()
            cache.putAll(remote)
        }
    }

    @Test
    fun staleResponseAfterMutationIsDiscarded() = runTest {
        val guard = HouseholdSyncGuard()
        val staleGet = CompletableDeferred<Map<Long, Double>>()
        val refresh = async { sync(guard, 1L, staleGet) }
        testScheduler.runCurrent() // 요청을 보낸 상태에서 응답을 붙잡아 둔다

        // 그 사이 소비가 끝나 서버 응답을 캐시에 반영
        guard.write(1L) { cache[1L] = 1.0 }

        staleGet.complete(mapOf(1L to 3.0))
        assertFalse(refresh.await())
        assertEquals(1.0, cache.getValue(1L), 0.0)
    }

    @Test
    fun responseWithoutInterveningMutationReplaces() = runTest {
        val guard = HouseholdSyncGuard()
        guard.write(1L) { cache[1L] = 2.0 } // 요청 전에 끝난 변경은 상관없다
        val get = CompletableDeferred(mapOf(1L to 5.0, 2L to 1.0))
        assertTrue(sync(guard, 1L, get))
        assertEquals(mapOf(1L to 5.0, 2L to 1.0), cache)
    }

    @Test
    fun otherHouseholdMutationDoesNotBlockSync() = runTest {
        val guard = HouseholdSyncGuard()
        val get = CompletableDeferred<Map<Long, Double>>()
        val refresh = async { sync(guard, 1L, get) }
        testScheduler.runCurrent()
        guard.bump(2L)
        get.complete(mapOf(1L to 4.0))
        assertTrue(refresh.await())
        assertEquals(4.0, cache.getValue(1L), 0.0)
    }

    @Test
    fun failedRoomWriteStillInvalidatesInFlightResponse() = runTest {
        val guard = HouseholdSyncGuard()
        val seen = guard.epoch(1L)
        runCatching { guard.write(1L) { error("disk full") } }
        assertFalse(guard.replaceIfUnchanged(1L, seen) { cache.clear() })
        assertEquals(3.0, cache.getValue(1L), 0.0)
    }
}
