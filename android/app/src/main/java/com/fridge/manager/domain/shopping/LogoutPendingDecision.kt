package com.fridge.manager.domain.shopping

/**
 * Phase 55 — 로그아웃 전에 보내지 못한 장보기 체크를 전송해 본 뒤 다음 동작을 정한다.
 *
 * - 남은 체크가 없으면 바로 정리한다.
 * - 남아 있으면 사용자에게 `보내지 못한 장보기 체크 N건이 있어요. 로그아웃하면 사라져요.` 를 묻는다.
 *
 * 세션 만료(Phase 53) 경로는 이미 토큰이 지워져 보낼 수도, 물을 수도 없으므로 이 판단을 거치지 않고 바로 정리한다.
 */
sealed interface LogoutPendingDecision {
    /** 남은 체크가 없음 → 바로 로그아웃 정리 */
    data object Proceed : LogoutPendingDecision

    /** 보내지 못한 체크 [unsentCount] 건이 남음 → 확인 대화상자 */
    data class ConfirmDiscard(val unsentCount: Int) : LogoutPendingDecision

    companion object {
        fun decide(unsentCount: Int): LogoutPendingDecision =
            if (unsentCount <= 0) Proceed else ConfirmDiscard(unsentCount)

        /** 확인 대화상자 본문 */
        fun discardMessage(unsentCount: Int): String =
            "보내지 못한 장보기 체크 ${unsentCount}건이 있어요. 로그아웃하면 사라져요."
    }
}
