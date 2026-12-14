package com.fridge.manager.core.coroutines

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Phase 53: 가구 전환·로그아웃으로 취소된 작업이 오류로 처리되지 않는지 확인한다. */
@OptIn(ExperimentalCoroutinesApi::class)
class RunCatchingCancellableTest {

    @Test
    fun success_and_ordinaryFailure_behaveLikeRunCatching() {
        assertEquals(3, runCatchingCancellable { 1 + 2 }.getOrNull())
        val failure = runCatchingCancellable { error("boom") }
        assertTrue(failure.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun cancellationException_isRethrown() {
        try {
            runCatchingCancellable { throw CancellationException("cancelled") }
            fail("CancellationException must be rethrown")
        } catch (expected: CancellationException) {
            assertEquals("cancelled", expected.message)
        }
    }

    @Test
    fun innerWithTimeout_isReportedAsFailure() = runTest {
        val result = runCatchingCancellable {
            withTimeout(100L) { delay(1_000L) }
        }
        assertTrue(result.exceptionOrNull() is TimeoutCancellationException)
    }

    @Test
    fun cancelledPollingJob_doesNotRunOnFailure() = runTest {
        var failureHandled = false
        var finallyRan = false
        // MainViewModel.generateMenuRecommendation 의 폴링 구조와 같은 모양
        val job = launch {
            try {
                runCatchingCancellable {
                    repeat(60) { delay(2_000L) }
                }.onFailure { failureHandled = true }
            } finally {
                finallyRan = true
            }
        }
        advanceTimeBy(5_000L)
        runCurrent()
        job.cancel()
        job.join()

        assertFalse("취소는 실패로 처리하지 않는다", failureHandled)
        assertTrue(finallyRan)
    }

    @Test
    fun standardRunCatching_wouldHaveTreatedCancellationAsFailure() = runTest {
        // 회귀 기준: 표준 runCatching 은 취소를 실패로 삼켰다
        var failureHandled = false
        val job = launch {
            runCatching { delay(10_000L) }.onFailure { failureHandled = true }
        }
        runCurrent()
        job.cancel()
        job.join()
        assertTrue(failureHandled)
    }
}
