package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.ConsumePresets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Phase 72: 진행 중인 동작을 다시 누르면 무시한다(두 번 눌러 생기는 중복 방지).
 * [active] 는 화면에서 버튼 비활성·진행 표시에 쓴다.
 */
class InFlightFlag {
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    /** 진행 중이 아니면 진행 중으로 바꾸고 `true`, 이미 진행 중이면 `false`. */
    fun tryStart(): Boolean = _active.compareAndSet(expect = false, update = true)

    fun finish() {
        _active.value = false
    }
}

/**
 * Phase 72: 가구 A 에서 시작한 동작의 결과가 가구 B 로 전환한 뒤에 도착하면 화면 상태에 반영하지 않는다.
 *
 * 기준은 저장된 현재 가구 id 다. 가구 전환은 새 id 를 먼저 저장한 뒤 화면 상태를 비우므로,
 * 저장 이후에 도착한 결과는 이 확인에서 걸러지고 그 전에 도착한 결과는 전환 때 비워진다.
 * 확인과 반영 사이에 중단 지점(suspend)이 없어야 한다.
 */
class CurrentHouseholdCheck(private val currentHouseholdId: suspend () -> Long?) {
    suspend fun isCurrent(householdId: Long): Boolean = currentHouseholdId() == householdId

    /** 시작한 가구가 아직 현재 가구일 때만 [block] 을 실행한다. 실행했으면 `true`. */
    suspend inline fun ifCurrent(householdId: Long, block: () -> Unit): Boolean {
        if (!isCurrent(householdId)) return false
        block()
        return true
    }
}

/**
 * Phase 79 [com.fridge.manager.core.coroutines.KeyedSerialRunner] 의 기존 이름.
 * Phase 107: 저장소도 장보기 체크 보내기에 같은 도구를 써서 `core.coroutines` 로 옮겼다.
 */
typealias KeyedSerialRunner<K> = com.fridge.manager.core.coroutines.KeyedSerialRunner<K>

/**
 * Phase 79: 수량 −/+ 결과. [current] 는 실행 시점의 최신 수량.
 * 결과가 0 이하이면 `null`(소비 완료로 처리), 아니면 소수 둘째 자리로 반올림한 새 수량.
 */
fun adjustedQuantity(current: Double, delta: Double): Double? {
    val next = ConsumePresets.round2(current + delta)
    return next.takeIf { it > 0.0 }
}
