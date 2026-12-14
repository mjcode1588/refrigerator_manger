package com.fridge.manager.core.datastore

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 64 — 세션 만료 신호가 구독자 없이도 남고, 한 번만 처리되는지 (순수 JVM) */
class SessionEventsTest {

    @Test
    fun startsWithoutPendingExpiry() {
        val events = SessionEvents()

        assertFalse(events.expiredPending.value)
        assertFalse(events.consumeExpired())
    }

    @Test
    fun expiryWithoutCollectorStaysUntilConsumed() {
        val events = SessionEvents()

        events.notifyExpired()

        assertTrue(events.expiredPending.value)
        assertTrue(events.consumeExpired())
        assertFalse(events.expiredPending.value)
    }

    @Test
    fun consumedExpiryDoesNotFireAgain() {
        val events = SessionEvents()
        events.notifyExpired()
        events.consumeExpired()

        assertFalse(events.consumeExpired())
    }

    @Test
    fun repeatedExpiryBeforeHandlingIsHandledOnce() {
        val events = SessionEvents()
        events.notifyExpired()
        events.notifyExpired()

        assertTrue(events.consumeExpired())
        assertFalse(events.consumeExpired())
    }

    @Test
    fun newExpiryAfterHandlingIsReportedAgain() {
        val events = SessionEvents()
        events.notifyExpired()
        events.consumeExpired()

        events.notifyExpired()

        assertTrue(events.consumeExpired())
    }
}
