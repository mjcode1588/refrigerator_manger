package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.MenuRating
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 165: 메뉴 평가를 메뉴마다 하나씩 보내고 마지막 값만 이어 보내는 규칙([FeedbackSendQueue]). */
class Phase165PoliciesTest {

    private val ref = CookedMenuRef(recommendationId = 7, menuIndex = 1)
    private val other = CookedMenuRef(recommendationId = 7, menuIndex = 2)
    private fun shown(q: FeedbackSendQueue, r: CookedMenuRef = ref) = q.snapshot()[r]

    @Test
    fun single_tap_sends_once_and_settles() {
        val q = FeedbackSendQueue()
        assertEquals(FeedbackSendQueue.Step.Send(MenuRating.LIKE), q.tap(ref, MenuRating.LIKE))
        assertTrue(q.isInFlight(ref))
        assertEquals(MenuRatingOverride(MenuRating.LIKE), shown(q))
        assertEquals(FeedbackSendQueue.Step.Settled(null), q.succeeded(ref, MenuRating.LIKE, sameHousehold = true))
        assertFalse(q.isInFlight(ref))
        assertEquals(MenuRatingOverride(MenuRating.LIKE), shown(q))
        // 별로예요 최종 저장이면 안내
        assertEquals(FeedbackSendQueue.Step.Send(MenuRating.DISLIKE), q.tap(ref, MenuRating.DISLIKE))
        assertEquals(
            FeedbackSendQueue.Step.Settled(MenuFeedbackPolicy.DISLIKE_MESSAGE),
            q.succeeded(ref, MenuRating.DISLIKE, sameHousehold = true),
        )
    }

    @Test
    fun like_then_cancel_while_in_flight_sends_cancel_after_first_finishes() {
        val q = FeedbackSendQueue()
        assertEquals(FeedbackSendQueue.Step.Send(MenuRating.LIKE), q.tap(ref, MenuRating.LIKE))
        assertNull(q.tap(ref, null))
        assertEquals(MenuRatingOverride(null), shown(q))
        // 다른 메뉴는 따로 바로 보낸다
        assertEquals(FeedbackSendQueue.Step.Send(MenuRating.DISLIKE), q.tap(other, MenuRating.DISLIKE))
        assertEquals(FeedbackSendQueue.Step.Send(null), q.succeeded(ref, MenuRating.LIKE, sameHousehold = true))
        assertEquals(MenuRatingOverride(null), shown(q))
        assertEquals(FeedbackSendQueue.Step.Settled(null), q.succeeded(ref, null, sameHousehold = true))
        assertEquals(MenuRatingOverride(null), shown(q))
        assertFalse(q.isInFlight(ref))
        assertTrue(q.isInFlight(other))
    }

    @Test
    fun taps_that_return_to_the_sent_value_are_coalesced() {
        val q = FeedbackSendQueue()
        q.tap(ref, MenuRating.LIKE)
        assertNull(q.tap(ref, null))
        assertNull(q.tap(ref, MenuRating.DISLIKE))
        assertNull(q.tap(ref, MenuRating.LIKE))
        assertEquals(FeedbackSendQueue.Step.Settled(null), q.succeeded(ref, MenuRating.LIKE, sameHousehold = true))
        assertEquals(MenuRatingOverride(MenuRating.LIKE), shown(q))
        // 세 번 탭해도 끝나면 마지막 값 하나만 이어 보낸다
        q.tap(ref, null)
        assertNull(q.tap(ref, MenuRating.LIKE))
        assertNull(q.tap(ref, MenuRating.DISLIKE))
        assertEquals(FeedbackSendQueue.Step.Send(MenuRating.DISLIKE), q.succeeded(ref, null, sameHousehold = true))
        assertEquals(
            FeedbackSendQueue.Step.Settled(MenuFeedbackPolicy.DISLIKE_MESSAGE),
            q.succeeded(ref, MenuRating.DISLIKE, sameHousehold = true),
        )
    }

    @Test
    fun failure_rolls_back_to_last_confirmed_server_value() {
        val q = FeedbackSendQueue()
        // 처음 실패: 탭 전 값(없음)으로 되돌림
        q.tap(ref, MenuRating.LIKE)
        assertEquals(
            FeedbackSendQueue.Step.Settled(MenuFeedbackPolicy.FAILED_MESSAGE),
            q.failed(ref, sameHousehold = true),
        )
        assertNull(shown(q))
        // LIKE 저장 → 이어 보낸 DISLIKE 실패 → 서버 확인 값 LIKE 로
        q.tap(ref, MenuRating.LIKE)
        assertNull(q.tap(ref, MenuRating.DISLIKE))
        assertEquals(FeedbackSendQueue.Step.Send(MenuRating.DISLIKE), q.succeeded(ref, MenuRating.LIKE, sameHousehold = true))
        assertEquals(
            FeedbackSendQueue.Step.Settled(MenuFeedbackPolicy.FAILED_MESSAGE),
            q.failed(ref, sameHousehold = true),
        )
        assertEquals(MenuRatingOverride(MenuRating.LIKE), shown(q))
        assertFalse(q.isInFlight(ref))
        // 실패했어도 그 사이 바뀐 마지막 값은 보낸다
        q.tap(ref, null)
        assertNull(q.tap(ref, MenuRating.DISLIKE))
        assertEquals(FeedbackSendQueue.Step.Send(MenuRating.DISLIKE), q.failed(ref, sameHousehold = true))
        assertEquals(FeedbackSendQueue.Step.Settled(MenuFeedbackPolicy.DISLIKE_MESSAGE), q.succeeded(ref, MenuRating.DISLIKE, true))
    }

    @Test
    fun household_change_drops_pending_value() {
        val q = FeedbackSendQueue()
        q.tap(ref, MenuRating.LIKE)
        assertNull(q.tap(ref, null))
        assertEquals(
            FeedbackSendQueue.Step.Settled(MenuFeedbackPolicy.FAILED_MESSAGE),
            q.succeeded(ref, MenuRating.LIKE, sameHousehold = false),
        )
        assertEquals(MenuRatingOverride(MenuRating.LIKE), shown(q))
        assertFalse(q.isInFlight(ref))
        // 실패 + 가구 바뀜: 남은 값 버리고 탭 전 값으로
        q.tap(ref, MenuRating.DISLIKE)
        assertNull(q.tap(ref, null))
        assertEquals(
            FeedbackSendQueue.Step.Settled(MenuFeedbackPolicy.FAILED_MESSAGE),
            q.failed(ref, sameHousehold = false),
        )
        assertEquals(MenuRatingOverride(MenuRating.LIKE), shown(q))
    }
}
