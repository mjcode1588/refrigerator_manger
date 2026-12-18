package com.fridge.manager.ui.main

import com.fridge.manager.core.network.CreateItemRequest
import com.fridge.manager.domain.item.CreateLotsPlan
import com.fridge.manager.domain.item.ExpiryDateText
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.item.LotDraftRow
import com.fridge.manager.domain.item.LotInputResult
import com.fridge.manager.domain.item.SameItemMatcher
import java.time.LocalDate
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 157 — 점 날짜 한 줄 등록 ISO, 두 자리 연도 거절, 가구 나가기 404·403, 비밀번호 변경 충돌 문구. */
class Phase157PoliciesTest {

    private val today = LocalDate.of(2026, 12, 18)

    private fun base(rawExpiry: String?) = CreateItemRequest(
        locationId = 1L,
        name = "우유",
        quantity = 1.0,
        unit = "개",
        expiryDate = rawExpiry,
        expiryType = "USE_BY",
    )

    @Test
    fun singleRowDottedDateIsSentAsIso() {
        // 칸에서 나가기 전(정리 전) 원문이 그대로 들어온 경우
        val plan = ItemLots.buildCreateLots(listOf(LotDraftRow(1.0, "2027.1.15")), "USE_BY", today)
        assertTrue(plan is CreateLotsPlan.Single)
        val request = CreateItemRequestBuilder.build(base("2027.1.15"), plan)
        assertNotNull(request)
        assertEquals("2027-01-15", request!!.expiryDate)
        assertNull(request.lots)
        val body = Json.encodeToString(CreateItemRequest.serializer(), request)
        assertTrue(body, body.contains("\"expiry_date\":\"2027-01-15\""))
        assertFalse(body, body.contains("2027.1.15"))
    }

    @Test
    fun compactAndTwoDigitYearSingleRowAreIso() {
        listOf("20270115", "27.1.15", "2027. 1. 15.", "2027/1/15").forEach { raw ->
            val plan = ItemLots.buildCreateLots(listOf(LotDraftRow(1.0, raw)), "USE_BY", today)
            assertEquals(raw, "2027-01-15", CreateItemRequestBuilder.build(base(raw), plan)?.expiryDate)
        }
    }

    @Test
    fun multipleRowsAreIsoAndTopLevelIsEarliest() {
        val plan = ItemLots.buildCreateLots(
            listOf(LotDraftRow(1.0, "2027.2.1"), LotDraftRow(2.0, "27.1.15")),
            "USE_BY",
            today,
        )
        val request = CreateItemRequestBuilder.build(base("2027.2.1"), plan)!!
        assertEquals("2027-01-15", request.expiryDate)
        assertEquals(listOf("2027-02-01", "2027-01-15"), request.lots!!.map { it.expiryDate })
        assertEquals(3.0, request.quantity, 0.0)
    }

    @Test
    fun noExpiryAndInvalidPlans() {
        val none = ItemLots.buildCreateLots(listOf(LotDraftRow(1.0, "2027.1.15")), "NONE", today)
        assertNull(CreateItemRequestBuilder.build(base(null).copy(expiryType = "NONE"), none)!!.expiryDate)
        val blank = ItemLots.buildCreateLots(listOf(LotDraftRow(1.0, "")), "USE_BY", today)
        assertNull(CreateItemRequestBuilder.build(base(""), blank)!!.expiryDate)
        val invalid = ItemLots.buildCreateLots(listOf(LotDraftRow(1.0, "2027.2.30")), "USE_BY", today)
        assertTrue(invalid is CreateLotsPlan.Invalid)
        assertNull(CreateItemRequestBuilder.build(base("2027.2.30"), invalid))
    }

    @Test
    fun lotDialogsAndShoppingMoveSendIso() {
        val add = ItemLots.buildAddLotInput("1", "2027.1.15", "", "USE_BY")
        assertEquals("2027-01-15", (add as LotInputResult.Ok).value.expiryDate)
        assertEquals("2027-01-15", ItemLots.isoDateOrNull("27.1.15", today))
        assertNull(ItemLots.isoDateOrNull("  ", today))
        assertNull(ItemLots.isoDateOrNull("2027.2.30", today))
        val move = SameItemMatcher.buildMoveEntry(1L, 2L, "2027.1.15", null)
        assertEquals("2027-01-15", move.expiryDate)
        assertEquals("2027-01-15", SameItemMatcher.buildMoveEntry(1L, 2L, "2027-01-15", null).expiryDate)
        assertNull(SameItemMatcher.buildMoveEntry(1L, 2L, null, null).expiryDate)
    }

    @Test
    fun twoDigitYearMoreThanAYearAgoIsRejected() {
        // 유럽식 `15.01.27` → 2015-01-27 로 조용히 바뀌지 않게
        assertNull(ExpiryDateText.parse("15.01.27", today))
        assertTrue(ExpiryDateText.isTwoDigitYearTooOld("15.01.27", today))
        assertEquals("15.01.27", ExpiryDateText.normalize("15.01.27", today))
        // 경계: 365일 전까지는 받고, 366일 전은 거절
        assertEquals(LocalDate.of(2025, 12, 18), ExpiryDateText.parse("25.12.18", today))
        assertFalse(ExpiryDateText.isTwoDigitYearTooOld("25.12.18", today))
        assertNull(ExpiryDateText.parse("25.12.17", today))
        assertTrue(ExpiryDateText.isTwoDigitYearTooOld("25.12.17", today))
        // 미래·최근 두 자리 연도는 그대로
        assertEquals(LocalDate.of(2027, 1, 15), ExpiryDateText.parse("27.1.15", today))
        assertEquals(LocalDate.of(2026, 8, 28), ExpiryDateText.parse("26.8.28", today))
        // 네 자리 연도는 오래된 날짜도 그대로
        assertEquals(LocalDate.of(2015, 1, 27), ExpiryDateText.parse("2015.01.27", today))
        assertFalse(ExpiryDateText.isTwoDigitYearTooOld("2015.01.27", today))
        assertEquals(LocalDate.of(2015, 1, 27), ExpiryDateText.parse("20150127", today))
        // 달력에 없는 날짜는 이유가 두 자리 연도가 아니다
        assertFalse(ExpiryDateText.isTwoDigitYearTooOld("15.2.30", today))
        assertFalse(ExpiryDateText.isTwoDigitYearTooOld("abc", today))
        assertFalse(ExpiryDateText.isTwoDigitYearTooOld(null, today))
    }

    @Test
    fun twoDigitYearMessageIsShownWhereDateErrorsAre() {
        val message = "연도는 네 자리로 적어 주세요 (예: 2027.01.15)"
        assertEquals(message, ExpiryDateText.TWO_DIGIT_YEAR_MESSAGE)
        assertEquals(message, ItemLots.dateErrorMessage("15.01.27", "fmt", today))
        assertEquals("fmt", ItemLots.dateErrorMessage("15.02.30", "fmt", today))
        assertEquals(ItemLots.DATE_RANGE_MESSAGE, ItemLots.dateErrorMessage("1800.01.01", "fmt", today))
        assertNull(ItemLots.parseDate("15.01.27", today))

        val plan = ItemLots.buildCreateLots(
            listOf(LotDraftRow(1.0, "2027.1.15"), LotDraftRow(1.0, "15.01.27")),
            "USE_BY",
            today,
        )
        assertEquals(CreateLotsPlan.Invalid("2번째 묶음: $message"), plan)
        val add = ItemLots.buildAddLotInput("1", "15.01.27", "", "USE_BY")
        assertEquals(LotInputResult.Invalid(message), add)
        // 달력의 처음 날짜·칸에서 나갈 때 정리도 받지 않는다(오류 표시 유지)
        assertEquals(today, ExpiryDatePicker.initialDate("15.01.27", today))
        assertEquals("15.01.27", ExpiryDatePicker.normalizeOnBlur("15.01.27"))
        // 지난 날짜 확인 창은 뜨지 않는다(먼저 입력 오류)
        assertFalse(PastExpiryDates.isPast("15.01.27", today))
    }

    @Test
    fun leaveTreats404And403AsAlreadyLeft() {
        assertTrue(LeaveHouseholdPolicy.treatAsAlreadyLeft(404))
        assertTrue(LeaveHouseholdPolicy.treatAsAlreadyLeft(403))
        // 마지막 방장(400 LAST_OWNER_CANNOT_LEAVE)·서버 오류·네트워크 오류는 그대로 실패
        assertFalse(LeaveHouseholdPolicy.treatAsAlreadyLeft(400))
        assertFalse(LeaveHouseholdPolicy.treatAsAlreadyLeft(409))
        assertFalse(LeaveHouseholdPolicy.treatAsAlreadyLeft(500))
        assertFalse(LeaveHouseholdPolicy.treatAsAlreadyLeft(null))
    }

    @Test
    fun passwordChangeConflictMapsToRetryLater() {
        assertEquals("잠시 뒤 다시 시도해 주세요", PasswordChangeRules.forError("PASSWORD_CHANGE_CONFLICT", "서버 문구"))
        assertEquals(PasswordChangeRules.WRONG_CURRENT, PasswordChangeRules.forError("INVALID_CURRENT_PASSWORD", null))
        assertNull(PasswordChangeRules.forError("SOMETHING_ELSE", null))
    }
}
