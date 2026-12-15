package com.fridge.manager.ui.main

import com.fridge.manager.core.diagnostics.ServerConnectionState
import com.fridge.manager.domain.model.HouseholdInfo

/**
 * Phase 84: 연결 화면의 `저장된 목록 보기`(오프라인·점검 중 진입).
 *
 * 로그인·가구 정보가 있으면 서버 확인(`/health`)이 실패해도 기기에 저장된 목록으로 들어갈 수 있다.
 * 강제 업데이트가 필요하면 들어가지 않는다(계속 연결 화면에서 업데이트 안내).
 */
object OfflineEntryPolicy {
    fun canEnter(state: ServerConnectionState, hasToken: Boolean, householdId: Long?): Boolean =
        state is ServerConnectionState.Failed && !state.isForceUpdate && hasToken && householdId != null

    /**
     * 메인 화면 상단 배너 문구. 연결되면 `null`(배너 숨김).
     * 다시 확인 중에는 확인 중 문구를, 실패면 실패 원인(점검 안내 포함)을 보여 준다.
     */
    fun bannerText(state: ServerConnectionState): String? = when (state) {
        is ServerConnectionState.Connected -> null
        is ServerConnectionState.Checking -> "서버 연결을 다시 확인하고 있어요. 저장된 목록을 보여 드리는 중이에요."
        is ServerConnectionState.Failed -> {
            val reason = if (state.isMaintenance) state.detail else state.title
            "$reason · 저장된 목록만 볼 수 있어요. 바꾼 내용은 연결된 뒤에 보낼 수 있어요."
        }
    }
}

/**
 * Phase 84: 가구 목록을 다시 받은 뒤 현재 가구를 어떻게 할지.
 * 내보내졌거나 가구가 삭제되면 목록에 현재 가구가 없다.
 */
sealed interface HouseholdMembershipDecision {
    /** 현재 가구가 목록에 있음 — 그대로 둔다 */
    data object Keep : HouseholdMembershipDecision

    /** 현재 가구가 없고 다른 가구가 있음 — 첫 가구로 바꾼다 */
    data class SwitchTo(val householdId: Long) : HouseholdMembershipDecision

    /** 남은 가구가 없음 — 가구 선택(만들기·참여) 단계로 */
    data object NoHousehold : HouseholdMembershipDecision

    companion object {
        fun decide(currentHouseholdId: Long, households: List<HouseholdInfo>): HouseholdMembershipDecision {
            if (households.any { it.id == currentHouseholdId }) return Keep
            val first = households.firstOrNull() ?: return NoHousehold
            return SwitchTo(first.id)
        }
    }
}

/**
 * Phase 84: 앱 시작 때 토큰은 있는데 가구 id 가 없는 경우의 가구 다시 확인 상태.
 * 실패하면 가구 선택 단계에서 `다시 확인`·`로그아웃`을 보여 주고, 가구 만들기·참여는 막는다
 * (가구가 있는 사용자가 가구를 하나 더 만들지 않게).
 */
sealed interface HouseholdRecheckState {
    data object Idle : HouseholdRecheckState
    data object Checking : HouseholdRecheckState
    data class Failed(val message: String) : HouseholdRecheckState
}
