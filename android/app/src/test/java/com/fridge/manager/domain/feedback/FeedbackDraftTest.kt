package com.fridge.manager.domain.feedback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 82 — 의견 보내기 입력란은 성공했고 그사이 고치지 않았을 때만 비운다. */
class FeedbackDraftTest {

    @Test
    fun clearsWhenFieldsStillMatchSentValues() {
        assertTrue(FeedbackDraft.shouldClearAfterSuccess(" 제목 ", "내용\n", "제목", "내용"))
    }

    @Test
    fun keepsTitleEditedWhileSending() {
        assertFalse(FeedbackDraft.shouldClearAfterSuccess("새 제목", "내용", "제목", "내용"))
    }

    @Test
    fun keepsContentEditedWhileSending() {
        assertFalse(FeedbackDraft.shouldClearAfterSuccess("제목", "내용 추가", "제목", "내용"))
    }
}
