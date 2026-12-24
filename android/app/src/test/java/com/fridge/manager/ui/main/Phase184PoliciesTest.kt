package com.fridge.manager.ui.main

import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.fridge.manager.core.diagnostics.ServerConnectionState
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.MenuRating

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

    /** Phase 185 */
    @Test
    fun `remaining amount goes to the only visible lot`() {
        assertEquals(7L, SingleLotConsume.lotId(listOf(7L)))
        assertNull(SingleLotConsume.lotId(emptyList()))
        assertNull(SingleLotConsume.lotId(listOf(7L, 8L)))
    }

    /** Phase 185: 탭을 옮겼다 돌아와 화면이 다시 만들어져도 같은 알림 요청으로 `임박`을 다시 켜지 않는다 */
    @Test
    fun `expiring open request is handled once across tab switches`() {
        val tracker = ExpiringOpenTracker()
        assertTrue(tracker.initialExpiring(true, 1, 10L))
        val restored = ExpiringOpenTracker.restore(tracker.snapshot())
        // 가구가 바뀌면 끄고, 원래 가구로 돌아와도 다시 켜지 않는다(복원 전과 같은 규칙)
        assertFalse(restored.initialExpiring(true, 1, 20L))
        assertFalse(ExpiringOpenTracker.restore(restored.snapshot()).initialExpiring(true, 1, 10L))
        // 새 알림 요청은 다시 켠다
        assertTrue(ExpiringOpenTracker.restore(restored.snapshot()).initialExpiring(true, 2, 20L))
        // 입력이 같으면 화면은 필터를 다시 정하지 않는다
        assertEquals(
            ExpiringOpenTracker.inputsKey(true, 1, 10L),
            ExpiringOpenTracker.inputsKey(true, 1, 10L),
        )
        assertFalse(ExpiringOpenTracker.inputsKey(true, 1, 10L) == ExpiringOpenTracker.inputsKey(true, 2, 10L))
    }

    /** Phase 186: `돼지고기 500g` 을 요리에 썼을 때 1g 만 줄지 않는다 */
    @Test
    fun `cooked usage uses a sensible step for grams and millilitres`() {
        assertEquals(100.0, CookedUsageStepper.step(500.0, "g"), 0.0)
        assertEquals(200.0, CookedUsageStepper.initialRemaining(500.0, "g"), 0.0)
        assertEquals(100.0, CookedUsageStepper.decrease(200.0, 500.0, "g"), 0.0)
        assertEquals(100.0, CookedUsageStepper.step(900.0, "ML"), 0.0)
        assertEquals(400.0, CookedUsageStepper.initialRemaining(900.0, "ml"), 0.0)
        // Phase 188: 양이 적어도 고를 자리가 넉넉하다(25g 은 5g 씩, 120g 은 10g 씩)
        assertEquals(5.0, CookedUsageStepper.step(25.0, "g"), 0.0)
        assertEquals(10.0, CookedUsageStepper.step(120.0, "g"), 0.0)
        assertEquals(10.0, CookedUsageStepper.step(101.0, "g"), 0.0)
        assertEquals(91.0, CookedUsageStepper.max(101.0, "g"), 0.0)
        assertEquals(500.0, CookedUsageStepper.step(3000.0, "ml"), 0.0)
        assertEquals(15.0, CookedUsageStepper.initialRemaining(30.0, "g"), 0.0)
        assertTrue(CookedUsageStepper.canPartial(30.0, "g"))
        // 아주 적은 양은 예전처럼 0.5 씩
        assertEquals(0.5, CookedUsageStepper.step(1.5, "g"), 0.0)
        assertTrue(CookedUsageStepper.canPartial(1.5, "g"))
        for (quantity in listOf(3.0, 25.0, 101.0, 120.0, 600.0, 3000.0)) {
            val step = CookedUsageStepper.step(quantity, "g")
            val positions = ((CookedUsageStepper.max(quantity, "g") - CookedUsageStepper.min(quantity, "g")) / step).toInt() + 1
            assertTrue("$quantity g: $positions", positions >= 4)
        }
        // 낱개·kg 은 그대로
        assertEquals(4.0, CookedUsageStepper.initialRemaining(5.0, "개"), 0.0)
        assertEquals(0.5, CookedUsageStepper.step(2.0, "kg"), 0.0)
    }

    /** Phase 186 */
    @Test
    fun `shared recommendation message and finished pending id`() {
        assertEquals(SharedMenuRecommendation.MESSAGE, SharedMenuRecommendation.successMessage(true, 3))
        assertEquals("오늘의 메뉴 3가지를 추천했습니다.", SharedMenuRecommendation.successMessage(false, 3))
        val statuses = mapOf(5L to "SUCCEEDED", 6L to "RUNNING", 7L to "FAILED")
        assertEquals(5L, SharedMenuRecommendation.finishedPendingId(5L, statuses))
        assertEquals(7L, SharedMenuRecommendation.finishedPendingId(7L, statuses))
        assertNull(SharedMenuRecommendation.finishedPendingId(6L, statuses))
        assertNull(SharedMenuRecommendation.finishedPendingId(9L, statuses))
        assertNull(SharedMenuRecommendation.finishedPendingId(null, statuses))
    }

    /** Phase 186: 목록을 새로 받으면 끝난 평가의 화면 값은 버리고, 그 뒤 다시 누른 값은 남긴다 */
    @Test
    fun `settled rating overrides are dropped after a list refresh`() {
        val queue = FeedbackSendQueue()
        val a = CookedMenuRef(1L, 0)
        val b = CookedMenuRef(1L, 1)
        queue.tap(a, MenuRating.LIKE)
        queue.succeeded(a, MenuRating.LIKE, sameHousehold = true)
        val snapshot = queue.settledSnapshot()
        assertEquals(setOf(a), snapshot.keys)
        // 목록을 받는 사이 b 를 누르고(보내는 중) a 를 다시 눌렀다
        queue.tap(b, MenuRating.DISLIKE)
        queue.tap(a, null)
        assertFalse(queue.dropSettled(snapshot))
        assertTrue(a in queue.snapshot() && b in queue.snapshot())
        queue.succeeded(a, null, sameHousehold = true)
        assertTrue(queue.dropSettled(queue.settledSnapshot()))
        assertFalse(a in queue.snapshot())
        assertTrue(b in queue.snapshot())
    }

    /** Phase 187: 이미 보낸 품목은 같은 방식일 때만 그때 키로 다시 보내고, 다른 방식이면 막는다 */
    @Test
    fun `pinned attempt is reused only for the same kind of request`() {
        val fresh = PinnedAttemptGuard.Decision.Fresh
        val pinned = PinnedAttemptGuard.Decision.UsePinned
        assertEquals(fresh, PinnedAttemptGuard.forCreate(hasAttempt = false, attemptLotTargetId = null))
        assertEquals(pinned, PinnedAttemptGuard.forCreate(hasAttempt = true, attemptLotTargetId = null))
        assertEquals(
            PinnedAttemptGuard.Decision.Block(PinnedAttemptGuard.MERGE_FIRST),
            PinnedAttemptGuard.forCreate(hasAttempt = true, attemptLotTargetId = 9L),
        )
        assertEquals(fresh, PinnedAttemptGuard.forMerge(false, null, targetId = 9L, lotCount = 2))
        assertEquals(pinned, PinnedAttemptGuard.forMerge(true, 9L, targetId = 9L, lotCount = 1))
        assertEquals(
            PinnedAttemptGuard.Decision.Block(PinnedAttemptGuard.CREATE_FIRST),
            PinnedAttemptGuard.forMerge(true, null, targetId = 9L, lotCount = 1),
        )
        // 다른 품목이거나 묶음을 더 붙였으면 같은 요청이 아니다
        assertEquals(
            PinnedAttemptGuard.Decision.Block(PinnedAttemptGuard.CHECK_FRIDGE),
            PinnedAttemptGuard.forMerge(true, 9L, targetId = 10L, lotCount = 1),
        )
        assertEquals(
            PinnedAttemptGuard.Decision.Block(PinnedAttemptGuard.CHECK_FRIDGE),
            PinnedAttemptGuard.forMerge(true, 9L, targetId = 9L, lotCount = 2),
        )
        // Phase 188: 오래됐거나 더하려던 품목이 없어진 표시는 믿지 않는다(어느 버튼으로도 못 보내는 상태 방지)
        val valid = BulkImport.ATTEMPT_VALID_MS
        assertTrue(PinnedAttemptGuard.isUsable(ageMs = 1_000L, lotTargetId = null, activeItemIds = emptySet()))
        assertTrue(PinnedAttemptGuard.isUsable(1_000L, 9L, setOf(9L)))
        assertFalse(PinnedAttemptGuard.isUsable(1_000L, 9L, setOf(10L)))
        assertFalse(PinnedAttemptGuard.isUsable(valid + 1, null, emptySet()))
        // Phase 189: 시계가 뒤로 가도 버리지 않고, 목록을 아직 못 읽었으면 대상이 없다고 보지 않는다
        assertTrue(PinnedAttemptGuard.isUsable(-5L, null, emptySet()))
        assertTrue(PinnedAttemptGuard.isUsable(1_000L, 9L, activeItemIds = null))
        // Phase 189: 처리 중(409)은 앞 요청이 아직 살아 있으므로 표시를 지우지 않는다
        assertTrue(PinnedAttemptGuard.isDefinitiveFailure(404, "ITEM_NOT_FOUND"))
        assertTrue(PinnedAttemptGuard.isDefinitiveFailure(409, "ITEM_NOT_ACTIVE"))
        assertFalse(PinnedAttemptGuard.isDefinitiveFailure(409, "IDEMPOTENCY_IN_PROGRESS"))
        assertFalse(PinnedAttemptGuard.isDefinitiveFailure(422, "IDEMPOTENCY_KEY_REUSED"))
        assertFalse(PinnedAttemptGuard.isDefinitiveFailure(null, null))
        // Phase 188: 남은 대기 품목이 있으면 새 답으로 채우기 전에 확인한다
        assertFalse(ImportReplaceConfirm.needsConfirm(0))
        assertTrue(ImportReplaceConfirm.needsConfirm(2))
        assertTrue(ImportReplaceConfirm.message(2).contains("3개"))
    }

    /** Phase 190 */
    @Test
    fun `dismissed optional update is not shown again for the same version`() {
        assertTrue(AppUpdateDismissal.shouldShow(false, 50, dismissedVersionCode = null))
        assertFalse(AppUpdateDismissal.shouldShow(false, 50, dismissedVersionCode = 50))
        assertTrue(AppUpdateDismissal.shouldShow(false, 51, dismissedVersionCode = 50))
        assertTrue(AppUpdateDismissal.shouldShow(true, 50, dismissedVersionCode = 50))
    }

    /** Phase 199 */
    @Test
    fun `force update gate is rechecked when the app returns`() {
        fun failed(force: Boolean) = ServerConnectionState.Failed(
            badge = "b", title = "t", detail = "d", logPreview = "", isMaintenance = false,
            attempt = 1, isForceUpdate = force,
        )
        assertTrue(ForceUpdateRecheck.shouldRecheck(failed(force = true)))
        assertFalse(ForceUpdateRecheck.shouldRecheck(failed(force = false)))
        assertFalse(ForceUpdateRecheck.shouldRecheck(ServerConnectionState.Connected))
        assertFalse(ForceUpdateRecheck.shouldRecheck(ServerConnectionState.Checking()))
        // Phase 204: 일반 실패여도 강제 업데이트 창이 떠 있으면 다시 확인한다
        assertTrue(ForceUpdateRecheck.shouldRecheck(failed(force = false), forceDialogShowing = true))
        assertFalse(ForceUpdateRecheck.shouldRecheck(ServerConnectionState.Connected, forceDialogShowing = true))
    }

    /** Phase 200: 칩의 숫자는 고른 범위 안에서만 센다 */
    @Test
    fun `urgent chip counts only items in the selected scope`() {
        val items = listOf(
            1L to ExpiryState.EXPIRED,
            1L to ExpiryState.SAFE,
            2L to ExpiryState.TODAY,
            2L to ExpiryState.EXPIRING_SOON,
            2L to ExpiryState.NONE,
        )
        assertEquals(3, UrgentChipCount.count(items, { true }, { it.second }))
        assertEquals(1, UrgentChipCount.count(items, { it.first == 1L }, { it.second }))
        assertEquals(0, UrgentChipCount.count(items, { it.first == 9L }, { it.second }))
    }

    /** Phase 201 */
    @Test
    fun `join another household needs a complete code and is not sent twice`() {
        assertTrue(JoinOtherHousehold.canSubmit(InviteCodeInput.PLACEHOLDER, busy = false))
        assertFalse(JoinOtherHousehold.canSubmit(InviteCodeInput.PLACEHOLDER, busy = true))
        assertFalse(JoinOtherHousehold.canSubmit("A7K9", busy = false))
        assertFalse(JoinOtherHousehold.canSubmit("", busy = false))
        assertEquals("'엄마네'에 참여했어요. 지금 이 가구를 보고 있어요.", JoinOtherHousehold.successMessage(" 엄마네 "))
        assertTrue(JoinOtherHousehold.successMessage("").startsWith("'새 가구'"))
    }
}
