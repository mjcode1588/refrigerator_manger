package com.fridge.manager.core.media

import android.app.Application
import android.content.ActivityNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Phase 88: 사진 선택 번호, 카메라 임시 파일 정리, 카메라·앨범 실행 실패. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase88PhotoTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `연달아 고르면 마지막 선택만 최신이다`() {
        val seq = PhotoPickSequencer()
        val a = seq.begin()
        val b = seq.begin()
        assertTrue(seq.isBusy)
        assertFalse(seq.finish(a))
        assertTrue(seq.isBusy) // 앞 사진이 끝나도 최신 선택은 아직 압축 중
        assertTrue(seq.finish(b))
        assertFalse(seq.isBusy)
    }

    @Test
    fun `지우면 진행 중 선택을 버리고 진행 표시를 내린다`() {
        val seq = PhotoPickSequencer()
        val a = seq.begin()
        seq.invalidate()
        assertFalse(seq.isBusy)
        assertFalse(seq.isCurrent(a))
        assertFalse(seq.finish(a))
    }

    @Test
    fun `하루 지난 촬영 임시 파일만 지운다`() {
        val cache = tmp.root
        val dir = CameraTempFiles.dir(cache).apply { mkdirs() }
        val now = 10L * 24 * 60 * 60 * 1000
        val old = java.io.File(dir, "item_old.jpg").apply { writeText("x"); setLastModified(now - CameraTempFiles.MAX_AGE_MS - 1000) }
        val fresh = java.io.File(dir, "item_new.jpg").apply { writeText("y"); setLastModified(now - 60_000) }
        assertEquals(1, CameraTempFiles.cleanupStale(cache, nowMs = now))
        assertFalse(old.exists())
        assertTrue(fresh.exists())
    }

    @Test
    fun `임시 폴더가 없어도 실패하지 않는다`() {
        assertEquals(0, CameraTempFiles.cleanupStale(tmp.newFolder("empty")))
    }

    @Test
    fun `실행할 앱이 없으면 종료하지 않고 안내한다`() {
        var message: String? = null
        val launched = CameraTempFiles.launchSafely(CameraTempFiles.CAMERA_UNAVAILABLE, { message = it }) {
            throw ActivityNotFoundException("no camera")
        }
        assertFalse(launched)
        assertEquals(CameraTempFiles.CAMERA_UNAVAILABLE, message)

        var untouched: String? = null
        assertTrue(CameraTempFiles.launchSafely(CameraTempFiles.GALLERY_UNAVAILABLE, { untouched = it }) { })
        assertNull(untouched)
    }
}
