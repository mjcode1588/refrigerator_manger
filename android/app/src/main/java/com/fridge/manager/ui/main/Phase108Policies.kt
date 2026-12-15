package com.fridge.manager.ui.main

import com.fridge.manager.core.error.UserFacingException
import com.fridge.manager.core.media.CompressedItemPhotos
import kotlinx.coroutines.CancellationException

/**
 * Phase 108: 사진 고르기 한 번(카메라·앨범 → 압축)의 마무리 규칙.
 *
 * 압축은 화면이 아닌 뷰모델 범위에서 돌지만(등록 탭), 어느 범위에서 돌든 끝나는 모든 길
 * (성공·실패·취소)에서 다음을 보장한다.
 * - 임시 파일(카메라 촬영본)은 항상 지운다([deleteTemp]).
 * - 진행 표시(압축 중)는 항상 내린다. 성공이면 [accept](최신 선택일 때만 결과를 넣고 표시를 내림),
 *   실패·취소면 [release](최신 선택이면 표시를 내리고 `true`).
 * - 실패 문구는 최신 선택일 때만 [onError] 로 알린다([PhotoErrorText] 규칙). 취소는 문구 없이 다시 던진다.
 */
object PhotoPickRun {
    suspend fun <T> run(
        compress: suspend () -> T,
        deleteTemp: () -> Unit,
        accept: (T) -> Unit,
        release: () -> Boolean,
        onError: (String) -> Unit,
    ) {
        var settled = false
        try {
            val result = try {
                Result.success(compress())
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                Result.failure(err)
            } finally {
                runCatching { deleteTemp() }
            }
            result.onSuccess {
                settled = true
                accept(it)
            }.onFailure { err ->
                settled = true
                if (release()) onError(PhotoErrorText.of(err))
            }
        } finally {
            // 취소(화면 이탈·뷰모델 정리)나 예상 밖 오류로 위에서 끝내지 못했으면 표시만 내린다
            if (!settled) release()
        }
    }
}

/**
 * Phase 108: 사진 처리 실패 문구. 앱이 만든 한국어 문구(`UserFacingException`, 압축기의 알려진 오류 포함)만
 * 원문을 보여 주고, 그 밖의 시스템 예외(영문·URI가 들어갈 수 있음)는 기본 문구로 바꾼다.
 */
object PhotoErrorText {
    const val DEFAULT = "이미지를 처리할 수 없습니다."
    const val CAMERA_DEFAULT = "카메라를 실행할 수 없습니다."

    fun of(err: Throwable, fallback: String = DEFAULT): String {
        val message = err.message
        return if (err is UserFacingException && !message.isNullOrBlank()) message else fallback
    }
}

/**
 * Phase 108: 등록·묶음 추가 버튼의 `등록 중` 표시. 첫 일시 중단(저장소 읽기) 전에 같은 줄에서 켜야
 * 빠른 두 번 누름이 두 번 보내지지 않는다.
 */
object DraftSubmitGate {
    /** 이미 등록 중이면 `false`(무시). 아니면 바로 `등록 중`을 켜고 이전 오류를 지운 뒤 `true`. */
    fun tryBegin(draft: AddItemDraftState): Boolean {
        if (draft.isSubmitting) return false
        draft.isSubmitting = true
        draft.submitError = null
        return true
    }

    /** 보내기 전에 끝난 경우(가구 없음 등) 표시만 내린다. */
    fun abort(draft: AddItemDraftState) {
        draft.isSubmitting = false
    }
}

/**
 * Phase 108: 수정 시트에서 새로 고른 사진을 회전(화면 다시 만들기)에도 유지하기 위한 저장 규칙.
 *
 * Phase 116: 바이트는 저장 상태 묶음이 아니라 캐시 파일(`EditSheetPhotoFiles`)에 쓰고 묶음에는 파일 키만 넣는다.
 * 예전 400KB 상한은 다른 상태와 합쳐 약 1MB 한도를 넘길 수 있어(백그라운드 전환 때 앱 종료) 없앴다.
 * 두 사진이 모두 있을 때만 저장한다.
 */
object EditSheetPhotoSaving {
    fun shouldSave(photos: CompressedItemPhotos?): Boolean =
        photos != null &&
            photos.detailBytes.isNotEmpty() &&
            photos.thumbBytes.isNotEmpty()
}
