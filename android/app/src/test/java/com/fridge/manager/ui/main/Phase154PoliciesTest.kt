package com.fridge.manager.ui.main

import com.fridge.manager.core.network.RefreshRetryPolicy
import com.fridge.manager.core.network.TokenRefresher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 154: 되돌리기 알림 문구·규칙, 삭제 문구, 알림 작업 403 건너뛰기, 토큰 갱신 다시 시도 규칙. */
class Phase154PoliciesTest {

    @Test
    fun finishedKindFromServerStatus() {
        assertEquals(FinishedKind.CONSUMED, FinishedKind.fromStatus("CONSUMED"))
        assertEquals(FinishedKind.DISCARDED, FinishedKind.fromStatus("DISCARDED"))
        assertNull(FinishedKind.fromStatus("ACTIVE"))
        assertNull(FinishedKind.fromStatus(null))
    }

    @Test
    fun snackbarTextUsesKindAndParticle() {
        assertEquals("'우유'를 다 먹음으로 정리했어요", FinishedSnackbarText.of("우유", FinishedKind.CONSUMED))
        assertEquals("'우유'를 버렸어요", FinishedSnackbarText.of("우유", FinishedKind.DISCARDED))
        assertEquals("'김밥'을 버렸어요", FinishedSnackbarText.of("김밥", FinishedKind.DISCARDED))
        assertEquals("'milk'을 버렸어요", FinishedSnackbarText.of("milk", FinishedKind.DISCARDED))
        // Phase 143 문구와 같음(중복 없이 통합)
        assertEquals(ConsumedSnackbarText.of("두부"), FinishedSnackbarText.of("두부", FinishedKind.CONSUMED))
    }

    @Test
    fun undoPolicyConstants() {
        assertEquals("되돌리기", UndoFinishPolicy.ACTION_LABEL)
        assertEquals("장보기에 추가", UndoFinishPolicy.SHOPPING_LABEL)
        assertEquals("되돌리지 못했어요", UndoFinishPolicy.FAILED_MESSAGE)
        assertTrue(UndoFinishPolicy.UNDO_WINDOW_MS in 6_000L..10_000L)
    }

    @Test
    fun eachPromptGetsItsOwnRestoreKeyAndKeepsHousehold() {
        val item = com.fridge.manager.domain.model.FoodItem(
            id = 7,
            householdId = 3,
            locationId = 1,
            locationPath = "냉장고",
            name = "우유",
            category = "DAIRY",
            quantity = 1.0,
            unit = "개",
            expiryDate = null,
            expiryType = "USE_BY",
            dDay = null,
            expiryState = com.fridge.manager.domain.model.ExpiryState.NONE,
            status = "ACTIVE",
            memo = null,
            detailImageUrl = null,
            thumbImageUrl = null,
        )
        val a = FinishedItemPrompt(1, item, householdId = 3, kind = FinishedKind.CONSUMED)
        val b = FinishedItemPrompt(2, item, householdId = 3, kind = FinishedKind.CONSUMED)
        assertNotEquals(a.restoreKey, b.restoreKey)
        assertEquals(3L, a.householdId)
    }

    @Test
    fun deleteTexts() {
        assertEquals("잘못 등록했어요 · 삭제", ItemDeleteText.BUTTON)
        assertEquals("이 품목을 지울까요?", ItemDeleteText.CONFIRM_TITLE)
        assertEquals("통계에 남지 않아요.", ItemDeleteText.CONFIRM_BODY)
        assertEquals("삭제했어요", ItemDeleteText.SUCCESS_MESSAGE)
    }

    @Test
    fun expiryWorkerSkipsOnlyOnForbidden() {
        assertTrue(ExpirySyncSkip.shouldSkipNotifications(403))
        assertFalse(ExpirySyncSkip.shouldSkipNotifications(null))
        assertFalse(ExpirySyncSkip.shouldSkipNotifications(500))
        assertFalse(ExpirySyncSkip.shouldSkipNotifications(401))
        // Phase 205
        assertFalse(ExpirySyncSkip.householdChanged(startedFor = 3L, currentNow = 3L))
        assertTrue(ExpirySyncSkip.householdChanged(startedFor = 3L, currentNow = 4L))
        assertTrue(ExpirySyncSkip.householdChanged(startedFor = 3L, currentNow = null))
    }

    @Test
    fun refreshRetryTwiceWithShortBackoff() {
        assertEquals(listOf(300L, 1_000L), TokenRefresher.REFRESH_RETRY_DELAYS_MS)
        assertTrue(RefreshRetryPolicy.shouldRetry(0, 2))
        assertTrue(RefreshRetryPolicy.shouldRetry(1, 2))
        assertFalse(RefreshRetryPolicy.shouldRetry(2, 2))
        // 전체 기다림이 서버 유예 120초보다 훨씬 짧음
        assertTrue(TokenRefresher.REFRESH_RETRY_DELAYS_MS.sum() < 120_000L)
    }
}
