package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.MenuRating
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 164: 메뉴 평가(좋아요·별로예요) 토글·낙관적 갱신·되돌리기 규칙. */
class Phase164PoliciesTest {

    private val ref = CookedMenuRef(recommendationId = 7, menuIndex = 1)

    @Test
    fun tapping_selected_button_clears_and_other_button_switches() {
        assertEquals(MenuRating.LIKE, MenuFeedbackPolicy.next(null, MenuRating.LIKE))
        assertNull(MenuFeedbackPolicy.next(MenuRating.LIKE, MenuRating.LIKE))
        assertEquals(MenuRating.DISLIKE, MenuFeedbackPolicy.next(MenuRating.LIKE, MenuRating.DISLIKE))
        assertNull(MenuFeedbackPolicy.next(MenuRating.DISLIKE, MenuRating.DISLIKE))
    }

    @Test
    fun labels_and_messages() {
        assertEquals("👍 좋아요", MenuFeedbackPolicy.label(MenuRating.LIKE))
        assertEquals("👎 별로예요", MenuFeedbackPolicy.label(MenuRating.DISLIKE))
        assertEquals("평가를 저장하지 못했어요", MenuFeedbackPolicy.FAILED_MESSAGE)
        assertEquals("다음 추천부터 덜 보여 드릴게요", MenuFeedbackPolicy.successMessage(MenuRating.DISLIKE))
        assertNull(MenuFeedbackPolicy.successMessage(MenuRating.LIKE))
        assertNull(MenuFeedbackPolicy.successMessage(null))
        assertEquals(48, MenuFeedbackPolicy.MIN_TOUCH_DP)
        // Phase 269: 버튼 아래 안내 한 줄
        assertEquals("평가하면 다음 추천에 반영돼요", MenuFeedbackPolicy.CAPTION)
        // Phase 269: 별로예요를 저장한 뒤 알림에는 `다시 추천받기`가 붙는다(같은 안내 글)
        val prompt = MenuFollowUpPrompt.afterDislike(1)
        assertEquals(MenuFeedbackPolicy.successMessage(MenuRating.DISLIKE), prompt.message)
        assertEquals(RegenerateFromSnackbar.ACTION_LABEL, prompt.actionLabel)
        assertEquals(MenuFollowUpAction.Regenerate, prompt.action)
    }

    @Test
    fun enabled_only_with_known_server_position() {
        assertTrue(MenuFeedbackPolicy.isEnabled(ref))
        assertFalse(MenuFeedbackPolicy.isEnabled(CookedMenuRef(7, -1)))
        assertFalse(MenuFeedbackPolicy.isEnabled(CookedMenuRef(0, 0)))
    }

    @Test
    fun effective_prefers_local_override_including_clear() {
        assertEquals(MenuRating.LIKE, MenuFeedbackPolicy.effective(MenuRating.LIKE, null))
        assertNull(MenuFeedbackPolicy.effective(MenuRating.LIKE, MenuRatingOverride(null)))
        assertEquals(MenuRating.DISLIKE, MenuFeedbackPolicy.effective(null, MenuRatingOverride(MenuRating.DISLIKE)))
    }

    @Test
    fun wire_values_round_trip() {
        assertEquals(MenuRating.LIKE, MenuRating.fromWire("LIKE"))
        assertEquals(MenuRating.DISLIKE, MenuRating.fromWire(" DISLIKE "))
        assertNull(MenuRating.fromWire("like"))
        assertNull(MenuRating.fromWire(null))
    }

    @Test
    fun failure_rolls_back_to_previous_value() {
        val state = MenuFeedbackState()
        val (seq, previous) = state.begin(ref, MenuRating.LIKE)
        assertNull(previous)
        assertEquals(MenuRatingOverride(MenuRating.LIKE), state.snapshot()[ref])
        assertTrue(state.fail(ref, seq, previous))
        assertNull(state.snapshot()[ref])

        val (s1, _) = state.begin(ref, MenuRating.DISLIKE)
        assertTrue(state.succeed(ref, s1, MenuRating.DISLIKE))
        val (s2, prev2) = state.begin(ref, null)
        assertEquals(MenuRatingOverride(null), state.snapshot()[ref])
        assertTrue(state.fail(ref, s2, prev2))
        assertEquals(MenuRatingOverride(MenuRating.DISLIKE), state.snapshot()[ref])
    }

    @Test
    fun only_latest_tap_applies_its_result() {
        val state = MenuFeedbackState()
        val (s1, p1) = state.begin(ref, MenuRating.LIKE)
        val (s2, _) = state.begin(ref, MenuRating.DISLIKE)
        // 앞선 탭의 실패는 뒤 탭 화면 값을 되돌리지 않는다
        assertFalse(state.fail(ref, s1, p1))
        assertEquals(MenuRatingOverride(MenuRating.DISLIKE), state.snapshot()[ref])
        assertFalse(state.succeed(ref, s1, MenuRating.LIKE))
        assertTrue(state.succeed(ref, s2, MenuRating.DISLIKE))
        assertEquals(MenuRatingOverride(MenuRating.DISLIKE), state.snapshot()[ref])
        // 다른 메뉴는 따로
        val other = CookedMenuRef(7, 2)
        val (o1, _) = state.begin(other, MenuRating.LIKE)
        assertEquals(1, o1)
    }
}
