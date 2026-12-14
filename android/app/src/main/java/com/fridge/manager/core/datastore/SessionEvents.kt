package com.fridge.manager.core.datastore

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Phase 53: 토큰 갱신이 거절(401/403)되어 세션이 끝났음을 화면 쪽에 알린다.
 *
 * 네트워크 계층(`TokenAuthenticator`)은 토큰만 지울 수 있으므로, Room 캐시·알림 예약·화면 상태 정리는
 * 이 이벤트를 구독하는 `MainViewModel` 이 로그아웃과 같은 절차로 수행한다.
 */
@Singleton
class SessionEvents @Inject constructor() {
    private val _expired = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val expired: SharedFlow<Unit> = _expired.asSharedFlow()

    fun notifyExpired() {
        _expired.tryEmit(Unit)
    }
}
