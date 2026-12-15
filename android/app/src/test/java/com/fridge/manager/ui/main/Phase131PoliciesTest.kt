package com.fridge.manager.ui.main

import com.fridge.manager.core.media.AiShareFiles
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.domain.item.ResolvedItemImport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate

/**
 * Phase 131: 등록 뒤 냉장고 이동, 장소 탭 `전체` 스크롤, AI 공유 사진 한 번 찍기.
 * (테스트 이름은 ASCII)
 */
class Phase131PoliciesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun newDraft() = AddItemDraftState(today = { LocalDate.of(2026, 12, 15) })
    private fun item(name: String) = ResolvedItemImport(name, null, null, 1.0, null, "USE_BY", null, null)
    private fun photos(tag: Int) = CompressedItemPhotos(byteArrayOf(tag.toByte()), byteArrayOf(tag.toByte()))

    @Test
    fun navigation_goesToFridgeOnlyWhenQueueEmpty() {
        assertTrue(AfterRegisterNavigation.shouldGoToFridge(0))
        assertFalse(AfterRegisterNavigation.shouldGoToFridge(1))
        assertFalse(AfterRegisterNavigation.shouldGoToFridge(3))
        assertEquals(1, AfterRegisterNavigation.nextRequest(0, true))
        assertEquals(3, AfterRegisterNavigation.nextRequest(2, true))
        assertEquals(2, AfterRegisterNavigation.nextRequest(2, false))
        assertTrue(AfterRegisterNavigation.appliesTo(onAddTab = true))
        assertFalse(AfterRegisterNavigation.appliesTo(onAddTab = false))
    }

    @Test
    fun draft_onSubmitSucceeded_reportsWhetherQueueContinued() {
        val draft = newDraft()
        draft.loadImports(listOf(item("milk"), item("egg")))
        assertTrue(draft.onSubmitSucceeded())
        assertEquals("egg", draft.name)
        assertFalse(draft.onSubmitSucceeded())
        assertEquals("", draft.name)
    }

    @Test
    fun photoReuse_decisions() {
        assertEquals(AiQueuePhotoReuse.Action.KEEP, AiQueuePhotoReuse.forFirstImport(true, true, false))
        assertEquals(AiQueuePhotoReuse.Action.KEEP, AiQueuePhotoReuse.forFirstImport(false, false, true))
        assertEquals(AiQueuePhotoReuse.Action.CLEAR, AiQueuePhotoReuse.forFirstImport(false, true, false))
        assertEquals(AiQueuePhotoReuse.Action.CLEAR, AiQueuePhotoReuse.forFirstImport(true, false, false))
        assertEquals(AiQueuePhotoReuse.Action.ATTACH_SHARED, AiQueuePhotoReuse.forQueuedItem(true, true))
        assertEquals(AiQueuePhotoReuse.Action.CLEAR, AiQueuePhotoReuse.forQueuedItem(true, false))
        assertEquals(AiQueuePhotoReuse.Action.CLEAR, AiQueuePhotoReuse.forQueuedItem(false, true))
        assertTrue(AiQueuePhotoReuse.showReuseToggle(1, true))
        assertFalse(AiQueuePhotoReuse.showReuseToggle(0, true))
        assertFalse(AiQueuePhotoReuse.showReuseToggle(2, false))
    }

    @Test
    fun draft_keepsAiSharePhotoWhenAnswerPasted_andReusesForQueue() {
        val draft = newDraft()
        val shared = photos(1)
        val gen = draft.beginAiSharePhotoPick()
        assertTrue(draft.acceptAiSharePhotos(gen, shared))
        assertTrue(draft.photoFromAiShare)

        draft.loadImports(listOf(item("milk"), item("egg"), item("tofu")))
        assertSame(shared, draft.photos)
        // 가져온 직후는 고친 것이 아니다
        assertFalse(draft.hasEditsSinceImport)

        assertTrue(draft.onSubmitSucceeded())
        assertEquals("egg", draft.name)
        assertSame(shared, draft.photos)

        draft.reuseAiPhotoForQueue = false
        assertTrue(draft.onSubmitSucceeded())
        assertEquals("tofu", draft.name)
        assertNull(draft.photos)
        assertFalse(draft.photoFromAiShare)
    }

    @Test
    fun draft_normalPhotoStillClearedOnImport() {
        val draft = newDraft()
        val gen = draft.beginPhotoPick()
        assertTrue(draft.acceptCompressedPhotos(gen, photos(2)))
        draft.loadImports(listOf(item("milk")))
        assertNull(draft.photos)
    }

    @Test
    fun draft_aiSharePhotoStillCompressing_survivesPaste() {
        val draft = newDraft()
        val gen = draft.beginAiSharePhotoPick()
        draft.loadImports(listOf(item("milk")))
        val shared = photos(3)
        assertTrue(draft.acceptAiSharePhotos(gen, shared))
        assertSame(shared, draft.photos)
        assertEquals("milk", draft.name)
    }

    @Test
    fun draft_releasesShareFileWhenQueueFinishesOrReset() {
        val released = mutableListOf<String>()
        val draft = newDraft()
        draft.onAiShareFileReleased = { released += it }
        draft.attachAiShareFile("/cache/ai_share/a.jpg")
        val request = draft.pendingAiShare!!
        assertEquals("/cache/ai_share/a.jpg", request.filePath)
        assertTrue(draft.consumeAiShareRequest(request))
        assertNull(draft.pendingAiShare)
        assertFalse(draft.consumeAiShareRequest(request))

        // 다시 찍으면 앞선 사본을 지운다
        draft.attachAiShareFile("/cache/ai_share/b.jpg")
        assertEquals(listOf("/cache/ai_share/a.jpg"), released)

        draft.loadImports(listOf(item("milk"), item("egg")))
        assertTrue(draft.onSubmitSucceeded())
        assertEquals(1, released.size)
        assertFalse(draft.onSubmitSucceeded())
        assertEquals(listOf("/cache/ai_share/a.jpg", "/cache/ai_share/b.jpg"), released)
        assertNull(draft.aiShareFilePath)

        draft.attachAiShareFile("/cache/ai_share/c.jpg")
        draft.clearFields()
        assertEquals("/cache/ai_share/c.jpg", released.last())
        assertTrue(draft.reuseAiPhotoForQueue)
    }

    @Test
    fun shareCopyScaling_rules() {
        assertTrue(AiShareCopyScaling.canCopyAsIs(3L * 1024 * 1024, isJpeg = true))
        assertTrue(AiShareCopyScaling.canCopyAsIs(AiShareCopyScaling.MAX_BYTES, isJpeg = true))
        assertFalse(AiShareCopyScaling.canCopyAsIs(AiShareCopyScaling.MAX_BYTES + 1, isJpeg = true))
        assertFalse(AiShareCopyScaling.canCopyAsIs(1000, isJpeg = false))
        assertFalse(AiShareCopyScaling.canCopyAsIs(-1, isJpeg = true))
        assertTrue(AiShareCopyScaling.isJpegMime("image/jpeg"))
        assertFalse(AiShareCopyScaling.isJpegMime("image/heic"))
        assertFalse(AiShareCopyScaling.isJpegMime(null))
        assertEquals(2560 to 1920, AiShareCopyScaling.targetSize(4000, 3000))
        assertEquals(1440 to 2560, AiShareCopyScaling.targetSize(3024, 5376))
        assertEquals(1200 to 800, AiShareCopyScaling.targetSize(1200, 800))
    }

    @Test
    fun zoneTabScroll_revealsAllOnlyWhenHidden() {
        assertTrue(ZoneTabScroll.shouldRevealAll(true, totalItems = 6, lastFullyVisibleIndex = 3))
        assertFalse(ZoneTabScroll.shouldRevealAll(true, totalItems = 6, lastFullyVisibleIndex = 5))
        assertFalse(ZoneTabScroll.shouldRevealAll(false, totalItems = 6, lastFullyVisibleIndex = 3))
        assertFalse(ZoneTabScroll.shouldRevealAll(true, totalItems = 0, lastFullyVisibleIndex = -1))
    }

    @Test
    fun shareFiles_cleanupStaleAndDeleteOnlyInsideDir() {
        val cache = tmp.newFolder("cache")
        val dir = AiShareFiles.dir(cache).apply { mkdirs() }
        val old = File(dir, "old.jpg").apply { writeText("x"); setLastModified(1_000L) }
        val fresh = File(dir, "fresh.jpg").apply { writeText("x") }
        val now = fresh.lastModified() + 1_000L
        assertEquals(1, AiShareFiles.cleanupStale(cache, nowMs = now))
        assertFalse(old.exists())
        assertTrue(fresh.exists())

        val outside = File(cache, "other.jpg").apply { writeText("x") }
        assertFalse(AiShareFiles.delete(cache, outside.absolutePath))
        assertTrue(outside.exists())
        assertTrue(AiShareFiles.delete(cache, fresh.absolutePath))
        assertFalse(fresh.exists())
    }
}
