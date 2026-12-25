package com.fridge.manager.ui.main

import com.fridge.manager.core.network.ValidationErrorMessages
import com.fridge.manager.domain.item.ExpiryDateText
import com.fridge.manager.domain.item.ItemLots
import java.time.LocalDate

/**
 * Phase 134: 묶음 추가·수정 창과 품목 수정 시트의 지난 날짜 확인.
 * 판단은 Phase 133 [PastExpiryDates]를 그대로 쓰고, 여기서는 "바꾼 날짜인지"만 더 본다.
 * 오늘은 한국 시간(KST, Phase 72) 날짜를 넘겨받는다.
 */
object PastDateChange {
    /**
     * 저장 전에 확인이 필요하면 `true`: 기한 유형이 `NONE` 이 아니고, [edited] 가 [original] 과 다른 날짜이며,
     * [edited] 가 [today] 보다 이전일 때. 원래부터 지난 날짜였고 바꾸지 않았으면 묻지 않는다.
     * 날짜는 앞뒤 공백을 무시하고 `YYYY-MM-DD` 로 해석해 비교한다(해석할 수 없는 [edited] 는 `false`).
     * 묶음 추가처럼 원래 날짜가 없으면 [original] 에 `null`.
     */
    fun needsConfirm(original: String?, edited: String?, expiryType: String, today: LocalDate): Boolean {
        if (expiryType == ItemLots.EXPIRY_NONE) return false
        if (!PastExpiryDates.isPast(edited, today)) return false
        val editedDate = parse(edited, today) ?: return false
        return editedDate != parse(original, today)
    }

    private fun parse(date: String?, today: LocalDate = ExpiryDateText.todayKst()): LocalDate? =
        date?.trim()?.takeIf { it.isNotEmpty() }?.let { ExpiryDateText.parse(it, today) }

    /** 확인 창에 보일 날짜(`YYYY-MM-DD`)로 맞춘 값. 해석할 수 없으면 앞뒤 공백만 뗀 원문. */
    fun display(edited: String): String = parse(edited)?.toString() ?: edited.trim()
}

/** Phase 134: 묶음 창·수정 시트의 `저장` 전 지난 날짜 확인 창 문구(제목·고치기 버튼은 Phase 133과 같음). */
object SavePastDateConfirm {
    const val TITLE = SubmitPastDateConfirm.TITLE
    const val FIX_LABEL = SubmitPastDateConfirm.FIX_LABEL
    const val PROCEED_LABEL = "그대로 저장"

    // Phase 232: 날짜 끝 숫자에 맞는 조사
    fun message(date: String): String =
        "유통기한 ${date}${ValidationErrorMessages.josaForName(date, "은", "는")} 오늘보다 이전이에요. 이대로 저장할까요?"
}
