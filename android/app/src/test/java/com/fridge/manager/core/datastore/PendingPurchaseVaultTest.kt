package com.fridge.manager.core.datastore

import com.fridge.manager.core.database.ShoppingItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 64 — 세션 만료 시 보내지 못한 장보기 체크 보관함 (순수 JVM) */
class PendingPurchaseVaultTest {

    private val store = InMemoryVaultStore()
    private val vault = PendingPurchaseVault(store)

    private fun row(id: Long, householdId: Long = 1, pending: Boolean? = true) = ShoppingItemEntity(
        id = id,
        householdId = householdId,
        name = "품목$id",
        category = "DAIRY",
        quantity = 1.0,
        unit = "개",
        memo = null,
        isPurchased = pending ?: false,
        purchasedBy = null,
        purchasedByNickname = null,
        purchasedAt = if (pending == true) "2026-12-14T01:00:00Z" else null,
        createdBy = 1,
        createdAt = "2026-12-14T00:00:00Z",
        updatedAt = "2026-12-14T00:00:00Z",
        pendingPurchased = pending,
    )

    @Test
    fun sameUserGetsStashedRowsBackUnchanged() {
        vault.recordSessionUser(7)
        val pending = row(5, householdId = 2, pending = false)

        assertEquals(1, vault.stash(listOf(pending)))

        assertEquals(listOf(pending), vault.pendingFor(7).map { it.toEntity() })
    }

    @Test
    fun onlyRowsWithPendingChecksAreStashed() {
        vault.recordSessionUser(7)

        assertEquals(1, vault.stash(listOf(row(5), row(6, pending = null))))

        assertEquals(listOf(5L), vault.pendingFor(7).map { it.id })
    }

    @Test
    fun differentUserLoginDiscardsStash() {
        vault.recordSessionUser(7)
        vault.stash(listOf(row(5)))

        assertTrue(vault.pendingFor(8).isEmpty())
        assertEquals(0, vault.storedCount())
        // 원래 사용자가 나중에 로그인해도 돌아오지 않는다
        assertTrue(vault.pendingFor(7).isEmpty())
    }

    @Test
    fun unknownOwnerIsNeverReturned() {
        vault.stash(listOf(row(5)))

        assertEquals(1, vault.storedCount())
        assertTrue(vault.pendingFor(7).isEmpty())
        assertEquals(0, vault.storedCount())
    }

    @Test
    fun discardStashKeepsSessionUser() {
        vault.recordSessionUser(7)
        vault.stash(listOf(row(5)))

        vault.discardStash()

        assertEquals(0, vault.storedCount())
        assertEquals(7L, vault.sessionUserId())
    }

    @Test
    fun repeatedExpiryOfSameUserMergesAndNewerValueWins() {
        vault.recordSessionUser(7)
        vault.stash(listOf(row(5, pending = true), row(6)))

        vault.stash(listOf(row(5, pending = false), row(9)))

        val items = vault.pendingFor(7).associateBy { it.id }
        assertEquals(setOf(5L, 6L, 9L), items.keys)
        assertFalse(items.getValue(5).pendingPurchased)
    }

    @Test
    fun stashFromAnotherUserReplacesOldOwnersRows() {
        vault.recordSessionUser(7)
        vault.stash(listOf(row(5)))
        vault.recordSessionUser(8)

        vault.stash(listOf(row(6)))

        assertTrue(vault.pendingFor(7).isEmpty())
    }

    @Test
    fun emptyStashLeavesExistingContent() {
        vault.recordSessionUser(7)
        vault.stash(listOf(row(5)))

        assertEquals(0, vault.stash(emptyList()))

        assertEquals(1, vault.storedCount())
    }

    @Test
    fun clearRemovesStashAndSessionUser() {
        vault.recordSessionUser(7)
        vault.stash(listOf(row(5)))

        vault.clear()

        assertEquals(0, vault.storedCount())
        assertNull(vault.sessionUserId())
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun corruptContentIsDropped() {
        vault.recordSessionUser(7)
        store.values["pending_purchases"] = "{not json"

        assertEquals(0, vault.storedCount())
        assertTrue(vault.pendingFor(7).isEmpty())
        assertNull(store.values["pending_purchases"])
    }
}
