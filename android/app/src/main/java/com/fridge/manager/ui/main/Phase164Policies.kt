package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.MenuRating

/**
 * Phase 164: 펼친 메뉴 카드의 `👍 좋아요`·`👎 별로예요` 평가.
 *
 * - 누르면 그 평가로, 이미 고른 버튼을 다시 누르면 취소(`null`)한다([next]).
 * - 화면은 바로 바꾸고(낙관적), 저장에 실패하면 이전 값으로 되돌린 뒤 [FAILED_MESSAGE] 를 띄운다.
 * - 별로예요를 저장하면 [DISLIKE_MESSAGE].
 * - 탭마다 중복 방지 키를 새로 만들고, 누른 순간의 가구 경로로 보낸다. 오프라인이면 보내지 않는다.
 * - 처음 값은 서버 응답의 메뉴별 `feedback`([com.fridge.manager.domain.model.RecommendedMenu.feedback]).
 */
object MenuFeedbackPolicy {
    const val LIKE_LABEL = "👍 좋아요"
    const val DISLIKE_LABEL = "👎 별로예요"
    const val FAILED_MESSAGE = "평가를 저장하지 못했어요"
    const val DISLIKE_MESSAGE = "다음 추천부터 덜 보여 드릴게요"

    /** Phase 269: 평가 버튼 아래 한 줄 — 왜 누르는지 알린다. */
    const val CAPTION = "평가하면 다음 추천에 반영돼요"

    /** 버튼 최소 높이(dp, 터치 영역). */
    const val MIN_TOUCH_DP = 48

    fun label(rating: MenuRating): String = when (rating) {
        MenuRating.LIKE -> LIKE_LABEL
        MenuRating.DISLIKE -> DISLIKE_LABEL
    }

    /** 지금 [current] 에서 [tapped] 를 누른 뒤의 평가 (같은 버튼이면 취소). */
    fun next(current: MenuRating?, tapped: MenuRating): MenuRating? = if (current == tapped) null else tapped

    /** 서버 기록할 추천·메뉴 위치를 알 때만 평가할 수 있다. */
    fun isEnabled(ref: CookedMenuRef): Boolean = ref.recommendationId > 0 && ref.menuIndex >= 0

    /** 화면에 보일 평가: 이번 실행에서 바꾼 값([override])이 있으면 그것, 없으면 서버 값. */
    fun effective(server: MenuRating?, override: MenuRatingOverride?): MenuRating? =
        if (override != null) override.rating else server

    /** 저장 성공 뒤 안내 (별로예요만). */
    fun successMessage(saved: MenuRating?): String? = if (saved == MenuRating.DISLIKE) DISLIKE_MESSAGE else null

    /** 버튼 상태 설명(접근성). */
    fun stateDescription(selected: Boolean): String = if (selected) "선택됨" else "선택 안 됨"
}

/** Phase 164: 화면에서 바꾼 평가(취소면 [rating] 이 `null`). */
data class MenuRatingOverride(val rating: MenuRating?)

/**
 * Phase 164: 평가 낙관적 갱신·되돌리기 상태. 같은 메뉴를 빠르게 여러 번 누르면 마지막 탭만 결과를 반영한다
 * (앞선 탭의 실패가 뒤 탭의 화면 값을 되돌리지 않게 [seq] 로 확인).
 */
class MenuFeedbackState {
    private val overrides = LinkedHashMap<CookedMenuRef, MenuRatingOverride>()
    private val seqs = HashMap<CookedMenuRef, Int>()

    fun snapshot(): Map<CookedMenuRef, MenuRatingOverride> = LinkedHashMap(overrides)

    /** 탭: 화면 값을 [rating] 으로 바꾸고 이 탭의 번호와 이전 값을 돌려준다. */
    fun begin(ref: CookedMenuRef, rating: MenuRating?): Pair<Int, MenuRatingOverride?> {
        val previous = overrides[ref]
        overrides[ref] = MenuRatingOverride(rating)
        val seq = (seqs[ref] ?: 0) + 1
        seqs[ref] = seq
        return seq to previous
    }

    /** 저장 성공: 마지막 탭이면 서버 값으로 맞춘다. */
    fun succeed(ref: CookedMenuRef, seq: Int, saved: MenuRating?): Boolean {
        if (seqs[ref] != seq) return false
        overrides[ref] = MenuRatingOverride(saved)
        return true
    }

    /** 저장 실패: 마지막 탭이면 이전 값으로 되돌린다. */
    fun fail(ref: CookedMenuRef, seq: Int, previous: MenuRatingOverride?): Boolean {
        if (seqs[ref] != seq) return false
        if (previous == null) overrides.remove(ref) else overrides[ref] = previous
        return true
    }
}
