package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 130: 큰 글꼴 목록 배치 기준, 하단 탭 알림 점 상태 설명, 입력란 이름, 최소 누름 영역. */
class Phase130PoliciesTest {

    @Test
    fun stackedRow_startsAtFontScale1_3() {
        assertFalse(LargeFontRowLayout.useStackedRow(1.0f))
        assertFalse(LargeFontRowLayout.useStackedRow(1.15f))
        assertFalse(LargeFontRowLayout.useStackedRow(1.29f))
        assertTrue(LargeFontRowLayout.useStackedRow(1.3f))
        assertTrue(LargeFontRowLayout.useStackedRow(1.5f))
        assertTrue(LargeFontRowLayout.useStackedRow(2.0f))
        assertFalse(LargeFontRowLayout.useStackedRow(Float.NaN))
        assertEquals(1, LargeFontRowLayout.CHIP_MAX_LINES)
    }

    @Test
    fun navDotStateDescription_onlyWhenDotShows() {
        assertEquals("새 항목 있음", BottomNavDotState.shopping(hasPendingShopping = true))
        assertNull(BottomNavDotState.shopping(hasPendingShopping = false))
        assertEquals("임박 품목 있음", BottomNavDotState.allTab(hasUrgentAlerts = true))
        assertNull(BottomNavDotState.allTab(hasUrgentAlerts = false))
    }

    @Test
    fun inputFieldLabels_areDistinctAndNotBlank() {
        val labels = listOf(
            InputFieldLabels.ITEM_NAME,
            InputFieldLabels.UNIT,
            InputFieldLabels.MEMO,
            InputFieldLabels.EXPIRY_DATE,
            InputFieldLabels.OPEN_DAYS,
        )
        assertTrue(labels.all { it.isNotBlank() })
        assertEquals(labels.size, labels.toSet().size)
    }

    @Test
    fun touchTargetAndNavLabel_constants() {
        assertEquals(48, Phase130A11y.MIN_TOUCH_TARGET_DP)
        assertEquals(1, Phase130A11y.NAV_LABEL_MAX_LINES)
        assertTrue(Phase130A11y.HOUSEHOLD_MENU_CLICK_LABEL.isNotBlank())
        assertTrue(Phase130A11y.MERGE_TARGET_CLICK_LABEL.isNotBlank())
    }
}
