package com.fridge.manager.ui.main

import kotlinx.serialization.Serializable

/**
 * Phase 140: 앱이 백그라운드에서 종료된 뒤 복원할 때의 안내 문구.
 */
object RestoreNotices {
    /** 등록을 누른 채 종료돼 직전 등록이 끝났는지 모를 때(등록 버튼 위 오류 자리). */
    const val SUBMIT_IN_FLIGHT = "직전 등록이 끝났는지 냉장고에서 확인한 뒤 다시 등록하세요."

    /** Phase 116 생성 창이 저장 결과를 기다리던 중 종료됐을 때. */
    const val SAVE_IN_FLIGHT = "직전 저장이 끝났는지 확인한 뒤 다시 저장하세요."

    /** 사진이 붙어 있던 초안을 되살렸지만 사진 바이트는 저장하지 않아 빠졌을 때. */
    const val PHOTO_DROPPED = "앱이 다시 시작돼 사진이 빠졌어요. 다시 넣어 주세요."
}

/**
 * Phase 140: 등록 초안의 중복 방지 키 저장 형태([IdempotencyKeyHolder] 의 키·지문·만든 시각).
 * 되살린 뒤 같은 내용으로 다시 등록하면 같은 키를 써서(10분 안) 서버가 처음 응답을 돌려준다.
 */
@Serializable
data class SavedIdempotencyKey(
    val key: String,
    val fingerprint: String,
    val createdAtMs: Long,
)

/**
 * Phase 140: 저장을 눌러 결과를 기다리던 창([awaiting])이 되살아났는데 뷰모델에 진행 중 표시도 결과도 없으면
 * 앱이 종료돼 저장 추적이 사라진 것이다(회전이면 뷰모델이 남아 둘 중 하나가 있다).
 */
object RestoredSaveAwait {
    fun isLost(awaiting: Boolean, key: String, saveState: SaveRequestUiState): Boolean =
        awaiting && !saveState.isSaving(key) && saveState.results[key] == null
}

/**
 * Phase 140: 초안에 남은 AI 공유 사본 경로를 되살릴지. 파일이 아직 있으면 다시 맡아 나중에 지우고,
 * 없으면 버린다.
 */
object AiShareFileRestore {
    fun adopt(path: String?, exists: (String) -> Boolean): String? =
        path?.takeIf { it.isNotBlank() && exists(it) }
}
