package com.fridge.manager.ui.main

import com.fridge.manager.core.network.ValidationErrorMessages
import com.fridge.manager.domain.item.AiItemImport
import com.fridge.manager.domain.item.ExpiryDateText
import com.fridge.manager.domain.item.LotDraftRow
import com.fridge.manager.domain.item.ResolvedItemImport
import java.time.LocalDate

/**
 * Phase 133: 지난 날짜 기한 방지. AI 챗봇이 유통기한 대신 제조일자를 읽어 2024년 같은 지난 날짜가
 * 대표 기한으로 저장되면 기한이 많이 남은 품목도 `D+839 만료`로 `임박`에 뜬다.
 * 오늘은 한국 시간(KST, Phase 72) 날짜를 넘겨받는다.
 */
object PastExpiryDates {
    /** `YYYY-MM-DD`(Phase 155: `2027.1.15` 같은 표기 포함) 날짜가 [today] 보다 이전이면 `true`. 오늘은 지난 날짜가 아니다. 해석할 수 없으면 `false`. */
    fun isPast(date: String?, today: LocalDate): Boolean {
        val parsed = date?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { ExpiryDateText.parse(it, today) }
            ?: return false
        return parsed.isBefore(today)
    }

    /** [dates] 중 [today] 보다 이전인 가장 이른 날짜(`YYYY-MM-DD`). 없으면 `null`. */
    fun earliestPast(dates: List<String?>, today: LocalDate): String? =
        dates.mapNotNull { raw ->
            raw?.trim()?.takeIf { isPast(it, today) }?.let { ExpiryDateText.parse(it, today) }
        }.minOrNull()?.toString()
}

/** Phase 133: AI 가져오기에서 지난 날짜는 기한 칸에 자동으로 채우지 않는다. */
object AiImportPastExpiry {
    /** 폼에 채울 기한 값과, 채우지 않고 보류한 날짜·유형. */
    data class Applied(
        val expiryType: String,
        val expiryDate: String?,
        /** 채우지 않고 보류한 지난 날짜. 지난 날짜가 아니면 `null`. */
        val suspiciousDate: String? = null,
        /** 보류한 날짜와 함께 온 기한 유형(`이 날짜 그대로 쓰기` 때 되살림). */
        val suspiciousType: String? = null,
    )

    /**
     * 가져온 품목의 기한이 [today] 보다 이전이면 날짜를 비우고 유형을 `NONE`(기한 없음)으로 둔다.
     * 가져오기 해석(`AiItemImport.parse`)에서 기한 유형은 날짜가 있을 때만 남으므로 날짜가 유일한 신호다 —
     * 유형만 남기면 화면이 기본 날짜(오늘+7일)를 지어내 보여 주게 된다.
     */
    fun apply(item: ResolvedItemImport, today: LocalDate): Applied {
        val date = item.expiryDate
        if (item.expiryType == AiItemImport.EXPIRY_NONE || !PastExpiryDates.isPast(date, today)) {
            return Applied(expiryType = item.expiryType, expiryDate = date)
        }
        return Applied(
            expiryType = AiItemImport.EXPIRY_NONE,
            expiryDate = null,
            suspiciousDate = date,
            suspiciousType = item.expiryType,
        )
    }

    /** 안내를 보일지: 보류한 날짜가 있고 사용자가 아직 기한을 직접 정하지 않았을 때(유형 `NONE`·날짜 안 고름). */
    fun showNotice(suspiciousDate: String?, expiryType: String, expiryDateEdited: Boolean): Boolean =
        suspiciousDate != null && expiryType == AiItemImport.EXPIRY_NONE && !expiryDateEdited

    fun notice(date: String): String = "AI가 읽은 날짜($date)가 이미 지났어요. 제조일자일 수 있어요."

    const val USE_ANYWAY_LABEL = "이 날짜 그대로 쓰기"
}

/** Phase 133: `등록하기`·`기존 품목에 묶음 추가` 전 지난 날짜 확인. */
object SubmitPastDateConfirm {
    sealed interface Decision {
        /** 확인 없이 바로 보낸다. */
        data object Proceed : Decision

        /** [date](가장 이른 지난 날짜)로 확인 창을 띄운다. */
        data class Confirm(val date: String) : Decision
    }

    /**
     * 기한이 있는(유형이 `NONE` 이 아닌) 모든 수량·기한 행(첫 행 + 추가 묶음) 중 오늘(KST)보다 이전 날짜가 있으면
     * 확인. 사용자가 이미 `그대로 등록`을 골랐으면([confirmed]) 바로 보낸다.
     */
    fun decide(
        lotRows: List<LotDraftRow>,
        expiryType: String,
        today: LocalDate,
        confirmed: Boolean = false,
    ): Decision {
        if (confirmed || expiryType == AiItemImport.EXPIRY_NONE) return Decision.Proceed
        val past = PastExpiryDates.earliestPast(lotRows.map { it.expiryDate }, today)
            ?: return Decision.Proceed
        return Decision.Confirm(past)
    }

    const val TITLE = "이미 지난 날짜예요"
    const val FIX_LABEL = "날짜 고치기"
    const val PROCEED_LABEL = "그대로 등록"

    // Phase 232: 날짜 끝 숫자에 맞는 조사
    fun message(date: String): String =
        "유통기한 ${date}${ValidationErrorMessages.josaForName(date, "은", "는")} 오늘보다 이전이에요. 이대로 등록할까요?"
}
