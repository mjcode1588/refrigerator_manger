package com.fridge.manager.domain.shopping

import org.junit.Assert.assertEquals
import org.junit.Test

/** Phase 55 — 로그아웃 전 남은 장보기 체크 건수에 따른 결정 (순수 JVM) */
class LogoutPendingDecisionTest {

    @Test
    fun noUnsentChecksProceedsImmediately() {
        assertEquals(LogoutPendingDecision.Proceed, LogoutPendingDecision.decide(0))
    }

    @Test
    fun negativeCountIsTreatedAsNone() {
        assertEquals(LogoutPendingDecision.Proceed, LogoutPendingDecision.decide(-1))
    }

    @Test
    fun unsentChecksRequireConfirmationWithCount() {
        assertEquals(LogoutPendingDecision.ConfirmDiscard(2), LogoutPendingDecision.decide(2))
    }

    @Test
    fun discardMessageShowsCount() {
        assertEquals(
            "보내지 못한 장보기 체크 3건이 있어요. 로그아웃하면 사라져요.",
            LogoutPendingDecision.discardMessage(3),
        )
    }
}
