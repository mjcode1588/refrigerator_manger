package com.fridge.manager.ui.main

import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.domain.item.AiItemImport
import com.fridge.manager.domain.item.ImportLocation
import com.fridge.manager.domain.item.ResolvedItemImport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Phase 88: 장소·카테고리 순서 바꾸기, 장소 삭제 실패·문구, 아이콘 변경 값, 사진 선택 순서, AI 가져오기 건너뛰기·장소 매칭. */
class Phase88PoliciesTest {
    private fun e(id: Long, order: Int) = SiblingReorder.Entry(id, order)

    // ── 순서 바꾸기 ──

    @Test
    fun `같은 순서 형제끼리 위로 올리면 실제로 위로 간다`() {
        // 새 장소 셋이 모두 0 — 화면 순서는 id 순 (1, 2, 3)
        val siblings = listOf(e(1, 0), e(2, 0), e(3, 0))
        // 3 을 위로(2 와 바꿈) → 1, 3, 2
        val changes = SiblingReorder.swapAndRenumber(siblings, firstId = 3, secondId = 2)
        assertEquals(mapOf(2L to 2, 3L to 1), changes)
    }

    @Test
    fun `바뀌지 않는 항목은 보내지 않는다`() {
        val siblings = listOf(e(1, 0), e(2, 1), e(3, 2), e(4, 3))
        val changes = SiblingReorder.swapAndRenumber(siblings, firstId = 3, secondId = 2)
        assertEquals(mapOf(3L to 1, 2L to 2), changes)
    }

    @Test
    fun `띄엄띄엄한 순서는 0부터 다시 매긴다`() {
        val siblings = listOf(e(10, 5), e(11, 9), e(12, 20))
        val changes = SiblingReorder.swapAndRenumber(siblings, firstId = 10, secondId = 11)
        // 결과 순서: 11, 10, 12
        assertEquals(mapOf(11L to 0, 10L to 1, 12L to 2), changes)
    }

    @Test
    fun `입력 순서와 관계없이 정렬 순서·id 기준으로 계산한다`() {
        val shuffled = listOf(e(3, 2), e(1, 0), e(2, 1))
        assertEquals(mapOf(1L to 1, 2L to 0), SiblingReorder.swapAndRenumber(shuffled, 1, 2))
    }

    @Test
    fun `목록에 없거나 같은 id 면 아무것도 보내지 않는다`() {
        val siblings = listOf(e(1, 0), e(2, 1))
        assertTrue(SiblingReorder.swapAndRenumber(siblings, 1, 99).isEmpty())
        assertTrue(SiblingReorder.swapAndRenumber(siblings, 1, 1).isEmpty())
    }

    // ── 삭제 실패·문구 ──

    @Test
    fun `삭제 409 오류 코드를 구분한다`() {
        assertEquals(LocationDeleteFailure.NOT_EMPTY, LocationDeleteFailure.classify(409, "LOCATION_NOT_EMPTY"))
        assertEquals(LocationDeleteFailure.LAST_LOCATION, LocationDeleteFailure.classify(409, "LAST_LOCATION"))
        assertEquals(LocationDeleteFailure.OTHER, LocationDeleteFailure.classify(404, "LOCATION_NOT_FOUND"))
        assertEquals(LocationDeleteFailure.OTHER, LocationDeleteFailure.classify(null, null))
        assertEquals("마지막 보관 장소는 삭제할 수 없어요.", LocationDeleteFailure.LAST_LOCATION_MESSAGE)
    }

    @Test
    fun `장소가 하나뿐이면 삭제를 막는다`() {
        assertFalse(LocationDeleteFailure.canDelete(1))
        assertTrue(LocationDeleteFailure.canDelete(2))
    }

    @Test
    fun `함께 삭제 확인 문구는 기록이 상위 장소로 옮겨진다고 알린다`() {
        val text = LocationDeleteCopy.cascadeConfirm("냉장고", childCount = 2, activeItemCount = 3)
        assertTrue(text, text.startsWith("'냉장고' 장소와 보관 중 품목 3개와 하위 장소 2개가 삭제되고"))
        assertTrue(text.contains("소비·폐기 기록은 상위 장소로 옮겨 통계는 유지"))
        val onlyChildren = LocationDeleteCopy.cascadeConfirm("팬트리", childCount = 1, activeItemCount = 0)
        assertTrue(onlyChildren, onlyChildren.startsWith("'팬트리' 장소와 하위 장소 1개가 삭제되고"))
    }

    @Test
    fun `서버가 비어 있지 않다고 했는데 앱 목록이 비었으면 그사이 바뀌었다고 안내`() {
        assertTrue(LocationDeleteCopy.strategyPrompt(0, 0, serverSaysNotEmpty = true).startsWith("그사이"))
        assertTrue(LocationDeleteCopy.strategyPrompt(1, 2, serverSaysNotEmpty = true).startsWith("하위 구역 1개, 보관 품목 2개"))
    }

    // ── 아이콘 ──

    @Test
    fun `아이콘은 바뀐 경우에만 보내고 기본으로 바꾸면 빈 문자열로 지운다`() {
        assertNull(LocationIconChange.requestValue(null, null))
        assertNull(LocationIconChange.requestValue("kitchen", "kitchen"))
        assertNull(LocationIconChange.requestValue("Kitchen", "kitchen"))
        assertNull(LocationIconChange.requestValue("", null))
        assertEquals("ac_unit", LocationIconChange.requestValue(null, "ac_unit"))
        assertEquals("ac_unit", LocationIconChange.requestValue("kitchen", "ac_unit"))
        assertEquals("", LocationIconChange.requestValue("kitchen", null))
    }

    // ── 사진 선택 순서 (등록 화면 초안) ──

    private val photoA = CompressedItemPhotos(byteArrayOf(1), byteArrayOf(1))
    private val photoB = CompressedItemPhotos(byteArrayOf(2), byteArrayOf(2))
    private fun newDraft() = AddItemDraftState(today = { LocalDate.of(2026, 12, 15) })

    @Test
    fun `두 장을 연달아 고르면 늦게 끝난 앞 사진은 버린다`() {
        val draft = newDraft()
        val first = draft.beginPhotoPick()
        val second = draft.beginPhotoPick()
        assertTrue(draft.isCompressingPhoto)
        assertTrue(draft.acceptCompressedPhotos(second, photoB))
        assertFalse(draft.isCompressingPhoto)
        assertFalse(draft.acceptCompressedPhotos(first, photoA))
        assertEquals(photoB, draft.photos)
    }

    @Test
    fun `압축 중 사진을 지우면 끝나도 되살아나지 않는다`() {
        val draft = newDraft()
        val token = draft.beginPhotoPick()
        draft.removePhoto()
        assertFalse(draft.isCompressingPhoto)
        assertFalse(draft.acceptCompressedPhotos(token, photoA))
        assertNull(draft.photos)
        // 실패 결과도 오류로 보여 주지 않는다
        assertFalse(draft.finishPhotoPick(token))
    }

    @Test
    fun `최신 선택이 실패하면 진행 표시를 내린다`() {
        val draft = newDraft()
        val token = draft.beginPhotoPick()
        assertTrue(draft.finishPhotoPick(token))
        assertFalse(draft.isCompressingPhoto)
    }

    // ── AI 가져오기 건너뛰기 ──

    private fun imported(name: String) = ResolvedItemImport(
        name = name,
        categoryCode = "DAIRY",
        locationId = 1L,
        quantity = 1.0,
        unit = "팩",
        expiryType = AiItemImport.EXPIRY_BEST_BEFORE,
        expiryDate = "2026-12-20",
        memo = null,
    )

    @Test
    fun `이 품목 건너뛰기는 지금 품목을 버리고 다음 품목을 채운다`() {
        val draft = newDraft()
        draft.loadImports(listOf(imported("우유"), imported("두부"), imported("계란")))
        assertFalse(draft.hasEditsSinceImport)
        assertTrue(draft.skipCurrentImport())
        assertEquals("두부", draft.name)
        assertEquals(listOf("계란"), draft.importQueue.map { it.name })
    }

    @Test
    fun `가져온 품목을 고쳤으면 건너뛰기 전에 확인한다`() {
        val draft = newDraft()
        draft.loadImports(listOf(imported("우유"), imported("두부")))
        draft.memo = "저지방"
        assertTrue(draft.hasEditsSinceImport)
        draft.skipCurrentImport()
        // 다음 품목을 새로 채웠으니 고친 것 없음
        assertFalse(draft.hasEditsSinceImport)
        draft.clearFields()
        assertFalse(draft.hasEditsSinceImport)
    }

    // ── AI 가져오기 장소 매칭 ──

    private val dupLocations = listOf(
        ImportLocation(1, "냉장실", "주방 냉장고 > 냉장실"),
        ImportLocation(2, "냉장실", "김치냉장고 > 냉장실"),
        ImportLocation(3, "팬트리", "팬트리"),
    )

    @Test
    fun `이름이 같은 장소는 전체 경로로 맞춘다`() {
        assertEquals(2L, AiItemImport.matchLocation("김치냉장고 > 냉장실", dupLocations)?.id)
        assertEquals(2L, AiItemImport.matchLocation("김치냉장고>냉장실", dupLocations)?.id)
        // 이름만 오면 여럿 중 첫 장소에 넣지 않는다
        assertNull(AiItemImport.matchLocation("냉장실", dupLocations))
        // 이름이 하나뿐이면 이름으로 맞춘다
        assertEquals(3L, AiItemImport.matchLocation("팬트리", dupLocations)?.id)
    }

    @Test
    fun `프롬프트에는 전체 경로를 싣는다`() {
        val prompt = AiItemImport.buildPrompt(emptyList(), dupLocations, LocalDate.of(2026, 12, 15))
        assertTrue(prompt.contains("\"주방 냉장고 > 냉장실\", \"김치냉장고 > 냉장실\", \"팬트리\""))
    }
}
