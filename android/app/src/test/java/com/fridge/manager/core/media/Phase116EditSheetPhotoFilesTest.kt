package com.fridge.manager.core.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Phase116EditSheetPhotoFilesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun photos(seed: Byte, size: Int = 500 * 1024) =
        CompressedItemPhotos(ByteArray(size) { seed }, ByteArray(20 * 1024) { (seed + 1).toByte() })

    @Test
    fun writeStoresOnlyKeyAndReadRestoresBytes() {
        val cache = tmp.newFolder("cache")
        val p = photos(7)
        val key = EditSheetPhotoFiles.write(cache, p)
        assertNotNull(key)
        // 저장 상태에는 64자 키만 들어간다(사진 크기와 상관없음)
        assertEquals(64, key!!.length)
        assertTrue(EditSheetPhotoFiles.isValidKey(key))
        val restored = EditSheetPhotoFiles.read(cache, key)
        assertNotNull(restored)
        assertArrayEquals(p.detailBytes, restored!!.detailBytes)
        assertArrayEquals(p.thumbBytes, restored.thumbBytes)
        // 같은 사진을 다시 저장해도 같은 키·파일 두 개
        assertEquals(key, EditSheetPhotoFiles.write(cache, restored))
        assertEquals(2, EditSheetPhotoFiles.dir(cache).listFiles()!!.size)
    }

    @Test
    fun missingFilesOrBadKeyDropPhoto() {
        val cache = tmp.newFolder("cache")
        val p = photos(3)
        val key = EditSheetPhotoFiles.write(cache, p)!!
        EditSheetPhotoFiles.delete(cache, p)
        assertNull(EditSheetPhotoFiles.read(cache, key))
        assertNull(EditSheetPhotoFiles.read(cache, null))
        assertNull(EditSheetPhotoFiles.read(cache, "../../etc/passwd"))
        assertFalse(EditSheetPhotoFiles.isValidKey("ABC"))
        // 빈 사진은 쓰지 않는다
        assertNull(EditSheetPhotoFiles.write(cache, CompressedItemPhotos(ByteArray(0), ByteArray(3))))
    }

    @Test
    fun cleanupStaleRemovesOnlyOldFiles() {
        val cache = tmp.newFolder("cache")
        val now = System.currentTimeMillis()
        EditSheetPhotoFiles.write(cache, photos(1))
        val dir = EditSheetPhotoFiles.dir(cache)
        val old = File(dir, "old-detail.webp").apply { writeBytes(byteArrayOf(1)) }
        old.setLastModified(now - EditSheetPhotoFiles.MAX_AGE_MS - 60_000)
        assertEquals(1, EditSheetPhotoFiles.cleanupStale(cache, nowMs = now))
        assertFalse(old.exists())
        assertEquals(2, dir.listFiles()!!.size)
        // 폴더가 없어도 문제없다
        assertEquals(0, EditSheetPhotoFiles.cleanupStale(tmp.newFolder("empty")))
    }

    @Test
    fun deleteOnDisposeOnlyWhenNotRestoring() {
        // 활동이 살아 있으면(저장·취소로 닫힘, 사진 바꿈) 지운다
        assertTrue(EditSheetPhotoFiles.shouldDeleteOnDispose(activityDestroyed = false, finishing = false, changingConfigurations = false))
        // 회전: 남긴다
        assertFalse(EditSheetPhotoFiles.shouldDeleteOnDispose(activityDestroyed = true, finishing = false, changingConfigurations = true))
        // 시스템이 활동만 없앰(나중에 복원): 남긴다
        assertFalse(EditSheetPhotoFiles.shouldDeleteOnDispose(activityDestroyed = true, finishing = false, changingConfigurations = false))
        // 사용자가 앱을 끝냄: 지운다
        assertTrue(EditSheetPhotoFiles.shouldDeleteOnDispose(activityDestroyed = true, finishing = true, changingConfigurations = false))
        // Phase 123: Android 10+ 회전 — 정리 시점에 isDestroyed가 아직 거짓이어도 구성 변경이면 남긴다
        assertFalse(EditSheetPhotoFiles.shouldDeleteOnDispose(activityDestroyed = false, finishing = false, changingConfigurations = true))
    }
}
