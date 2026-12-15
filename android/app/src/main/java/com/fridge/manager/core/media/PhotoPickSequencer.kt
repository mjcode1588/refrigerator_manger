package com.fridge.manager.core.media

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Phase 88: 사진 고르기(카메라·앨범)마다 번호를 매겨, 압축이 끝났을 때 그 번호가 아직 최신일 때만 결과를 쓴다.
 *
 * - 새로 고를 때마다 [begin] 으로 번호를 올린다 → 두 장을 연달아 고르면 늦게 끝난 앞 사진은 버린다.
 * - 사진을 지우거나 입력을 비우면 [invalidate] 로 번호를 올린다 → 압축 중이던 사진이 되살아나지 않는다.
 * - [isBusy] 는 최신 선택이 아직 압축 중일 때만 `true` (지운 뒤에는 진행 표시를 바로 내림).
 */
@Stable
class PhotoPickSequencer {
    var generation by mutableIntStateOf(0)
        private set
    private var runningToken by mutableIntStateOf(NONE)

    val isBusy: Boolean
        get() = runningToken != NONE && runningToken == generation

    /** 새 선택을 시작하고 그 번호를 돌려준다. */
    fun begin(): Int {
        generation++
        runningToken = generation
        return generation
    }

    /** 사진을 지우거나 비울 때: 진행 중인 선택 결과를 버리게 한다. */
    fun invalidate() {
        generation++
    }

    fun isCurrent(token: Int): Boolean = token == generation

    /** 압축이 끝났을 때 부른다. [token] 이 최신이면 진행 표시를 내리고 `true`(결과를 써도 됨). */
    fun finish(token: Int): Boolean {
        if (token != generation) return false
        runningToken = NONE
        return true
    }

    private companion object {
        const val NONE = -1
    }
}
