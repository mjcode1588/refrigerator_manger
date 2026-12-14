package com.fridge.manager.domain.usecase

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.time.LocalDate

/**
 * Phase 53: D-day 계산 기준이 되는 오늘 날짜(KST).
 *
 * 품목 목록은 Room 이 새 값을 낼 때만 D-day 를 다시 계산하므로, 앱을 켜 둔 채 자정을 넘기면
 * 어제 기준 D-day 가 그대로 남는다. 화면 복귀(`ON_START`) 때 [refresh] 를 불러 날짜가 바뀌었으면
 * 새 값을 내보내고, 이 값을 품목 목록 Flow 에 묶어 D-day·임박 개수를 다시 계산한다.
 */
class KstToday(private val clock: Clock = Clock.systemUTC()) {
    private val _today = MutableStateFlow(now())
    val today: StateFlow<LocalDate> = _today.asStateFlow()

    /** 날짜가 바뀌었을 때만 새 값을 내보낸다(StateFlow 는 같은 값을 다시 내보내지 않음). */
    fun refresh() {
        _today.value = now()
    }

    private fun now(): LocalDate = LocalDate.now(clock.withZone(CalculateDDayUseCase.KST_ZONE))
}
