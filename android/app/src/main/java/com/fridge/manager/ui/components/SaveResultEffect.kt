package com.fridge.manager.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.fridge.manager.ui.main.RestoredSaveAwait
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
    /**
     * Phase 140: 창이 처음 만들어질 때(복원 포함) 기다리던 중인데 뷰모델에 진행 중 표시도 결과도 없으면
     * 앱이 종료돼 저장 추적이 사라진 것 — 한 번 부른다([RestoredSaveAwait]). `null` 이면 보지 않는다.
     */
    onLost: (() -> Unit)? = null,
    onResult: (error: String?) -> Unit,
) {
    val result = saveState.results[key]
    val currentAwaiting by rememberUpdatedState(awaiting)
    val currentOnResult by rememberUpdatedState(onResult)
    val currentState by rememberUpdatedState(saveState)
    val currentOnLost by rememberUpdatedState(onLost)
    LaunchedEffect(key) {
        // 첫 구성 때의 값으로만 판단한다(저장을 누른 직후에는 뷰모델이 이미 진행 중 표시를 켰음)
        if (RestoredSaveAwait.isLost(awaiting, key, saveState)) currentOnLost?.invoke()
    }
    LaunchedEffect(key, result?.token) {
        val r = result ?: return@LaunchedEffect
        if (currentState.shouldApply(key, currentAwaiting)) currentOnResult(r.error)
        currentState.consume(key, r.token)
    }
}
