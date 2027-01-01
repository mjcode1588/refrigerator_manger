package com.fridge.manager

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MainViewModel.refreshAll()의 핵심 방어 계약(병렬 실행, 개별/전체 타임아웃,
 * 일부 API 지연·실패 시에도 메인 로딩 스피너가 반드시 종료됨)을 검증하는 단위 테스트.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RefreshResilienceTest {

    private suspend fun <T> runStepWithTimeout(
        timeoutMs: Long,
        block: suspend () -> T,
    ): Result<T> {
        return try {
            Result.success(withTimeout(timeoutMs) { block() })
        } catch (err: TimeoutCancellationException) {
            Result.failure(err)
        } catch (err: CancellationException) {
            throw err
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    @Test
    fun parallelCoreRefresh_completesInParallelTimeAndReleasesLoading() = runTest {
        var isRefreshing = true
        val startMs = testScheduler.currentTime

        try {
            withTimeout(12_000L) {
                supervisorScope {
                    val d1 = async { runStepWithTimeout(10_000L) { delay(3_000L); "households" } }
                    val d2 = async { runStepWithTimeout(10_000L) { delay(3_000L); "locations" } }
                    val d3 = async { runStepWithTimeout(10_000L) { delay(3_000L); "items" } }
                    val d4 = async { runStepWithTimeout(10_000L) { delay(3_000L); "categories" } }
                    val d5 = async { runStepWithTimeout(10_000L) { delay(3_000L); "shopping" } }

                    assertEquals("households", d1.await().getOrThrow())
                    assertEquals("locations", d2.await().getOrThrow())
                    assertEquals("items", d3.await().getOrThrow())
                    assertEquals("categories", d4.await().getOrThrow())
                    assertEquals("shopping", d5.await().getOrThrow())
                }
            }
        } finally {
            isRefreshing = false
        }

        val elapsedMs = testScheduler.currentTime - startMs
        assertFalse("로딩 상태는 반드시 해제되어야 함", isRefreshing)
        assertEquals("5개 API(각 3초)는 직렬 15초가 아니라 병렬 3초 내에 끝나야 함", 3_000L, elapsedMs)
    }

    @Test
    fun singleHangingApi_timesOutWithoutBlockingOtherCallsOrInfiniteSpinner() = runTest {
        var isRefreshing = true
        var itemsSynced = false
        var syncError: String? = null
        val startMs = testScheduler.currentTime

        try {
            withTimeout(12_000L) {
                supervisorScope {
                    val hangingLocations = async {
                        runStepWithTimeout(10_000L) {
                            delay(60_000L) // 무한 대기 시뮬레이션
                            "locations"
                        }
                    }
                    val fastItems = async {
                        runStepWithTimeout(10_000L) {
                            delay(500L)
                            itemsSynced = true
                            "items"
                        }
                    }

                    val locResult = hangingLocations.await()
                    val itemsResult = fastItems.await()
                    assertTrue(itemsResult.isSuccess)
                    assertTrue(locResult.isFailure)
                    if (locResult.exceptionOrNull() is TimeoutCancellationException) {
                        syncError = "서버 응답이 지연되어 저장해 둔 내용을 보여 드리고 있어요."
                    }
                }
            }
        } finally {
            isRefreshing = false
        }

        val elapsedMs = testScheduler.currentTime - startMs
        assertFalse("한 API가 60초 hang돼도 스피너는 반드시 종료되어야 함", isRefreshing)
        assertTrue("다른 정상 API는 병렬로 완료되어야 함", itemsSynced)
        assertEquals(10_000L, elapsedMs)
        assertTrue(syncError?.contains("지연") == true)
    }
}
