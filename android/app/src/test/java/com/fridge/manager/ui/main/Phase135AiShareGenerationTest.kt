package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class Phase135AiShareGenerationTest {
    private fun newDraft() = AddItemDraftState(today = { LocalDate.of(2026, 12, 15) })

    @Test
    fun lateShareCopyAfterResetIsDiscarded() {
        // Phase 135: 사본을 만드는 사이 초기화하면 늦게 끝난 사본은 붙이지 않고 지운다
        val draft = newDraft()
        val released = mutableListOf<String>()
        draft.onAiShareFileReleased = { released += it }
        val generation = draft.beginAiSharePhotoPick()
        draft.reset()
        assertFalse(draft.attachAiShareFileIfCurrent(generation, "/cache/ai_share/late.jpg"))
        assertNull(draft.pendingAiShare)
        assertEquals(listOf("/cache/ai_share/late.jpg"), released)
    }

    @Test
    fun currentShareCopyIsAttached() {
        val draft = newDraft()
        val generation = draft.beginAiSharePhotoPick()
        assertTrue(draft.isAiSharePickCurrent(generation))
        assertTrue(draft.attachAiShareFileIfCurrent(generation, "/cache/ai_share/now.jpg"))
        assertEquals("/cache/ai_share/now.jpg", draft.pendingAiShare?.filePath)
    }
}
