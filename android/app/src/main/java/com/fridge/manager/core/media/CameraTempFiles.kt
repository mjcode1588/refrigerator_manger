package com.fridge.manager.core.media

import android.content.ActivityNotFoundException
import java.io.File

/**
 * Phase 88: 카메라 촬영용 임시 파일(`cache/camera_photos`)과 카메라·앨범 실행 실패 처리.
 */
object CameraTempFiles {
    const val DIR_NAME = "camera_photos"
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000

    const val CAMERA_UNAVAILABLE = "카메라 앱을 열 수 없어요. 앨범에서 사진을 골라 주세요."
    const val GALLERY_UNAVAILABLE = "사진을 고를 수 있는 앱을 열 수 없어요."

    fun dir(cacheDir: File): File = File(cacheDir, DIR_NAME)

    /**
     * 앱 시작 때 하루 넘게 남은 촬영 임시 파일을 지운다(촬영 중 앱이 종료돼 지우지 못한 파일).
     * 방금 만든 파일은 카메라 앱이 쓰고 있을 수 있어 남긴다. 지운 개수를 돌려준다.
     */
    fun cleanupStale(cacheDir: File, nowMs: Long = System.currentTimeMillis(), maxAgeMs: Long = MAX_AGE_MS): Int {
        val files = dir(cacheDir).listFiles().orEmpty()
        return files.count { file ->
            file.isFile && nowMs - file.lastModified() > maxAgeMs && file.delete()
        }
    }

    /**
     * 카메라·앨범 실행. 기기에 처리할 앱이 없거나 정책으로 막혀 실행 예외가 나면 앱을 종료하지 않고
     * [onFailure] 로 안내 문구를 넘긴다(촬영 임시 파일은 호출 측이 지움). 실행했으면 `true`.
     */
    inline fun launchSafely(unavailableMessage: String, onFailure: (String) -> Unit, launch: () -> Unit): Boolean =
        try {
            launch()
            true
        } catch (err: ActivityNotFoundException) {
            onFailure(unavailableMessage)
            false
        } catch (err: SecurityException) {
            onFailure(unavailableMessage)
            false
        } catch (err: IllegalStateException) {
            onFailure(unavailableMessage)
            false
        }
}
