package com.fridge.manager.core.media

import java.io.File
import java.security.MessageDigest

/**
 * Phase 116: 품목 수정 시트에서 새로 고른 사진을 저장 상태 대신 캐시 파일(`cache/edit_sheet_photos`)에 둔다.
 *
 * 저장 상태 묶음(Bundle)은 활동 전체가 약 1MB 를 나눠 쓰므로 사진 바이트를 넣으면 백그라운드 전환 때
 * `TransactionTooLargeException` 으로 앱이 죽을 수 있다. 저장 상태에는 파일 이름 키([keyOf])만 넣고,
 * 복원할 때 파일을 다시 읽는다(없으면 새 사진은 빠진 것으로 본다).
 *
 * 키는 두 사진 바이트의 SHA-256 이라 같은 사진을 여러 번 저장해도 파일이 하나만 생기고(이미 있으면 쓰지 않음),
 * 복원한 사진도 같은 키를 가진다. 시트를 저장·취소로 닫거나 사진을 바꾸면 [delete] 로 지우고,
 * 지우지 못하고 남은 파일은 앱 시작 때 [cleanupStale] 이 하루 뒤 지운다.
 */
object EditSheetPhotoFiles {
    const val DIR_NAME = "edit_sheet_photos"
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000

    private const val DETAIL_SUFFIX = "-detail.webp"
    private const val THUMB_SUFFIX = "-thumb.webp"

    fun dir(cacheDir: File): File = File(cacheDir, DIR_NAME)

    /** 두 사진 바이트로 만든 파일 이름 키(소문자 16진수 64자). */
    fun keyOf(photos: CompressedItemPhotos): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(photos.detailBytes.size.toString().toByteArray())
        digest.update(':'.code.toByte())
        digest.update(photos.detailBytes)
        digest.update(photos.thumbBytes)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** 키가 이 저장기가 만든 형식인지(저장 상태에서 읽은 값으로 다른 경로를 열지 않게). */
    fun isValidKey(key: String): Boolean = key.length == 64 && key.all { it in '0'..'9' || it in 'a'..'f' }

    /**
     * 사진을 파일로 쓰고 키를 돌려준다. 이미 있으면 다시 쓰지 않는다. 비었거나 쓰지 못하면 `null`
     * (그때는 회전 뒤 새 사진만 빠진다 — Phase 108 과 같은 결과).
     */
    fun write(cacheDir: File, photos: CompressedItemPhotos): String? {
        if (photos.detailBytes.isEmpty() || photos.thumbBytes.isEmpty()) return null
        val key = keyOf(photos)
        return try {
            val dir = dir(cacheDir)
            if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) return null
            writeIfMissing(File(dir, key + DETAIL_SUFFIX), photos.detailBytes)
            writeIfMissing(File(dir, key + THUMB_SUFFIX), photos.thumbBytes)
            key
        } catch (err: java.io.IOException) {
            null
        } catch (err: SecurityException) {
            null
        }
    }

    /** 저장해 둔 사진을 읽는다. 키가 이상하거나 파일 하나라도 없으면 `null`(새 사진 빠짐). */
    fun read(cacheDir: File, key: String?): CompressedItemPhotos? {
        if (key == null || !isValidKey(key)) return null
        return try {
            val detail = File(dir(cacheDir), key + DETAIL_SUFFIX)
            val thumb = File(dir(cacheDir), key + THUMB_SUFFIX)
            if (!detail.isFile || !thumb.isFile) return null
            val detailBytes = detail.readBytes()
            val thumbBytes = thumb.readBytes()
            if (detailBytes.isEmpty() || thumbBytes.isEmpty()) null
            else CompressedItemPhotos(detailBytes = detailBytes, thumbBytes = thumbBytes)
        } catch (err: java.io.IOException) {
            null
        } catch (err: SecurityException) {
            null
        }
    }

    /** 이 사진의 파일을 지운다(없으면 아무것도 하지 않음). */
    fun delete(cacheDir: File, photos: CompressedItemPhotos?) {
        if (photos == null) return
        deleteKey(cacheDir, keyOf(photos))
    }

    fun deleteKey(cacheDir: File, key: String) {
        if (!isValidKey(key)) return
        runCatching { File(dir(cacheDir), key + DETAIL_SUFFIX).delete() }
        runCatching { File(dir(cacheDir), key + THUMB_SUFFIX).delete() }
    }

    /** 앱 시작 때 하루 넘게 남은 파일을 지운다(시트가 열린 채 앱이 종료돼 지우지 못한 파일). 지운 개수. */
    fun cleanupStale(cacheDir: File, nowMs: Long = System.currentTimeMillis(), maxAgeMs: Long = MAX_AGE_MS): Int {
        val files = dir(cacheDir).listFiles().orEmpty()
        return files.count { file ->
            file.isFile && nowMs - file.lastModified() > maxAgeMs && file.delete()
        }
    }

    /**
     * 시트가 화면에서 빠질 때 파일을 지울지. 활동이 살아 있으면(저장·취소로 닫힘, 사진 바꿈) 지운다.
     * 활동이 없어지는 중이면 회전·시스템 종료 뒤 복원에 쓰이므로 남기고, 사용자가 끝낸 경우(`finishing`,
     * 구성 변경 아님)만 지운다.
     * Phase 123: Android 10+는 컴포지션이 정리되는 `ON_DESTROY` 시점에 `isDestroyed`가 아직 거짓이므로
     * 구성 변경(회전)을 가장 먼저 보고, `activityDestroyed`에는 수명 주기 상태(DESTROYED)도 함께 넘긴다.
     */
    fun shouldDeleteOnDispose(activityDestroyed: Boolean, finishing: Boolean, changingConfigurations: Boolean): Boolean =
        !changingConfigurations && (finishing || !activityDestroyed)

    private fun writeIfMissing(file: File, bytes: ByteArray) {
        if (file.isFile && file.length() == bytes.size.toLong()) {
            // 같은 키면 같은 내용 — 수정 시각만 새로 해 하루 정리에서 빠지게 한다
            file.setLastModified(System.currentTimeMillis())
            return
        }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) {
                tmp.delete()
                throw java.io.IOException("rename failed: ${file.name}")
            }
        }
    }
}
