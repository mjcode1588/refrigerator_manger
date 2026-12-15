package com.fridge.manager.ui.main

import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.media.ImageCompressor
import com.fridge.manager.core.media.PhotoProcessingException
import com.fridge.manager.core.media.PhotoTooLargeException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException

class Phase108PoliciesTest {

    @Test
    fun `사진 오류 문구 - 앱 문구·압축기 알려진 오류만 원문, 시스템 예외는 기본 문구`() {
        assertEquals(
            ImageCompressor.MESSAGE_TOO_LARGE_BYTES,
            PhotoErrorText.of(PhotoTooLargeException(ImageCompressor.MESSAGE_TOO_LARGE_BYTES)),
        )
        for (known in listOf(
            ImageCompressor.MESSAGE_UNREADABLE,
            ImageCompressor.MESSAGE_UNSUPPORTED,
            ImageCompressor.MESSAGE_OUT_OF_MEMORY,
        )) {
            assertEquals(known, PhotoErrorText.of(PhotoProcessingException(known, OutOfMemoryError())))
        }
        // 시스템 예외 원문(영문·URI)은 감춘다
        assertEquals(
            "이미지를 처리할 수 없습니다.",
            PhotoErrorText.of(FileNotFoundException("content://media/external/images/1: open failed: ENOENT")),
        )
        assertEquals("이미지를 처리할 수 없습니다.", PhotoErrorText.of(IllegalStateException("Bitmap decode failed")))
        assertEquals("이미지를 처리할 수 없습니다.", PhotoErrorText.of(RuntimeException()))
        // 앱 예외라도 문구가 비면 기본 문구, 카메라는 카메라 기본 문구
        assertEquals("이미지를 처리할 수 없습니다.", PhotoErrorText.of(PhotoProcessingException("")))
        assertEquals("카메라를 실행할 수 없습니다.", PhotoErrorText.of(SecurityException("Permission Denial"), PhotoErrorText.CAMERA_DEFAULT))
    }

    @Test
    fun `등록 버튼 - 첫 누름에 바로 등록 중을 켜고 두 번째 누름은 무시, 중단하면 다시 누를 수 있음`() {
        val draft = AddItemDraftState()
        draft.submitError = "이전 오류"
        assertTrue(DraftSubmitGate.tryBegin(draft))
        assertTrue(draft.isSubmitting)
        assertNull(draft.submitError)
        // 저장소 읽기(일시 중단) 전에 다시 눌러도 무시된다
        assertFalse(DraftSubmitGate.tryBegin(draft))

        // 가구 없음 등으로 보내기 전에 끝나면 표시를 내린다
        DraftSubmitGate.abort(draft)
        assertFalse(draft.isSubmitting)
        assertTrue(DraftSubmitGate.tryBegin(draft))
    }

    @Test
    fun `수정 시트 새 사진 - 합계 400KB 이하만 저장, 복원은 둘 다 있을 때만`() {
        val small = CompressedItemPhotos(ByteArray(300 * 1024), ByteArray(100 * 1024))
        assertTrue(EditSheetPhotoSaving.shouldSave(small))
        val big = CompressedItemPhotos(ByteArray(300 * 1024 + 1), ByteArray(100 * 1024))
        assertFalse(EditSheetPhotoSaving.shouldSave(big))
        assertFalse(EditSheetPhotoSaving.shouldSave(null))
        assertFalse(EditSheetPhotoSaving.shouldSave(CompressedItemPhotos(ByteArray(0), ByteArray(10))))

        val restored = EditSheetPhotoSaving.restore(byteArrayOf(1, 2), byteArrayOf(3))
        assertNotNull(restored)
        assertArrayEquals(byteArrayOf(1, 2), restored!!.detailBytes)
        assertArrayEquals(byteArrayOf(3), restored.thumbBytes)
        assertNull(EditSheetPhotoSaving.restore(byteArrayOf(1), null))
        assertNull(EditSheetPhotoSaving.restore(null, byteArrayOf(1)))
        assertNull(EditSheetPhotoSaving.restore(ByteArray(0), byteArrayOf(1)))
    }
}
