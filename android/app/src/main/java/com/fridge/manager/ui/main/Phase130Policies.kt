package com.fridge.manager.ui.main

/**
 * Phase 130: 큰 글꼴에서 목록 행 배치를 바꿀지.
 * 글꼴 배율이 [STACKED_ROW_FONT_SCALE] 이상이면 D-day 배지·묶음 칩을 이름 아래 다음 줄로 내린다.
 */
object LargeFontRowLayout {
    const val STACKED_ROW_FONT_SCALE = 1.3f

    /** 칩·배지를 한 줄에 넣을 때 칩 글자 최대 줄 수(넘치면 말줄임). */
    const val CHIP_MAX_LINES = 1

    fun useStackedRow(fontScale: Float): Boolean =
        !fontScale.isNaN() && fontScale >= STACKED_ROW_FONT_SCALE
}

/** Phase 130: 하단 탭 알림 점의 화면 낭독기 상태 설명(점이 없으면 null). */
object BottomNavDotState {
    const val SHOPPING_PENDING = "새 항목 있음"
    const val URGENT_ALERTS = "임박 품목 있음"

    fun shopping(hasPendingShopping: Boolean): String? =
        if (hasPendingShopping) SHOPPING_PENDING else null

    fun allTab(hasUrgentAlerts: Boolean): String? =
        if (hasUrgentAlerts) URGENT_ALERTS else null
}

/** Phase 130: 라벨 없는 입력란에 붙이는 이름(화면 낭독기가 `편집 상자` 대신 읽음). */
object InputFieldLabels {
    const val ITEM_NAME = "품목 이름"
    const val UNIT = "단위"
    const val MEMO = "메모"
    const val EXPIRY_DATE = "유통기한"
    const val OPEN_DAYS = "개봉 후 사용 일수"
}

/** Phase 130: 탐색 탭·장소 칩 선택 상태와 행 누름 안내. */
object Phase130A11y {
    const val MIN_TOUCH_TARGET_DP = 48

    /** 하단 탭 글자는 한 줄로만(큰 글꼴에서 줄바꿈 대신 말줄임). */
    const val NAV_LABEL_MAX_LINES = 1

    const val HOUSEHOLD_MENU_CLICK_LABEL = "냉장고 선택 메뉴 열기"
    const val MERGE_TARGET_CLICK_LABEL = "합칠 품목 선택"
}
