package com.fridge.manager.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.fridge.manager.ui.main.SaveRequestUiState

/**
 * Phase 116: 뷰모델에 남은 저장 결과([SaveRequestUiState.results])를 한 번 반영한다.
 *
 * 저장을 누른 창([awaiting])만 [onResult] 를 받고, 결과는 누가 보든 지운다. 회전으로 다시 만든 창도 저장해 둔
 * [awaiting] 으로 결과를 받아 닫히거나 문구를 보여 준다(이전 화면의 콜백은 사라진 상태를 바꿀 뿐이라 쓰지 않음).
 */
@Composable
fun SaveResultEffect(
    key: String,
    awaiting: Boolean,
    saveState: SaveRequestUiState,
    onResult: (error: String?) -> Unit,
) {
    val result = saveState.results[key]
    val currentAwaiting by rememberUpdatedState(awaiting)
    val currentOnResult by rememberUpdatedState(onResult)
    val currentState by rememberUpdatedState(saveState)
    LaunchedEffect(key, result?.token) {
        val r = result ?: return@LaunchedEffect
        if (currentState.shouldApply(key, currentAwaiting)) currentOnResult(r.error)
        currentState.consume(key, r.token)
    }
}
