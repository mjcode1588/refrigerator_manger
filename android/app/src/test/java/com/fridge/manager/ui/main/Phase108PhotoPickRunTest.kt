package com.fridge.manager.ui.main

import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.media.PhotoProcessingException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException

@OptIn(ExperimentalCoroutinesApi::class)
class Phase108PhotoPickRunTest {

    private val photos = CompressedItemPhotos(byteArrayOf(1), byteArrayOf(2))

    /** 성공 - 결과를 초안에 넣고 압축 중 표시를 내리며 임시 파일을 지움 */
    @Test
    fun successAppliesPhotoClearsBusyAndDeletesTemp() = runTest {
        val draft = AddItemDraftState()
        val generation = draft.beginPhotoPick()
        var deleted = 0
        PhotoPickRun.run(
            compress = { photos },
            deleteTemp = { deleted++ },
            accept = { draft.acceptCompressedPhotos(generation, it) },
            release = { draft.finishPhotoPick(generation) },
            onError = { draft.photoError = it },
        )
        assertSame(photos, draft.photos)
        assertFalse(draft.isCompressingPhoto)
        assertEquals(1, deleted)
        assertNull(draft.photoError)
    }

    /** 실패 - 표시를 내리고 앱 문구만 원문, 시스템 예외는 기본 문구 */
    @Test
    fun failureClearsBusyAndShowsOnlyAppMessages() = runTest {
        val draft = AddItemDraftState()
        for ((err, expected) in listOf(
            PhotoProcessingException("지원하지 않는 이미지 형식입니다.") to "지원하지 않는 이미지 형식입니다.",
            FileNotFoundException("content://x/1 ENOENT") to "이미지를 처리할 수 없습니다.",
        )) {
            val generation = draft.beginPhotoPick()
            var deleted = 0
            PhotoPickRun.run<CompressedItemPhotos>(
                compress = { throw err },
                deleteTemp = { deleted++ },
                accept = { draft.acceptCompressedPhotos(generation, it) },
                release = { draft.finishPhotoPick(generation) },
                onError = { draft.photoError = it },
            )
            assertFalse(draft.isCompressingPhoto)
            assertEquals(1, deleted)
            assertEquals(expected, draft.photoError)
        }
    }

    /** 취소 - 화면 이탈로 작업이 취소돼도 표시를 내리고 임시 파일을 지움(등록 버튼이 다시 켜짐) */
    @Test
    fun cancellationClearsBusyAndDeletesTemp() = runTest {
        val draft = AddItemDraftState()
        val generation = draft.beginPhotoPick()
        var deleted = 0
        var errors = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            PhotoPickRun.run<CompressedItemPhotos>(
                compress = { awaitCancellation() },
                deleteTemp = { deleted++ },
                accept = { draft.acceptCompressedPhotos(generation, it) },
                release = { draft.finishPhotoPick(generation) },
                onError = { errors++ },
            )
        }
        assertTrue(draft.isCompressingPhoto)
        job.cancel()
        advanceUntilIdle()
        assertFalse(draft.isCompressingPhoto)
        assertEquals(1, deleted)
        assertEquals(0, errors)
        assertNull(draft.photos)
    }

    /** 지난 선택 - 그사이 다시 골랐거나 비웠으면 결과·문구를 버리고 최신 표시는 건드리지 않음 */
    @Test
    fun staleResultIsDropped() = runTest {
        val draft = AddItemDraftState()
        val first = draft.beginPhotoPick()
        val second = draft.beginPhotoPick()
        PhotoPickRun.run(
            compress = { photos },
            deleteTemp = {},
            accept = { draft.acceptCompressedPhotos(first, it) },
            release = { draft.finishPhotoPick(first) },
            onError = { draft.photoError = it },
        )
        assertNull(draft.photos)
        assertTrue(draft.isCompressingPhoto) // 두 번째 선택은 아직 압축 중

        PhotoPickRun.run<CompressedItemPhotos>(
            compress = { throw IllegalStateException("late") },
            deleteTemp = {},
            accept = { draft.acceptCompressedPhotos(first, it) },
            release = { draft.finishPhotoPick(first) },
            onError = { draft.photoError = it },
        )
        assertNull(draft.photoError)

        // `초기화` 뒤 끝난 두 번째 결과도 버린다
        draft.clearFields()
        PhotoPickRun.run(
            compress = { photos },
            deleteTemp = {},
            accept = { draft.acceptCompressedPhotos(second, it) },
            release = { draft.finishPhotoPick(second) },
            onError = { draft.photoError = it },
        )
        assertNull(draft.photos)
        assertFalse(draft.isCompressingPhoto)
    }
}
