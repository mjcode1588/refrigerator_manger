package com.fridge.manager.core.datastore

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Phase 53: 토큰 갱신이 거절(401/403)되어 세션이 끝났음을 화면 쪽에 알린다.
 *
 * 네트워크 계층(`TokenAuthenticator`)은 토큰만 지울 수 있으므로, Room 캐시·알림 예약·화면 상태 정리는
 * 이 신호를 구독하는 `MainViewModel` 이 수행한다.
 *
 * Phase 64: 버퍼 없는 이벤트는 구독자가 없을 때 사라지므로, "처리하지 않은 만료가 있음" 상태([expiredPending])로 바꿨다.
 * 구독을 늦게 시작해도 값이 남아 있어 다음 구독 때 처리되고, 처리하는 쪽이 [consumeExpired] 로 한 번만 가져간다
 * (먼저 가져간 쪽만 `true`). 처리한 뒤에는 다시 울리지 않으며, 로그인 직전에도 남은 만료를 먼저 처리하므로
 * 새 로그인 뒤에 이전 만료가 새 세션을 지우는 일이 없다.
 */
@Singleton
class SessionEvents @Inject constructor() {
    private val _expiredPending = MutableStateFlow(false)
    val expiredPending: StateFlow<Boolean> = _expiredPending.asStateFlow()

    fun notifyExpired() {
        _expiredPending.value = true
    }

    /** 처리하지 않은 만료가 있으면 내리고 `true`. 여러 곳에서 불러도 한 곳만 `true` 를 받는다. */
    fun consumeExpired(): Boolean = _expiredPending.compareAndSet(expect = true, update = false)
}
