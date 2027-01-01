package com.fridge.manager.ui.main

import com.fridge.manager.core.datastore.AiMenuPreferences
import com.fridge.manager.core.media.AiShareFiles
import com.fridge.manager.core.media.CameraTempFiles
import com.fridge.manager.core.media.EditSheetPhotoFiles
import java.io.File

/**
 * Phase 259: 로그아웃·세션 만료 뒤 기기에 남으면 안 되는 것(다음에 로그인하는 다른 계정에 이어지지 않게).
 *
 * - 사진 임시 폴더: 챗봇에 보낸 사본(`cache/ai_share`), 촬영 임시 파일(`cache/camera_photos`),
 *   수정 시트에서 고른 사진(`cache/edit_sheet_photos`). 평소에는 쓰고 나면 지우고 남은 것은 하루 뒤 지우지만,
 *   로그아웃하면 기다리지 않고 바로 비운다.
 * - 가구별 추천 조건(`menu_conditions_<가구 id>` — 직접 적은 `스타일` 글 포함)은 직접 로그아웃할 때 모두 지운다.
 */
object LogoutLeftovers {
    /** 로그아웃 때 안의 파일을 모두 지우는 캐시 폴더 이름. */
    val PHOTO_CACHE_DIR_NAMES: List<String> =
        listOf(AiShareFiles.DIR_NAME, CameraTempFiles.DIR_NAME, EditSheetPhotoFiles.DIR_NAME)

    /** Phase 265: 세션 만료 때는 이 시간 안에 바뀐 파일을 남긴다(지금 찍거나 보내는 중인 사진일 수 있다). */
    const val IN_USE_GRACE_MS = 2L * 60 * 1000

    /**
     * 설정 저장소 키가 가구별 추천 조건인지(`menu_conditions_12`). AI 엔진 선호 같은 다른 키는 남긴다.
     * Phase 265: 키 이름은 저장소([AiMenuPreferences])가 갖는다.
     */
    fun isMenuConditionsKey(name: String): Boolean = AiMenuPreferences.isMenuConditionsKey(name)

    /**
     * Phase 265: 이 파일을 지금 지워도 되는지.
     * 직접 로그아웃([keepRecent] 아님)이면 언제나 지우고, 세션 만료면 마지막으로 바뀐 지 [graceMs] 가 안 된 파일은 남긴다
     * (촬영 중인 임시 파일·챗봇 앱이 읽고 있는 사본). 시각이 앞으로 어긋난 파일(바뀐 시각이 지금보다 뒤)도 방금 바뀐 것으로 본다.
     * 남긴 파일은 쓰고 나면 평소처럼 지워지고, 그래도 남으면 앱 시작 때 하루 지난 것을 지운다.
     */
    fun shouldDeletePhotoCacheFile(
        lastModifiedMs: Long,
        nowMs: Long,
        keepRecent: Boolean,
        graceMs: Long = IN_USE_GRACE_MS,
    ): Boolean = !keepRecent || nowMs - lastModifiedMs >= graceMs

    /**
     * [cacheDir] 아래 사진 임시 폴더의 파일을 지우고 지운 개수를 돌려준다(폴더는 남긴다 — 다음 촬영에 다시 쓴다).
     * 폴더가 없거나 지우지 못한 파일이 있어도 예외를 내지 않는다. 다른 캐시 폴더(앱 업데이트 파일·사진 HTTP 캐시)는 건드리지 않는다.
     *
     * Phase 265: [keepRecent](세션 만료)면 방금 바뀐 파일은 남긴다([shouldDeletePhotoCacheFile]). 직접 로그아웃은 모두 지운다.
     */
    fun clearPhotoCaches(
        cacheDir: File,
        keepRecent: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): Int =
        PHOTO_CACHE_DIR_NAMES.sumOf { name ->
            File(cacheDir, name).listFiles().orEmpty().count { file ->
                runCatching {
                    when {
                        !shouldDeletePhotoCacheFile(file.lastModified(), nowMs, keepRecent) -> false
                        file.isDirectory -> file.deleteRecursively()
                        else -> file.delete()
                    }
                }.getOrDefault(false)
            }
        }
}

/** Phase 259: AI 에 무엇이 전달되는지 알리는 한 줄 안내. */
object AiDataNotice {
    /** 품목 메모 칸 아래. */
    const val MEMO_HELPER = "메모는 AI 메뉴 추천에 함께 전달돼요."

    /** `오늘 메뉴` 추천 조건 창. */
    const val MENU_INPUTS = "냉장고 재료 이름·수량·유통기한과 메모가 AI 추천에 쓰여요."
}
