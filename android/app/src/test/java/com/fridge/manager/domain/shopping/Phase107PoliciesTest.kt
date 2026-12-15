package com.fridge.manager.domain.shopping

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 107 — 장보기 체크 연타의 보낼 값·결과 맞추기 규칙([PurchaseToggleDecision]·[PurchaseToggleTracker]). */
class Phase107PoliciesTest {

    @Test
    fun nextPurchasedFollowsLatestLocalState() {
        // 앞선 탭이 기기에 체크해 두었으면 화면이 아직 미체크로 보여도 해제를 보낸다
        assertFalse(PurchaseToggleDecision.nextPurchased(localPurchased = true, shownPurchased = false))
        assertTrue(PurchaseToggleDecision.nextPurchased(localPurchased = false, shownPurchased = true))
        // 기기 행이 없으면 화면 값의 반대
        assertTrue(PurchaseToggleDecision.nextPurchased(localPurchased = null, shownPurchased = false))
    }

    /** 첫 요청이 거절돼도 두 번째 탭이 남긴 값은 덮어쓰지 않고, 두 번째도 거절되면 처음 상태로 */
    @Test
    fun rejectionRestoresOnlyForLatestTap() {
        val tracker = PurchaseToggleTracker<String>()
        val first = tracker.begin(5, "미체크")
        val second = tracker.begin(5, "체크(대기)")

        assertNull("더 나중 탭이 있으면 그대로", tracker.onRejected(5, first))
        assertEquals("마지막으로 서버가 받은 상태", "미체크", tracker.onRejected(5, second))
        assertEquals(0, tracker.activeCount())
    }

    /** 앞선 요청이 받아들여졌으면 최신 탭이 거절될 때 그 서버 값으로 되돌린다 */
    @Test
    fun rejectionAfterEarlierSuccessRestoresConfirmedValue() {
        val tracker = PurchaseToggleTracker<String>()
        val first = tracker.begin(5, "미체크")
        val second = tracker.begin(5, "체크(대기)")

        assertFalse("더 나중 탭이 있으면 응답을 쓰지 않는다", tracker.onSent(5, first, "서버:체크"))
        assertEquals("서버:체크", tracker.onRejected(5, second))
    }

    @Test
    fun latestSuccessIsAppliedAndOtherItemsAreSeparate() {
        val tracker = PurchaseToggleTracker<String>()
        val a = tracker.begin(5, "미체크")
        val b = tracker.begin(6, "미체크")
        assertEquals(2, tracker.activeCount())

        assertTrue(tracker.onSent(5, a, "서버:체크"))
        tracker.onLeft(6) // 연결 문제로 대기
        assertEquals(0, tracker.activeCount())
        assertNull("끝난 요청은 다시 되돌리지 않는다", tracker.onRejected(6, b))
    }

    @Test
    fun flushConfirmationUpdatesBaseline() {
        val tracker = PurchaseToggleTracker<String>()
        val tap = tracker.begin(5, "미체크")
        tracker.confirmedByFlush(5) { "서버:체크" }
        tracker.confirmedByFlush(9) { error("추적하지 않는 품목은 건드리지 않는다") }

        assertEquals("서버:체크", tracker.onRejected(5, tap))
    }
}
