package com.fridge.manager.domain.shopping

import com.fridge.manager.domain.model.ShoppingItem
import org.junit.Assert.assertEquals
import org.junit.Test

/** Phase 82 — `냉장고에 넣기` 시트는 열 때 본 구매 완료 항목만 보낸다. */
class MoveToInventorySnapshotTest {

    private fun item(id: Long, purchased: Boolean) = ShoppingItem(
        id = id, householdId = 1, name = "품목$id", category = "ETC", quantity = 1.0, unit = "개",
        memo = null, isPurchased = purchased, purchasedBy = null, purchasedByNickname = null,
        purchasedAt = null, createdBy = 1, createdAt = "", updatedAt = "",
    )

    @Test
    fun snapshotKeepsOnlyPurchasedIdsInOrder() {
        val ids = MoveToInventorySnapshot.take(listOf(item(3, true), item(1, false), item(2, true)))
        assertEquals(listOf(3L, 2L), ids)
    }

    @Test
    fun itemsAddedAfterOpeningAreNotSent() {
        val snapshot = listOf(1L, 2L)
        val refreshed = listOf(item(1, true), item(2, true), item(9, true))
        assertEquals(listOf(1L, 2L), MoveToInventorySnapshot.itemsToMove(snapshot, refreshed).map { it.id })
    }

    @Test
    fun removedOrUncheckedItemsAreDropped() {
        val snapshot = listOf(1L, 2L, 3L)
        val refreshed = listOf(item(1, true), item(2, false))
        assertEquals(listOf(1L), MoveToInventorySnapshot.itemsToMove(snapshot, refreshed).map { it.id })
    }

    @Test
    fun followsSnapshotOrderAndUsesLatestRow() {
        val snapshot = listOf(2L, 1L)
        val refreshed = listOf(item(1, true), item(2, true).copy(quantity = 3.0))
        val result = MoveToInventorySnapshot.itemsToMove(snapshot, refreshed)
        assertEquals(listOf(2L, 1L), result.map { it.id })
        assertEquals(3.0, result.first().quantity, 0.0)
    }

    @Test
    fun emptyWhenEverythingIsGone() {
        assertEquals(emptyList<ShoppingItem>(), MoveToInventorySnapshot.itemsToMove(listOf(1L), emptyList()))
    }
}
