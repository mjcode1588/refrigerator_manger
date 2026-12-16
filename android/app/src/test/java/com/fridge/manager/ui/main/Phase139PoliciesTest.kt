package com.fridge.manager.ui.main

import com.fridge.manager.core.network.CallTimeoutTag
import com.fridge.manager.core.network.CreateShoppingItemRequest
import com.fridge.manager.core.network.IdempotentReplay
import com.fridge.manager.core.network.PerCallTimeout
import java.util.concurrent.TimeUnit
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 139 — 다시 시도 안전 판정, 중복 방지 키 유효 시간·버리기, 이미 옮김 409 나누기, 재생 머리글, 업로드 시간 제한. */
class Phase139PoliciesTest {

    private fun counterKeys(): () -> String {
        var n = 0
        return { "key-${++n}" }
    }

    private class FakeClock(var nowMs: Long = 1_000_000L) {
        val read: () -> Long = { nowMs }
    }

    @Test
    fun quantityDeltaAndAmountConsumeAreNotRetrySafe() {
        assertFalse(ActionRetryPolicy.isRetrySafe(ActionRetryPolicy.Kind.QUANTITY_DELTA))
        assertFalse(ActionRetryPolicy.isRetrySafe(ActionRetryPolicy.Kind.CONSUME_AMOUNT))
        assertFalse(ActionRetryPolicy.isRetrySafe(ActionRetryPolicy.consumeKind(amount = 1.0, remainingQuantity = null)))
        // amount 가 있으면 남은 양이 함께 와도 다시 보내면 또 뺄 수 있어 안전하지 않다
        assertFalse(ActionRetryPolicy.isRetrySafe(ActionRetryPolicy.consumeKind(amount = 1.0, remainingQuantity = 2.0)))
    }

    @Test
    fun remainingFullConsumeDiscardDeleteMoveAreRetrySafe() {
        assertEquals(ActionRetryPolicy.Kind.CONSUME_REMAINING, ActionRetryPolicy.consumeKind(null, 0.5))
        assertEquals(ActionRetryPolicy.Kind.CONSUME_ALL, ActionRetryPolicy.consumeKind(null, null))
        listOf(
            ActionRetryPolicy.Kind.CONSUME_REMAINING,
            ActionRetryPolicy.Kind.CONSUME_ALL,
            ActionRetryPolicy.Kind.DISCARD,
            ActionRetryPolicy.Kind.DELETE,
            ActionRetryPolicy.Kind.MOVE,
        ).forEach { assertTrue(it.name, ActionRetryPolicy.isRetrySafe(it)) }
    }

    @Test
    fun nonRetryableMessageAddsRefreshHint() {
        assertEquals(
            "연결이 끊겼어요. 목록을 새로 받았어요. 수량을 확인해 주세요.",
            ActionRetryPolicy.nonRetryableMessage("연결이 끊겼어요.", refreshed = true),
        )
        assertEquals(
            "연결이 끊겼어요. 연결이 돌아오면 수량을 확인해 주세요.",
            ActionRetryPolicy.nonRetryableMessage("연결이 끊겼어요.", refreshed = false),
        )
    }

    @Test
    fun ttlBoundaries() {
        assertTrue(SubmissionKeyTtl.isReusable(0L, SubmissionKeyTtl.TTL_MS))
        assertFalse(SubmissionKeyTtl.isReusable(0L, SubmissionKeyTtl.TTL_MS + 1))
        assertFalse("clock went back", SubmissionKeyTtl.isReusable(1_000L, 999L))
    }

    @Test
    fun holderReusesKeyOnlyWithinTenMinutes() {
        val clock = FakeClock()
        val holder = IdempotencyKeyHolder(counterKeys(), clock.read)
        val fp = IdempotencyKeys.fingerprint(CreateShoppingItemRequest(name = "우유"))
        assertEquals("key-1", holder.keyFor(fp))
        holder.onFailure(null)
        clock.nowMs += 9 * 60 * 1000L
        assertEquals("retry within ttl reuses key", "key-1", holder.keyFor(fp))
        holder.onFailure(null)
        clock.nowMs += 2 * 60 * 1000L
        assertEquals("older than 10 minutes since creation gets a new key", "key-2", holder.keyFor(fp))
    }

    @Test
    fun holderRecordsFailureTimeAndKeyForStartsNewAttempt() {
        val clock = FakeClock()
        val holder = IdempotencyKeyHolder(counterKeys(), clock.read)
        holder.keyFor("fp")
        assertNull("in flight has no failure time", holder.failedAt())
        clock.nowMs = 2_000_000L
        holder.onFailure(null)
        assertEquals(2_000_000L, holder.failedAt())
        holder.keyFor("fp")
        assertNull(holder.failedAt())
        holder.onFailure(IdempotencyKeys.KEY_REUSED)
        assertNull(holder.currentKey())
    }

    @Test
    fun storeDropForgetsScopeKey() {
        val store = SubmissionKeyStore(counterKeys())
        val scope = SubmissionScopes.lotAdd(7)
        val k1 = store.keyFor(scope, 1L to "lot")
        store.failed(scope, null)
        store.drop(scope)
        assertNull(store.currentKey(scope))
        assertNotEquals(k1, store.keyFor(scope, 1L to "lot"))
    }

    @Test
    fun storeTtlAppliesPerScope() {
        val clock = FakeClock()
        val store = SubmissionKeyStore(counterKeys(), clock.read)
        val scope = SubmissionScopes.shoppingCreate(SaveKeys.SHOPPING_CREATE)
        val k1 = store.keyFor(scope, "계란")
        store.failed(scope, null)
        clock.nowMs += SubmissionKeyTtl.TTL_MS + 1
        assertNotEquals(k1, store.keyFor(scope, "계란"))
    }

    @Test
    fun dropSettledOnlyDropsKeysThatFailedBeforeSyncStarted() {
        val clock = FakeClock(1_000L)
        val store = SubmissionKeyStore(counterKeys(), clock.read)
        val failedBefore = SubmissionScopes.shoppingCreate(SaveKeys.SHOPPING_CREATE)
        val inFlight = SubmissionScopes.shoppingCreate(SaveKeys.SHOPPING_QUICK_ADD)
        val otherList = SubmissionScopes.lotAdd(3)
        store.keyFor(failedBefore, "a")
        store.failed(failedBefore, null)
        store.keyFor(inFlight, "b")
        store.keyFor(otherList, "c")
        store.failed(otherList, null)
        val syncStart = 2_000L
        clock.nowMs = 3_000L
        val failedAfter = SubmissionScopes.SHOPPING_FROM_ITEM
        store.keyFor(failedAfter, "d")
        store.failed(failedAfter, null)

        store.dropSettled(SubmissionScopes.SHOPPING_PREFIXES, syncStart)

        assertNull(store.currentKey(failedBefore))
        assertTrue("in-flight key stays", store.currentKey(inFlight) != null)
        assertTrue("failed after sync started stays", store.currentKey(failedAfter) != null)
        assertTrue("other list stays", store.currentKey(otherList) != null)
        store.dropSettled(SubmissionScopes.ITEM_PREFIXES, syncStart)
        assertNull(store.currentKey(otherList))
    }

    @Test
    fun saveKeyMapsToSubmissionScope() {
        assertEquals(SubmissionScopes.shoppingCreate(SaveKeys.SHOPPING_CREATE), SubmissionScopes.forSaveKey(SaveKeys.SHOPPING_CREATE))
        assertEquals(SubmissionScopes.LOCATION_CREATE, SubmissionScopes.forSaveKey(SaveKeys.LOCATION_CREATE))
        assertEquals(SubmissionScopes.lotAdd(4), SubmissionScopes.forSaveKey(LotActionKeys.add(4)))
        assertEquals(SubmissionScopes.lotOpen(9), SubmissionScopes.forSaveKey(LotActionKeys.open(9)))
        assertNull(SubmissionScopes.forSaveKey(SaveKeys.shoppingUpdate(1)))
        assertNull(SubmissionScopes.forSaveKey(SaveKeys.locationUpdate(1)))
    }

    @Test
    fun alreadyMovedSplitCountsOnlyDisappearedIds() {
        val split = AlreadyMovedChunk.split(listOf(1L, 2L, 3L, 4L), refreshedShoppingIds = setOf(2L, 4L, 99L))
        assertEquals(listOf(1L, 3L), split.movedIds)
        assertEquals(listOf(2L, 4L), split.remainingIds)
        val all = AlreadyMovedChunk.split(listOf(1L, 2L), emptySet())
        assertEquals(listOf(1L, 2L), all.movedIds)
        assertTrue(all.remainingIds.isEmpty())
    }

    @Test
    fun alreadyMovedSplitWithoutRefreshCountsNothingMoved() {
        val split = AlreadyMovedChunk.split(listOf(1L, 2L), refreshedShoppingIds = null)
        assertTrue(split.movedIds.isEmpty())
        assertEquals(listOf(1L, 2L), split.remainingIds)
        assertEquals(
            "1개 넣었고, 나머지 3개는 넣지 못했어요. ${AlreadyMovedChunk.REASON}",
            ShoppingMoveChunks.partialFailureMessage(1, 3, AlreadyMovedChunk.REASON),
        )
    }

    @Test
    fun replayHeaderIsDetected() {
        assertTrue(IdempotentReplay.isReplay(headersOf("Idempotent-Replayed", "true")))
        assertTrue(IdempotentReplay.isReplay(headersOf("idempotent-replayed", "TRUE")))
        assertFalse(IdempotentReplay.isReplay(headersOf("Idempotent-Replayed", "false")))
        assertFalse(IdempotentReplay.isReplay(headersOf()))
    }

    @Test
    fun callFactoryExtendsTimeoutOnlyForTaggedRequests() {
        val client = OkHttpClient.Builder().callTimeout(45, TimeUnit.SECONDS).build()
        val factory = PerCallTimeout.callFactory(client)
        val tagged = Request.Builder().url("http://localhost/upload")
            .tag(CallTimeoutTag::class.java, CallTimeoutTag.UPLOAD).build()
        val plain = Request.Builder().url("http://localhost/items").build()
        assertEquals(TimeUnit.SECONDS.toNanos(120), factory.newCall(tagged).timeout().timeoutNanos())
        assertEquals(TimeUnit.SECONDS.toNanos(45), factory.newCall(plain).timeout().timeoutNanos())
    }
}
