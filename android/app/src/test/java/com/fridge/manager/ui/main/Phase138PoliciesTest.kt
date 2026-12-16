package com.fridge.manager.ui.main

import com.fridge.manager.core.di.AppModule
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.network.CreateShoppingItemRequest
import com.fridge.manager.core.network.NetworkErrorMessages
import com.fridge.manager.domain.model.MenuRecommendation
import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 138 — 중복 방지 키, 오프라인 막기, 품목 동작 진행·다시 시도, 냉장고에 넣기 복구, 삭제 404, AI 추천 이어 보기. */
class Phase138PoliciesTest {

    private fun counterKeys(): () -> String {
        var n = 0
        return { "key-${++n}" }
    }

    @Test
    fun holderReusesKeyForSameContentAndRenewsWhenChangedOrCleared() {
        val holder = IdempotencyKeyHolder(counterKeys())
        val a = IdempotencyKeys.fingerprint(CreateShoppingItemRequest(name = "우유"))
        val b = IdempotencyKeys.fingerprint(CreateShoppingItemRequest(name = "두유"))
        assertEquals("key-1", holder.keyFor(a))
        assertEquals("retry of the same submission", "key-1", holder.keyFor(a))
        assertEquals("edited content gets a new key", "key-2", holder.keyFor(b))
        holder.clear()
        assertEquals("after success a new submission gets a new key", "key-3", holder.keyFor(b))
    }

    @Test
    fun holderDropsKeyOnlyWhenServerSaysReused() {
        val holder = IdempotencyKeyHolder(counterKeys())
        val fp = IdempotencyKeys.fingerprint("x")
        holder.keyFor(fp)
        holder.onFailure(IdempotencyKeys.IN_PROGRESS)
        assertEquals("key-1", holder.currentKey())
        holder.onFailure(null)
        assertEquals("key-1", holder.currentKey())
        holder.onFailure(IdempotencyKeys.KEY_REUSED)
        assertNull(holder.currentKey())
    }

    @Test
    fun storeKeepsKeysPerScopeAndClearsOnSuccess() {
        val store = SubmissionKeyStore(counterKeys())
        val req = 1L to CreateShoppingItemRequest(name = "우유")
        val k1 = store.keyFor(SubmissionScopes.shoppingCreate(SaveKeys.SHOPPING_CREATE), req)
        val k2 = store.keyFor(SubmissionScopes.shoppingCreate(SaveKeys.SHOPPING_QUICK_ADD), req)
        assertNotEquals(k1, k2)
        assertEquals(k1, store.keyFor(SubmissionScopes.shoppingCreate(SaveKeys.SHOPPING_CREATE), req))
        store.failed(SubmissionScopes.shoppingCreate(SaveKeys.SHOPPING_CREATE), IdempotencyKeys.IN_PROGRESS)
        assertEquals(k1, store.currentKey(SubmissionScopes.shoppingCreate(SaveKeys.SHOPPING_CREATE)))
        store.succeeded(SubmissionScopes.shoppingCreate(SaveKeys.SHOPPING_CREATE))
        assertNull(store.currentKey(SubmissionScopes.shoppingCreate(SaveKeys.SHOPPING_CREATE)))
        // 다른 가구의 같은 내용은 다른 키
        val other = store.keyFor(SubmissionScopes.LOCATION_CREATE, 1L to "베란다")
        assertNotEquals(other, store.keyFor(SubmissionScopes.LOCATION_CREATE, 2L to "베란다"))
    }

    @Test
    fun generatedKeysMatchServerFormat() {
        repeat(5) { assertTrue(IdempotencyKeys.isValid(IdempotencyKeys.newKey())) }
        assertFalse(IdempotencyKeys.isValid(""))
        assertFalse(IdempotencyKeys.isValid("a b"))
        assertFalse(IdempotencyKeys.isValid("a".repeat(129)))
        assertEquals(IdempotencyKeys.fingerprint(listOf(1, "a")), IdempotencyKeys.fingerprint(listOf(1, "a")))
    }

    @Test
    fun uploadedPhotoKeysReusedOnlyForSamePhotos() {
        val photos = CompressedItemPhotos(byteArrayOf(1), byteArrayOf(2))
        val saved = UploadedPhotoKeys(photos, "d", "t")
        assertEquals("d" to "t", saved.keysFor(photos))
        assertNull(saved.keysFor(CompressedItemPhotos(byteArrayOf(1), byteArrayOf(2))))
    }

    @Test
    fun offlineGuardAndBanner() {
        assertEquals(NetworkErrorMessages.OFFLINE, OfflineWriteGuard.blockMessage(isOnline = false))
        assertNull(OfflineWriteGuard.blockMessage(isOnline = true))
        assertTrue(OfflineWriteGuard.showBanner(isOnline = false, isSavedListMode = false, isLoggedIn = true))
        assertFalse("saved-list banner already shows", OfflineWriteGuard.showBanner(false, isSavedListMode = true, isLoggedIn = true))
        assertFalse(OfflineWriteGuard.showBanner(isOnline = true, isSavedListMode = false, isLoggedIn = true))
        assertFalse(OfflineWriteGuard.showBanner(isOnline = false, isSavedListMode = false, isLoggedIn = false))
    }

    @Test
    fun serverFailureMessages() {
        assertEquals(NetworkErrorMessages.SERVER_UNAVAILABLE, NetworkErrorMessages.serverFailureMessage(502, isCreate = true))
        assertEquals(NetworkErrorMessages.SERVER_UNAVAILABLE, NetworkErrorMessages.serverFailureMessage(504, isCreate = false))
        assertEquals(NetworkErrorMessages.MAYBE_SAVED, NetworkErrorMessages.serverFailureMessage(504, isCreate = true))
        assertNull(NetworkErrorMessages.serverFailureMessage(409, isCreate = true))
    }

    @Test
    fun itemActionKeysAndCounts() {
        val counts = InFlightCounts()
        counts.start(ItemActionKeys.quantity(1))
        counts.start(ItemActionKeys.quantity(1))
        counts.finish(ItemActionKeys.quantity(1))
        assertTrue(ItemActionKeys.isItemBusy(counts.keys.value, 1))
        counts.finish(ItemActionKeys.quantity(1))
        assertFalse(ItemActionKeys.isItemBusy(counts.keys.value, 1))
        assertTrue(ItemActionKeys.isItemBusy(setOf(ItemActionKeys.item(2)), 2))
        assertFalse(ItemActionKeys.isItemBusy(setOf(ItemActionKeys.item(2)), 3))
        val all = setOf(
            ItemActionKeys.item(1), ItemActionKeys.quantity(1), ItemActionKeys.shoppingDelete(1),
            ItemActionKeys.categoryDelete(1), ItemActionKeys.locationDelete(1),
            SaveKeys.shoppingUpdate(1), SaveKeys.categoryUpdate(1), SaveKeys.locationUpdate(1),
        )
        assertEquals("action keys never collide with save keys", 8, all.size)
    }

    @Test
    fun retryOnlyForConnectivityErrors() {
        assertTrue(ConnectivityRetry.isRetryable(IOException()))
        assertTrue(ConnectivityRetry.isRetryable(SocketTimeoutException()))
        assertFalse(ConnectivityRetry.isRetryable(IllegalStateException()))
        assertEquals("다시 시도", RetryPrompt.ACTION_LABEL)
    }

    @Test
    fun inventoryMoveRecovery() {
        assertTrue(InventoryMoveRecovery.isAlreadyMoved(409, "SHOPPING_ITEM_ALREADY_MOVED"))
        assertFalse(InventoryMoveRecovery.isAlreadyMoved(409, "MERGE_UNIT_MISMATCH"))
        assertTrue(InventoryMoveRecovery.shouldSync(SocketTimeoutException(), null))
        assertTrue(InventoryMoveRecovery.shouldSync(null, "SHOPPING_ITEM_ALREADY_MOVED"))
        assertFalse(InventoryMoveRecovery.shouldSync(IllegalStateException(), "MERGE_UNIT_MISMATCH"))
        assertTrue(DeleteGonePolicy.treatAsDeleted(404))
        assertFalse(DeleteGonePolicy.treatAsDeleted(409))
    }

    private fun rec(id: Long, hh: Long, status: String, createdAt: String) = MenuRecommendation(
        id = id,
        householdId = hh,
        modelName = "m",
        status = status,
        resolvedRegion = "서울",
        menus = emptyList(),
        createdAt = createdAt,
    )

    @Test
    fun menuPostTimeoutPicksRecentRunningJobOfHousehold() {
        val now = MenuPostTimeoutRecovery.parseMillis("2026-12-15T10:00:00Z")!!
        val list = listOf(
            rec(1, 1, "RUNNING", "2026-12-15T09:55:00Z"), // 5분 전 — 너무 오래됨
            rec(2, 1, "RUNNING", "2026-12-15T09:59:00Z"),
            rec(3, 1, "SUCCEEDED", "2026-12-15T09:59:30Z"),
            rec(4, 2, "RUNNING", "2026-12-15T09:59:50Z"), // 다른 가구
            rec(5, 1, "RUNNING", "2026-12-15T18:59:40+09:00"),
        )
        assertEquals(5L, MenuPostTimeoutRecovery.pickRunning(list, 1, now))
        assertNull(MenuPostTimeoutRecovery.pickRunning(list.take(1), 1, now))
        assertEquals(now, MenuPostTimeoutRecovery.parseMillis("2026-12-15T10:00:00"))
        assertTrue(MenuPostTimeoutRecovery.shouldRecover(SocketTimeoutException(), postInFlight = true))
        assertFalse(MenuPostTimeoutRecovery.shouldRecover(SocketTimeoutException(), postInFlight = false))
        assertEquals(45L, AppModule.MAIN_CALL_TIMEOUT_SECONDS)
    }
}
