package com.fridge.manager.domain.menu

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Phase 84: 진행 중인 AI 메뉴 추천을 기억한다.
 *
 * 추천 요청(`POST`) 뒤 상태 확인이 끊기거나 시간 초과로 끝나도 서버에서는 추천이 계속 진행되어 하루 사용량이
 * 차감된다. `다시 시도`가 새 추천을 요청하면 사용량을 두 번 쓰므로, 진행 중인 추천 id 를 가구와 함께 기억해 두고
 * 다음 시도에서는 먼저 그 추천의 상태를 확인([resumeIdFor])한다. 끝난 상태(성공·실패)를 받으면 지운다.
 */
class PendingMenuRecommendation {
    data class Entry(val householdId: Long, val recommendationId: Long)

    private val _pending = MutableStateFlow<Entry?>(null)

    /** 화면 표시용(진행 중 추천이 있으면 한도에 닿아도 `다시 시도`로 이어서 확인할 수 있게) */
    val pending: StateFlow<Entry?> = _pending.asStateFlow()

    /** 진행 중(`PENDING`·`RUNNING`) 추천을 기억한다. 다른 가구 것이 있었으면 바꾼다. */
    fun track(householdId: Long, recommendationId: Long) {
        _pending.value = Entry(householdId, recommendationId)
    }

    /** 이 가구에서 이어서 확인할 추천 id. 없으면 `null`. */
    fun resumeIdFor(householdId: Long): Long? =
        _pending.value?.takeIf { it.householdId == householdId }?.recommendationId

    /** 끝난(또는 없어진) 추천이면 지운다. 그사이 다른 추천을 기억했으면 그대로 둔다. */
    fun clear(recommendationId: Long) {
        _pending.update { if (it?.recommendationId == recommendationId) null else it }
    }

    fun clearAll() {
        _pending.value = null
    }

    companion object {
        /** 서버가 아직 추천을 만드는 중인 상태 */
        fun isInProgress(status: String): Boolean = status != "SUCCEEDED" && status != "FAILED"
    }
}

/**
 * Phase 84: 상태 확인(폴링) 중 연속 오류 처리. 최대 [MAX_RETRIES]번까지 다시 확인하며 `(n/3)`으로 보여 주고,
 * 그다음 오류에서 멈춘다. 화면 표시와 멈추는 기준이 같은 상수를 쓰게 한다.
 */
object MenuPollRetry {
    const val MAX_RETRIES = 3

    /** 연속 [consecutiveErrors]번째 오류 뒤 보여 줄 문구. 더 다시 확인하지 않고 멈춰야 하면 `null`. */
    fun stageAfterError(consecutiveErrors: Int): String? =
        if (consecutiveErrors > MAX_RETRIES) null else "네트워크 재연결 중... ($consecutiveErrors/$MAX_RETRIES)"
}
