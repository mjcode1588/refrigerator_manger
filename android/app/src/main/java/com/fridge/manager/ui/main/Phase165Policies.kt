package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.MenuRating

/**
 * Phase 165: 메뉴 평가를 메뉴([CookedMenuRef])마다 하나씩 보내는 상태 기계.
 *
 * Phase 164 는 탭마다 요청을 따로 보내 `좋아요` 뒤 바로 `취소`하면 두 요청이 겹쳐 서버에 좋아요가 남을 수 있었다.
 * - 보내는 중이 아니면 탭한 값을 바로 보낸다([tap] 이 [Step.Send]).
 * - 보내는 중에 누르면 화면만 바꾸고 마지막 값(원하는 값)만 기억한다([tap] 이 `null`).
 * - 보낸 요청이 끝나면([succeeded]·[failed]) 원하는 값이 보낸 값과 다를 때만 그 값을 한 번 더 보낸다(새 중복 방지 키).
 * - 끝까지 실패하면 마지막으로 서버가 확인한 값으로 되돌리고 [MenuFeedbackPolicy.FAILED_MESSAGE].
 * - 가구가 바뀌었으면(`sameHousehold = false`) 남은 값은 버리고 확인된 값으로 되돌린다.
 * - 안내는 마지막 원하는 값 기준(별로예요를 최종 저장했을 때만 [MenuFeedbackPolicy.DISLIKE_MESSAGE]).
 */
class FeedbackSendQueue {
    sealed interface Step {
        /** [rating] 을 보낸다 (요청마다 새 중복 방지 키). */
        data class Send(val rating: MenuRating?) : Step

        /** 이 메뉴의 보내기가 끝났다. [message] 가 있으면 띄운다. */
        data class Settled(val message: String?) : Step
    }

    private class Slot(var confirmed: MenuRatingOverride?, var sending: MenuRating?, var desired: MenuRating?)

    private val overrides = LinkedHashMap<CookedMenuRef, MenuRatingOverride>()
    private val slots = HashMap<CookedMenuRef, Slot>()

    fun snapshot(): Map<CookedMenuRef, MenuRatingOverride> = LinkedHashMap(overrides)

    fun isInFlight(ref: CookedMenuRef): Boolean = slots.containsKey(ref)

    /** Phase 186: 지금 보내는 중이 아닌(서버에 반영이 끝난) 화면 값들. 목록을 새로 받기 직전에 찍어 둔다. */
    fun settledSnapshot(): Map<CookedMenuRef, MenuRatingOverride> = overrides.filterKeys { it !in slots }

    /**
     * Phase 186: 목록을 새로 받았으면 그 전에 끝난 화면 값은 버려 서버 값(다른 가족의 평가 포함)이 보이게 한다.
     * 찍어 둔 뒤 다시 누른 메뉴(값이 바뀌었거나 보내는 중)는 남긴다. 버린 것이 있으면 `true`.
     */
    fun dropSettled(snapshot: Map<CookedMenuRef, MenuRatingOverride>): Boolean {
        var dropped = false
        for ((ref, value) in snapshot) {
            if (ref !in slots && overrides[ref] === value) {
                overrides.remove(ref)
                dropped = true
            }
        }
        return dropped
    }

    /** Phase 270: 그 자리의 메뉴가 다른 요리로 바뀌었다 — 예전 메뉴의 화면 값·보내는 중 기록을 버린다. */
    fun forget(ref: CookedMenuRef): Boolean {
        val hadSlot = slots.remove(ref) != null
        val hadOverride = overrides.remove(ref) != null
        return hadSlot || hadOverride
    }

    /** 탭: 화면 값을 [rating] 으로 바꾼다. 지금 보내야 하면 [Step.Send], 보내는 중이면 `null`(끝난 뒤 처리). */
    fun tap(ref: CookedMenuRef, rating: MenuRating?): Step.Send? {
        val previous = overrides[ref]
        overrides[ref] = MenuRatingOverride(rating)
        val slot = slots[ref]
        if (slot != null) {
            slot.desired = rating
            return null
        }
        slots[ref] = Slot(confirmed = previous, sending = rating, desired = rating)
        return Step.Send(rating)
    }

    /** 보낸 요청 성공 (서버 값 [saved]). 원하는 값이 다르고 같은 가구면 다음 [Step.Send]. */
    fun succeeded(ref: CookedMenuRef, saved: MenuRating?, sameHousehold: Boolean): Step {
        val slot = slots[ref] ?: return Step.Settled(null)
        slot.confirmed = MenuRatingOverride(saved)
        if (slot.desired != saved && sameHousehold) {
            slot.sending = slot.desired
            return Step.Send(slot.desired)
        }
        slots.remove(ref)
        overrides[ref] = MenuRatingOverride(saved)
        return if (slot.desired == saved) {
            Step.Settled(MenuFeedbackPolicy.successMessage(saved))
        } else {
            Step.Settled(MenuFeedbackPolicy.FAILED_MESSAGE)
        }
    }

    /** 보낸 요청 실패. 그 사이 원하는 값이 바뀌었고 같은 가구면 그 값을 보내고, 아니면 확인된 값으로 되돌린다. */
    fun failed(ref: CookedMenuRef, sameHousehold: Boolean): Step {
        val slot = slots[ref] ?: return Step.Settled(null)
        if (slot.desired != slot.sending && sameHousehold) {
            slot.sending = slot.desired
            return Step.Send(slot.desired)
        }
        slots.remove(ref)
        val confirmed = slot.confirmed
        if (confirmed == null) overrides.remove(ref) else overrides[ref] = confirmed
        return Step.Settled(MenuFeedbackPolicy.FAILED_MESSAGE)
    }
}
