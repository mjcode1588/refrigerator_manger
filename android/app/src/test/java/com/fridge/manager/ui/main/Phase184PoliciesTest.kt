package com.fridge.manager.ui.main

import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase184PoliciesTest {
    @Test
    fun `foreground refresh runs when connected and not too often`() {
        assertTrue(ForegroundRefresh.shouldRefresh(null, 1_000L, connected = true))
        assertFalse(ForegroundRefresh.shouldRefresh(null, 1_000L, connected = false))
        assertFalse(ForegroundRefresh.shouldRefresh(1_000L, 30_999L, connected = true))
        assertTrue(ForegroundRefresh.shouldRefresh(1_000L, 31_000L, connected = true))
        // 시계가 뒤로 가도 영영 막히지 않는다
        assertTrue(ForegroundRefresh.shouldRefresh(50_000L, 1_000L, connected = true))
    }

    @Test
    fun `queued check is retried only while the device says it is online`() {
        assertTrue(PendingCheckRetry.shouldSchedule(online = true, alreadyScheduled = false))
        assertFalse(PendingCheckRetry.shouldSchedule(online = true, alreadyScheduled = true))
        assertFalse(PendingCheckRetry.shouldSchedule(online = false, alreadyScheduled = false))
        assertEquals(4, PendingCheckRetry.DELAYS_MS.size)
        assertEquals(PendingCheckRetry.DELAYS_MS.sorted(), PendingCheckRetry.DELAYS_MS)
    }

    @Test
    fun `move to fridge resyncs when the list was stale`() {
        assertTrue(InventoryMoveRecovery.shouldSync(null, "SHOPPING_ITEM_NOT_FOUND"))
        assertTrue(InventoryMoveRecovery.shouldSync(null, "LOCATION_NOT_FOUND"))
        assertTrue(InventoryMoveRecovery.shouldSync(SocketTimeoutException(), null))
        assertFalse(InventoryMoveRecovery.shouldSync(null, "MERGE_UNIT_MISMATCH"))
        assertEquals(InventoryMoveRecovery.ITEM_GONE_MESSAGE, InventoryMoveRecovery.staleMessage("SHOPPING_ITEM_NOT_FOUND"))
        assertEquals(InventoryMoveRecovery.LOCATION_GONE_MESSAGE, InventoryMoveRecovery.staleMessage("LOCATION_NOT_FOUND"))
        assertNull(InventoryMoveRecovery.staleMessage("SHOPPING_ITEM_ALREADY_MOVED"))
        // 없는 품목은 `이미 넣음`으로 세지 않는다(지운 것일 수도 있다)
        assertFalse(InventoryMoveRecovery.isAlreadyMoved(404, "SHOPPING_ITEM_NOT_FOUND"))
    }
}
