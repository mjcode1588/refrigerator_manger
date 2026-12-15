package com.fridge.manager.domain.feedback

/**
 * Phase 82 — 의견 보내기 입력란은 올리기에 성공했을 때만 비운다.
 *
 * 응답을 기다리는 사이 사용자가 내용을 고쳤다면 고친 글을 지우지 않는다.
 * 보낸 값과 지금 입력란 값(앞뒤 공백 제외)이 같을 때만 비운다.
 */
object FeedbackDraft {
    fun shouldClearAfterSuccess(
        currentTitle: String,
        currentContent: String,
        sentTitle: String,
        sentContent: String,
    ): Boolean = currentTitle.trim() == sentTitle.trim() && currentContent.trim() == sentContent.trim()
}
