package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.ExpiryDateText
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.item.LotDraftRow
import com.fridge.manager.domain.item.LotInputResult
import com.fridge.manager.domain.model.MonthlyItemStats
import com.fridge.manager.ui.components.ItemEditFields
import com.fridge.manager.ui.components.buildItemUpdateRequest
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 155 — 유통기한 점·빗금·8자리 날짜, 수량 직접 입력·빠른 칩, 월간 리포트 지난 달 이동. */
class Phase155PoliciesTest {

    private val today = LocalDate.of(2026, 12, 18)

    @Test
    fun parserAcceptsPackageFormats() {
        val cases = listOf(
            "2027-01-15" to LocalDate.of(2027, 1, 15),
            "2027.01.15" to LocalDate.of(2027, 1, 15),
            "2027.1.15" to LocalDate.of(2027, 1, 15),
            "2027.1.5" to LocalDate.of(2027, 1, 5),
            "2027/1/15" to LocalDate.of(2027, 1, 15),
            "2027/01/15" to LocalDate.of(2027, 1, 15),
            "27.1.15" to LocalDate.of(2027, 1, 15),
            "27.01.15" to LocalDate.of(2027, 1, 15),
            "20270115" to LocalDate.of(2027, 1, 15),
            "2027. 1. 15." to LocalDate.of(2027, 1, 15),
            "2027.01.15." to LocalDate.of(2027, 1, 15),
            "  2027.1.15  " to LocalDate.of(2027, 1, 15),
            "2027 . 01 . 15" to LocalDate.of(2027, 1, 15),
            "2028.2.29" to LocalDate.of(2028, 2, 29),
            "99.12.31" to LocalDate.of(2099, 12, 31),
            "2027-1-5" to LocalDate.of(2027, 1, 5),
        )
        cases.forEach { (raw, expected) -> assertEquals(raw, expected, ExpiryDateText.parse(raw, today)) }
    }

    @Test
    fun parserRejectsInvalidDates() {
        val bad = listOf(
            "2027.02.30",
            "2027-02-29",
            "2027.13.01",
            "2027.0.10",
            "2027.1.32",
            "27.2.30",
            "20270230",
            "2027011",
            "202701150",
            "2027.01",
            "1.15",
            "2027년 1월 15일",
            "abc",
            "",
            "   ",
            "2027..1.15",
            "2027.1.15..",
            "+10000-01-01",
            "127.1.15",
        )
        bad.forEach { raw -> assertNull(raw, ExpiryDateText.parse(raw, today)) }
        assertNull(ExpiryDateText.parse(null))
    }

    @Test
    fun normalizeReturnsIsoOrTrimmedRaw() {
        assertEquals("2027-01-15", ExpiryDateText.normalize("2027. 1. 15."))
        assertEquals("2027-01-15", ExpiryDateText.normalize("20270115"))
        assertEquals("2027.2.30", ExpiryDateText.normalize(" 2027.2.30 "))
        assertEquals("2027-01-15", ExpiryDatePicker.normalizeOnBlur("27.1.15"))
        assertEquals("27.2.30", ExpiryDatePicker.normalizeOnBlur("27.2.30"))
    }

    @Test
    fun itemLotsUsesLenientParserAndStoresIso() {
        assertEquals(LocalDate.of(2027, 1, 15), ItemLots.parseDate("2027.1.15"))
        assertNull(ItemLots.parseDate("0001.1.1"))
        assertEquals(ItemLots.DATE_RANGE_MESSAGE, ItemLots.dateErrorMessage("1800.01.01", "fmt"))
        assertEquals("fmt", ItemLots.dateErrorMessage("2027.02.30", "fmt"))
        val add = ItemLots.buildAddLotInput("1", "2027.1.15", "", "USE_BY")
        assertTrue(add is LotInputResult.Ok)
        assertEquals("2027-01-15", (add as LotInputResult.Ok).value.expiryDate)
    }

    @Test
    fun editSheetRequestNormalizesDottedDate() {
        val initial = ItemEditFields(
            name = "우유", category = "DAIRY", locationId = 1L, quantity = 1.0, unit = "개",
            expiryType = "USE_BY", expiryDate = "2027-01-15", memo = null,
        )
        val same = buildItemUpdateRequest(initial, initial.copy(expiryDate = "2027.1.15"), lotLocked = false)
        assertNull(same.expiryDate)
        val changed = buildItemUpdateRequest(initial, initial.copy(expiryDate = "27.2.1"), lotLocked = false)
        assertEquals("2027-02-01", changed.expiryDate)
    }

    @Test
    fun pastDateRulesApplyToDottedInput() {
        assertTrue(PastExpiryDates.isPast("2026.12.17", today))
        assertFalse(PastExpiryDates.isPast("2026.12.18", today))
        // Phase 157: 두 자리 연도는 1년 안쪽 지난 날짜만 받는다(`24.8.28` 은 거절)
        assertEquals("2026-08-28", PastExpiryDates.earliestPast(listOf("2027.1.1", "26.8.28"), today))
        val decision = SubmitPastDateConfirm.decide(
            listOf(LotDraftRow(1.0, "20240828")),
            "USE_BY",
            today,
        )
        assertEquals(SubmitPastDateConfirm.Decision.Confirm("2024-08-28"), decision)
        assertTrue(PastDateChange.needsConfirm("2027-01-01", "2024.8.28", "USE_BY", today))
        assertFalse(PastDateChange.needsConfirm("2026-08-28", "26.8.28", "USE_BY", today))
        assertEquals("2024-08-28", PastDateChange.display("2024. 8. 28."))
    }

    @Test
    fun datePickerInitialAndMillis() {
        assertEquals(LocalDate.of(2027, 1, 15), ExpiryDatePicker.initialDate("2027.1.15", today))
        assertEquals(today, ExpiryDatePicker.initialDate("", today))
        assertEquals(today, ExpiryDatePicker.initialDate(null, today))
        assertEquals(today, ExpiryDatePicker.initialDate("2027.2.30", today))
        assertEquals(today, ExpiryDatePicker.initialDate("9999-12-31", today))
        val millis = ExpiryDatePicker.initialMillis("2027-01-15", today)
        assertEquals("2027-01-15", ExpiryDatePicker.fromMillis(millis))
        assertEquals("2027-01-15", ExpiryDatePicker.fromMillis(millis + 5 * 60 * 60 * 1000))
        assertEquals("확인", ExpiryDatePicker.CONFIRM_LABEL)
        assertEquals("취소", ExpiryDatePicker.CANCEL_LABEL)
    }

    @Test
    fun quantityValidationMatchesEditSheet() {
        assertEquals(500.0, QuantityDirectInput.validate("500").value!!, 0.0)
        assertEquals(1.5, QuantityDirectInput.validate("1.5").value!!, 0.0)
        assertEquals(1.5, QuantityDirectInput.validate("1,5").value!!, 0.0)
        assertEquals(1.23, QuantityDirectInput.validate("1.234").value!!, 0.0)
        assertEquals("수량을 입력해 주세요.", QuantityDirectInput.validate("").error)
        assertEquals("수량은 0보다 커야 해요.", QuantityDirectInput.validate("0").error)
        assertEquals("수량은 0보다 커야 해요.", QuantityDirectInput.validate("0.001").error)
        assertEquals("숫자로 입력해 주세요. 예: 1.5", QuantityDirectInput.validate("abc").error)
        assertEquals("수량은 99,999,999.99 이하로 입력해 주세요.", QuantityDirectInput.validate("100000000").error)
        assertEquals("1.5", QuantityDirectInput.initialText(1.5))
        assertEquals("500", QuantityDirectInput.initialText(500.0))
        assertEquals("수량 직접 입력, 지금 500g", QuantityDirectInput.editDescription(500.0, "g"))
    }

    @Test
    fun quantityChipsPerUnit() {
        assertEquals(listOf(100.0, 500.0, 1000.0), QuantityDirectInput.chips("g"))
        assertEquals(listOf(100.0, 500.0, 1000.0), QuantityDirectInput.chips("ml"))
        assertEquals(listOf(100.0, 500.0, 1000.0), QuantityDirectInput.chips(" mL "))
        assertEquals(listOf(0.5, 1.0, 2.0), QuantityDirectInput.chips("kg"))
        assertEquals(listOf(0.5, 1.0, 2.0), QuantityDirectInput.chips("L"))
        assertTrue(QuantityDirectInput.chips("개").isEmpty())
        assertTrue(QuantityDirectInput.chips("봉").isEmpty())
        assertTrue(QuantityDirectInput.chips(null).isEmpty())
        assertEquals("0.5kg", QuantityDirectInput.chipLabel(0.5, "kg"))
        assertEquals("1000ml", QuantityDirectInput.chipLabel(1000.0, "ml"))
        assertEquals("수량을 500g로 정하기", QuantityDirectInput.chipDescription(500.0, "g"))
    }

    @Test
    fun monthNavigationBounds() {
        val current = YearMonth.of(2026, 12)
        assertFalse(StatsMonthNavigation.canGoNext(current, current))
        assertTrue(StatsMonthNavigation.canGoPrev(current, current))
        assertEquals(YearMonth.of(2026, 11), StatsMonthNavigation.prev(current, current))
        assertEquals(current, StatsMonthNavigation.next(current, current))
        assertEquals(YearMonth.of(2024, 12), StatsMonthNavigation.earliest(current))
        val earliest = StatsMonthNavigation.earliest(current)
        assertFalse(StatsMonthNavigation.canGoPrev(earliest, current))
        assertEquals(earliest, StatsMonthNavigation.prev(earliest, current))
        assertTrue(StatsMonthNavigation.canGoNext(earliest, current))
        assertEquals(YearMonth.of(2026, 1), StatsMonthNavigation.next(YearMonth.of(2025, 12), current))
        assertEquals(current, StatsMonthNavigation.clamp(YearMonth.of(2027, 3), current))
        assertEquals(earliest, StatsMonthNavigation.clamp(YearMonth.of(2020, 1), current))
    }

    @Test
    fun monthNavigationFormatAndRestore() {
        val current = YearMonth.of(2026, 12)
        assertEquals("2026-03", StatsMonthNavigation.queryParam(YearMonth.of(2026, 3)))
        assertEquals("2025-12", StatsMonthNavigation.queryParam(YearMonth.of(2025, 12)))
        assertEquals(YearMonth.of(2026, 3), StatsMonthNavigation.restore("2026-03", current))
        assertEquals(current, StatsMonthNavigation.restore(null, current))
        assertEquals(current, StatsMonthNavigation.restore("bad", current))
        assertEquals(current, StatsMonthNavigation.restore("2027-01", current))
        assertEquals(YearMonth.of(2024, 12), StatsMonthNavigation.restore("2019-01", current))
        assertEquals("2026-11 소비 리포트", StatsMonthNavigation.title("2026-11"))
        assertEquals("◀ 지난 달", StatsMonthNavigation.PREV_LABEL)
        assertEquals("다음 달 ▶", StatsMonthNavigation.NEXT_LABEL)
    }

    @Test
    fun pastMonthStateMatchesHouseholdAndMonth() {
        val stats = MonthlyItemStats("2026-11", 3, 1, 75, null)
        val loaded = PastMonthStatsState.Loaded(7L, "2026-11", stats)
        assertEquals(loaded, loaded.forMonth(7L, "2026-11"))
        assertEquals(PastMonthStatsState.Idle, loaded.forMonth(8L, "2026-11"))
        assertEquals(PastMonthStatsState.Idle, loaded.forMonth(7L, "2026-10"))
        val failed = PastMonthStatsState.Failed(7L, "2026-10")
        assertEquals(failed, failed.forMonth(7L, "2026-10"))
        assertEquals(PastMonthStatsState.Idle, PastMonthStatsState.Idle.forMonth(7L, "2026-10"))
    }
}
