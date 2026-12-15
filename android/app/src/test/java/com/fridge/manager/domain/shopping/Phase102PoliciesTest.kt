package com.fridge.manager.domain.shopping

import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 102 — 대기 체크 실패 처리·끝난 품목 캐시·보낼 가구 목록 규칙. */
class Phase102PoliciesTest {

    private val httpError = IllegalStateException("http")

    @Test
    fun networkErrorStopsFlush() {
        assertEquals(PendingPurchaseFailureAction.STOP, PendingPurchaseFlushPolicy.onFailure(IOException("x"), null))
        assertEquals(
            PendingPurchaseFailureAction.STOP,
            PendingPurchaseFlushPolicy.onFailure(SocketTimeoutException("timeout"), null),
        )
    }

    @Test
    fun goneAndPermanentRejectionsAreResolvedLocally() {
        assertEquals(PendingPurchaseFailureAction.DROP_ITEM, PendingPurchaseFlushPolicy.onFailure(httpError, 404))
        for (code in listOf(400, 403, 409, 422)) {
            assertEquals(
                "HTTP $code",
                PendingPurchaseFailureAction.CLEAR_PENDING,
                PendingPurchaseFlushPolicy.onFailure(httpError, code),
            )
        }
    }

    @Test
    fun otherRejectionsKeepPendingAndContinue() {
        for (code in listOf(401, 429, 500, 502, 503)) {
            assertEquals(
                "HTTP $code",
                PendingPurchaseFailureAction.KEEP_PENDING,
                PendingPurchaseFlushPolicy.onFailure(httpError, code),
            )
        }
        // 응답 해석 실패 등 HTTP·연결 문제가 아닌 오류도 대기를 남긴다
        assertEquals(
            PendingPurchaseFailureAction.KEEP_PENDING,
            PendingPurchaseFlushPolicy.onFailure(IllegalArgumentException("parse"), null),
        )
    }

    @Test
    fun onlyActiveItemsStayInCache() {
        assertTrue(ItemCachePolicy.keepInCache("ACTIVE"))
        assertFalse(ItemCachePolicy.keepInCache("CONSUMED"))
        assertFalse(ItemCachePolicy.keepInCache("DISCARDED"))
    }

    @Test
    fun everyHouseholdWithPendingChecksIsFlushedOnce() {
        assertEquals(listOf(1L, 2L, 7L), PendingPurchaseHouseholds.toFlush(listOf(7L, 1L, 1L, 2L, 7L)))
        assertEquals(emptyList<Long>(), PendingPurchaseHouseholds.toFlush(emptyList()))
    }
}
