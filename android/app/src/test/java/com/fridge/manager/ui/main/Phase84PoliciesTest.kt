package com.fridge.manager.ui.main

import com.fridge.manager.core.diagnostics.LaunchConnectionClassifier
import com.fridge.manager.core.diagnostics.ServerConnectionState
import com.fridge.manager.core.network.ReconnectPendingWork
import com.fridge.manager.core.network.ReconnectSyncDecider
import com.fridge.manager.data.repository.ServerUnavailableException
import com.fridge.manager.domain.menu.MenuPollRetry
import com.fridge.manager.domain.menu.PendingMenuRecommendation
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.usecase.KstToday
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Phase 84 — 오프라인·점검 중 저장된 목록 보기, 연결 화면 자동 재시도, 가구에서 내보내짐,
 * 메뉴 추천 재시도, 자정 D-day 갱신의 순수 판단 로직.
 */
class Phase84PoliciesTest {

    private fun failed(maintenance: Boolean = false, forceUpdate: Boolean = false) = ServerConnectionState.Failed(
        badge = "b",
        title = "서버에 연결할 수 없어요",
        detail = "점검 중입니다 (오전 3시까지)",
        logPreview = "",
        isMaintenance = maintenance,
        isForceUpdate = forceUpdate,
    )

    // ---- 저장된 목록 보기 ----

    @Test
    fun savedList_allowedWhenLoggedInWithHouseholdAndConnectionFailed() {
        assertTrue(OfflineEntryPolicy.canEnter(failed(), hasToken = true, householdId = 7L))
        assertTrue(OfflineEntryPolicy.canEnter(failed(maintenance = true), hasToken = true, householdId = 7L))
    }

    @Test
    fun savedList_blockedForForceUpdateMissingSessionOrNotFailed() {
        assertFalse(OfflineEntryPolicy.canEnter(failed(forceUpdate = true), hasToken = true, householdId = 7L))
        assertFalse(OfflineEntryPolicy.canEnter(failed(), hasToken = false, householdId = 7L))
        assertFalse(OfflineEntryPolicy.canEnter(failed(), hasToken = true, householdId = null))
        assertFalse(OfflineEntryPolicy.canEnter(ServerConnectionState.Checking(), hasToken = true, householdId = 7L))
        assertFalse(OfflineEntryPolicy.canEnter(ServerConnectionState.Connected, hasToken = true, householdId = 7L))
    }

    @Test
    fun banner_showsMaintenanceMessageAndHidesWhenConnected() {
        assertTrue(OfflineEntryPolicy.bannerText(failed(maintenance = true))!!.startsWith("점검 중입니다 (오전 3시까지)"))
        assertTrue(OfflineEntryPolicy.bannerText(failed())!!.startsWith("서버에 연결할 수 없어요"))
        assertNotNull(OfflineEntryPolicy.bannerText(ServerConnectionState.Checking()))
        assertNull(OfflineEntryPolicy.bannerText(ServerConnectionState.Connected))
    }

    @Test
    fun classifier_marksForceUpdate() {
        val forced = LaunchConnectionClassifier.classify(
            ServerUnavailableException("업데이트 필요", isForceUpdate = true),
            elapsedMs = 100,
        )
        assertTrue(forced.isForceUpdate)
        val maintenance = LaunchConnectionClassifier.classify(
            ServerUnavailableException("점검", isMaintenance = true),
            elapsedMs = 100,
        )
        assertFalse(maintenance.isForceUpdate)
        assertFalse(LaunchConnectionClassifier.classify(IOException("x"), 100).isForceUpdate)
    }

    // ---- 연결 화면 자동 재시도 ----

    @Test
    fun reconnect_failedGateOrSavedListCountsAsPendingWork() {
        assertTrue(ReconnectPendingWork.has(true, false, false, false))
        assertTrue(ReconnectPendingWork.has(false, true, false, false))
        assertTrue(ReconnectPendingWork.has(false, false, true, false))
        assertTrue(ReconnectPendingWork.has(false, false, false, true))
        assertFalse(ReconnectPendingWork.has(false, false, false, false))
    }

    @Test
    fun reconnect_launchedOfflineWithFailedGate_retriesWhenNetworkReturns() {
        val decider = ReconnectSyncDecider()
        val pending = ReconnectPendingWork.has(
            serverCheckFailed = true,
            offlineEntry = false,
            hasSyncError = false,
            hasPendingPurchases = false,
        )
        assertFalse(decider.onConnectivityChanged(false, pending))
        assertTrue(decider.onConnectivityChanged(true, pending))
    }

    // ---- 가구에서 내보내짐 ----

    private fun hh(id: Long) = HouseholdInfo(id, "집$id", "MEMBER")

    @Test
    fun membership_keepSwitchOrNoHousehold() {
        assertEquals(HouseholdMembershipDecision.Keep, HouseholdMembershipDecision.decide(2, listOf(hh(1), hh(2))))
        assertEquals(
            HouseholdMembershipDecision.SwitchTo(1),
            HouseholdMembershipDecision.decide(3, listOf(hh(1), hh(2))),
        )
        assertEquals(HouseholdMembershipDecision.NoHousehold, HouseholdMembershipDecision.decide(3, emptyList()))
    }

    // ---- 메뉴 추천 재시도 ----

    @Test
    fun pendingRecommendation_resumesOnlyForSameHouseholdUntilFinished() {
        val pending = PendingMenuRecommendation()
        assertNull(pending.resumeIdFor(1))
        pending.track(householdId = 1, recommendationId = 50)
        assertEquals(50L, pending.resumeIdFor(1))
        assertNull("다른 가구에서는 이어서 확인하지 않음", pending.resumeIdFor(2))

        pending.clear(49) // 다른 추천이 끝난 경우는 그대로
        assertEquals(50L, pending.resumeIdFor(1))
        pending.clear(50)
        assertNull(pending.resumeIdFor(1))
        assertNull(pending.pending.value)
    }

    @Test
    fun pendingRecommendation_clearAllForgetsEverything() {
        val pending = PendingMenuRecommendation()
        pending.track(1, 50)
        pending.clearAll()
        assertNull(pending.resumeIdFor(1))
    }

    @Test
    fun inProgressStatuses() {
        assertTrue(PendingMenuRecommendation.isInProgress("PENDING"))
        assertTrue(PendingMenuRecommendation.isInProgress("RUNNING"))
        assertFalse(PendingMenuRecommendation.isInProgress("SUCCEEDED"))
        assertFalse(PendingMenuRecommendation.isInProgress("FAILED"))
    }

    @Test
    fun pollRetry_counterMatchesStopThreshold() {
        assertEquals("네트워크 재연결 중... (1/3)", MenuPollRetry.stageAfterError(1))
        assertEquals("네트워크 재연결 중... (3/3)", MenuPollRetry.stageAfterError(MenuPollRetry.MAX_RETRIES))
        assertNull("3번 다시 확인한 뒤 다음 오류에서 멈춤", MenuPollRetry.stageAfterError(MenuPollRetry.MAX_RETRIES + 1))
    }

    // ---- 자정 D-day 갱신 ----

    @Test
    fun millisUntilNextKstMidnight() {
        // UTC 14:59:00 = KST 23:59:00 → 60초 남음
        val oneMinuteBefore = KstToday(Clock.fixed(Instant.parse("2026-12-14T14:59:00Z"), ZoneOffset.UTC))
        assertEquals(60_000L, oneMinuteBefore.millisUntilNextMidnight())
        // UTC 15:00:00 = KST 00:00:00 → 하루 남음
        val atMidnight = KstToday(Clock.fixed(Instant.parse("2026-12-14T15:00:00Z"), ZoneOffset.UTC))
        assertEquals(24L * 60 * 60 * 1000, atMidnight.millisUntilNextMidnight())
    }
}
