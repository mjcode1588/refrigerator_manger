package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Phase 134: 묶음 추가·수정 창과 품목 수정 시트의 지난 날짜 확인.
 * (테스트 이름은 ASCII)
 */
class Phase134PoliciesTest {
    private val today = LocalDate.of(2026, 12, 15)

    @Test
    fun newPastDate_needsConfirm() {
        // 묶음 추가: 원래 날짜 없음
        assertTrue(PastDateChange.needsConfirm(null, "2024-08-28", "USE_BY", today))
        // 묶음·품목 수정: 미래 → 지난 날짜
        assertTrue(PastDateChange.needsConfirm("2027-03-01", "2026-12-14", "BEST_BEFORE", today))
        // 지난 날짜 → 다른 지난 날짜도 바꾼 것
        assertTrue(PastDateChange.needsConfirm("2024-01-01", "2024-02-01", "USE_BY", today))
        assertTrue(PastDateChange.needsConfirm("", " 2024-02-01 ", "USE_BY", today))
    }

    @Test
    fun unchangedPastDate_doesNotNag() {
        assertFalse(PastDateChange.needsConfirm("2024-08-28", "2024-08-28", "USE_BY", today))
        assertFalse(PastDateChange.needsConfirm("2024-08-28", " 2024-08-28 ", "USE_BY", today))
    }

    @Test
    fun todayFutureBlankInvalidOrNone_doNotConfirm() {
        assertFalse(PastDateChange.needsConfirm("2024-08-28", "2026-12-15", "USE_BY", today))
        assertFalse(PastDateChange.needsConfirm(null, "2027-01-01", "USE_BY", today))
        assertFalse(PastDateChange.needsConfirm("2024-08-28", "", "USE_BY", today))
        assertFalse(PastDateChange.needsConfirm(null, null, "USE_BY", today))
        assertFalse(PastDateChange.needsConfirm(null, "2024-13-40", "USE_BY", today))
        assertFalse(PastDateChange.needsConfirm(null, "2024-08-28", "NONE", today))
    }

    @Test
    fun dialogText_matchesSpec() {
        assertEquals("이미 지난 날짜예요", SavePastDateConfirm.TITLE)
        assertEquals("날짜 고치기", SavePastDateConfirm.FIX_LABEL)
        assertEquals("그대로 저장", SavePastDateConfirm.PROCEED_LABEL)
        assertEquals(
            "유통기한 2024-08-28은(는) 오늘보다 이전이에요. 이대로 저장할까요?",
            SavePastDateConfirm.message(PastDateChange.display(" 2024-08-28 ")),
        )
    }
}
