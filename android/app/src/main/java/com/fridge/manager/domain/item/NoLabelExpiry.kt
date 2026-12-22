package com.fridge.manager.domain.item

import java.time.LocalDate

/** Phase 169: 포장에 기한 표시가 없는 식재료(깐 양파 등)의 기한을 정하는 방법. */
enum class NoLabelExpiryMode(val label: String) {
    AI_SEARCH("AI가 찾기"),
    DAYS("며칠로 정하기"),
    NONE("비워 두기"),
}

/**
 * Phase 169: `AI로 자동 채우기`에서 기한 표시가 없는 품목의 처리. AI는 보관 기간(일)만 돌려주고
 * 날짜는 앱이 [purchaseDate]에 더해 계산한다(챗봇의 날짜 계산 실수 방지).
 */
data class NoLabelExpiry(
    val mode: NoLabelExpiryMode,
    val purchaseDate: LocalDate,
    val days: Int = DEFAULT_DAYS,
) {
    /** 프롬프트 `[규칙]`에 넣을 줄. [NoLabelExpiryMode.NONE]이면 `null`. */
    fun promptRules(): List<String>? = when (mode) {
        NoLabelExpiryMode.NONE -> null
        NoLabelExpiryMode.DAYS -> listOf(
            "기한 표시가 없는 식재료(손질한 채소, 직접 소분한 고기, 반찬 등)는 산 날짜부터 ${days}일까지 먹습니다. " +
                "expiry_type은 \"NONE\", expiry_date는 null, shelf_life_days는 $days, purchase_date는 \"$purchaseDate\"로 씁니다.",
        )
        NoLabelExpiryMode.AI_SEARCH -> listOf(
            "기한 표시가 없는 식재료(손질한 채소, 직접 소분한 고기, 반찬 등)는 통상 며칠까지 먹는지 웹에서 검색해 확인합니다. " +
                "검색할 때 손질 상태(통째·깐 것·썬 것)와 보관 방법(냉장·냉동·실온)을 함께 넣고, 식품의약품안전처·농촌진흥청처럼 믿을 만한 자료를 우선합니다. " +
                "웹 검색을 할 수 없으면 일반적으로 알려진 기간을 씁니다.",
            "그 기간을 산 날짜부터의 일수로 shelf_life_days에 숫자만 씁니다. \"7~10일\"처럼 범위면 짧은 쪽(7)을 씁니다. " +
                "이때 expiry_type은 \"NONE\", expiry_date는 null, purchase_date는 \"$purchaseDate\"로 쓰고, memo에 근거를 짧게 적습니다. (예: \"깐 양파 냉장 7~10일\")",
            "소금·설탕처럼 사실상 기한이 없는 것은 shelf_life_days를 null로 둡니다.",
        )
    }

    companion object {
        const val DEFAULT_DAYS = 7
        const val MIN_DAYS = 1
        const val MAX_DAYS = 730
        val QUICK_DAYS = listOf(3, 5, 7, 14, 30)

        /** 직접 입력한 일수. 1~730 사이 정수가 아니면 `null`. */
        fun parseDays(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in MIN_DAYS..MAX_DAYS }

        /** 산 날짜 + 보관 기간. 범위를 벗어나면 `null`. */
        fun expiryDate(purchaseDate: LocalDate, days: Int?): LocalDate? =
            days?.takeIf { it in MIN_DAYS..MAX_DAYS }?.let { purchaseDate.plusDays(it.toLong()) }

        /** 계산한 기한임을 알 수 있게 메모 끝에 붙인다. */
        fun memo(base: String?, purchaseDate: LocalDate, days: Int): String =
            listOfNotNull(base?.takeIf { it.isNotBlank() }, "$purchaseDate 구매 · ${days}일 기준").joinToString(" / ")
    }
}
