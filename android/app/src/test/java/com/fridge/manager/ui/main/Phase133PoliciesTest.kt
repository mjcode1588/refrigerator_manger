package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.LotDraftRow
import com.fridge.manager.domain.item.ResolvedItemImport
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Phase 133: 지난 날짜 기한 방지 — AI 가져오기 지난 날짜 보류, 등록 전 지난 날짜 확인.
 * (테스트 이름은 ASCII)
 */
class Phase133PoliciesTest {
    private val today = LocalDate.of(2026, 12, 15)

    private fun newDraft() = AddItemDraftState(today = { today })

    private fun item(name: String, type: String, date: String?) =
        ResolvedItemImport(name, null, null, 1.0, null, type, date, null)

    @Test
    fun pastDetection_usesKstTodayAndIgnoresInvalid() {
        assertTrue(PastExpiryDates.isPast("2024-08-28", today))
        assertTrue(PastExpiryDates.isPast("2026-12-14", today))
        assertFalse(PastExpiryDates.isPast("2026-12-15", today))
        assertFalse(PastExpiryDates.isPast("2027-03-01", today))
        assertFalse(PastExpiryDates.isPast(null, today))
        assertFalse(PastExpiryDates.isPast("", today))
        assertFalse(PastExpiryDates.isPast("not-a-date", today))
        // UTC 2026-12-14 15:30 은 KST 2026-12-15 00:30 — 기기 시간대가 아닌 KST 오늘로 판단
        val clock = Clock.fixed(Instant.parse("2026-12-14T15:30:00Z"), ZoneOffset.UTC)
        val kstToday = kstDate(clock)
        assertEquals(today, kstToday)
        assertTrue(PastExpiryDates.isPast("2026-12-14", kstToday))
        assertEquals(
            "2024-08-28",
            PastExpiryDates.earliestPast(listOf("2027-01-01", "2026-01-01", "2024-08-28", null), today),
        )
        assertNull(PastExpiryDates.earliestPast(listOf("2026-12-15", "2027-01-01"), today))
    }

    @Test
    fun importApply_suppressesPastDateOnly() {
        val past = AiImportPastExpiry.apply(item("올리브유", "BEST_BEFORE", "2024-08-28"), today)
        assertEquals("NONE", past.expiryType)
        assertNull(past.expiryDate)
        assertEquals("2024-08-28", past.suspiciousDate)
        assertEquals("BEST_BEFORE", past.suspiciousType)

        val future = AiImportPastExpiry.apply(item("우유", "USE_BY", "2026-12-20"), today)
        assertEquals(AiImportPastExpiry.Applied("USE_BY", "2026-12-20"), future)
        val sameDay = AiImportPastExpiry.apply(item("두부", "USE_BY", "2026-12-15"), today)
        assertEquals("2026-12-15", sameDay.expiryDate)
        assertNull(sameDay.suspiciousDate)
        val none = AiImportPastExpiry.apply(item("대파", "NONE", null), today)
        assertEquals(AiImportPastExpiry.Applied("NONE", null), none)

        assertTrue(AiImportPastExpiry.showNotice("2024-08-28", "NONE", expiryDateEdited = false))
        assertFalse(AiImportPastExpiry.showNotice("2024-08-28", "USE_BY", expiryDateEdited = false))
        assertFalse(AiImportPastExpiry.showNotice("2024-08-28", "NONE", expiryDateEdited = true))
        assertFalse(AiImportPastExpiry.showNotice(null, "NONE", expiryDateEdited = false))
        assertEquals(
            "AI가 읽은 날짜(2024-08-28)가 이미 지났어요. 제조일자일 수 있어요.",
            AiImportPastExpiry.notice("2024-08-28"),
        )
    }

    @Test
    fun draftImport_holdsPastDatePerQueuedItemAndUseAnywayApplies() {
        val draft = newDraft()
        draft.loadImports(
            listOf(
                item("올리브유", "BEST_BEFORE", "2024-08-28"),
                item("우유", "USE_BY", "2026-12-20"),
                item("간장", "USE_BY", "2025-01-02"),
            ),
        )
        assertEquals("NONE", draft.expiryType)
        assertFalse(draft.expiryDateEdited)
        assertEquals("2024-08-28", draft.importPastExpiryDate)
        assertTrue(draft.showPastImportNotice)
        // 가져온 직후에는 고친 내용 없음
        assertFalse(draft.hasEditsSinceImport)

        draft.usePastImportDate()
        assertEquals("BEST_BEFORE", draft.expiryType)
        assertEquals("2024-08-28", draft.expiryDate)
        assertNull(draft.importPastExpiryDate)
        assertFalse(draft.showPastImportNotice)

        // 다음 품목(미래 날짜)은 그대로 채우고 안내 없음
        assertTrue(draft.advanceImportQueue())
        assertEquals("USE_BY", draft.expiryType)
        assertEquals("2026-12-20", draft.expiryDate)
        assertNull(draft.importPastExpiryDate)

        // 그다음 지난 날짜 품목은 다시 보류
        assertTrue(draft.advanceImportQueue())
        assertEquals("NONE", draft.expiryType)
        assertEquals("2025-01-02", draft.importPastExpiryDate)
        assertEquals("USE_BY", draft.importPastExpiryType)

        // 사용자가 유형을 직접 고르면 안내를 숨김
        draft.expiryType = "USE_BY"
        assertFalse(draft.showPastImportNotice)

        draft.clearFields()
        assertNull(draft.importPastExpiryDate)
        assertNull(draft.importPastExpiryType)
    }

    @Test
    fun draftSnapshot_keepsSuspiciousDate() {
        val draft = newDraft()
        draft.loadImports(listOf(item("올리브유", "BEST_BEFORE", "2024-08-28")))
        val json = Json.encodeToString(AddItemDraftSnapshot.serializer(), draft.toSnapshot())
        val restored = newDraft()
        restored.restoreFrom(Json.decodeFromString(AddItemDraftSnapshot.serializer(), json))
        assertEquals("2024-08-28", restored.importPastExpiryDate)
        assertEquals("BEST_BEFORE", restored.importPastExpiryType)
        assertTrue(restored.showPastImportNotice)
        // 예전 저장 형태(필드 없음)도 읽힘
        val old = Json { ignoreUnknownKeys = true }.decodeFromString(
            AddItemDraftSnapshot.serializer(),
            """{"name":"우유"}""",
        )
        assertNull(old.importPastExpiryDate)
    }

    @Test
    fun submitDecision_confirmsEarliestPastLotDate() {
        val rows = listOf(LotDraftRow(1.0, "2026-12-20"))
        assertEquals(
            SubmitPastDateConfirm.Decision.Proceed,
            SubmitPastDateConfirm.decide(rows, "USE_BY", today),
        )
        assertEquals(
            SubmitPastDateConfirm.Decision.Proceed,
            SubmitPastDateConfirm.decide(listOf(LotDraftRow(1.0, "2026-12-15")), "USE_BY", today),
        )
        // 추가 묶음 행의 지난 날짜도 확인, 가장 이른 날짜
        val mixed = listOf(
            LotDraftRow(1.0, "2026-12-20"),
            LotDraftRow(1.0, "2025-06-01"),
            LotDraftRow(1.0, "2024-08-28"),
        )
        assertEquals(
            SubmitPastDateConfirm.Decision.Confirm("2024-08-28"),
            SubmitPastDateConfirm.decide(mixed, "BEST_BEFORE", today),
        )
        // 기한 없음이면 날짜를 보내지 않으므로 확인 안 함
        assertEquals(
            SubmitPastDateConfirm.Decision.Proceed,
            SubmitPastDateConfirm.decide(mixed, "NONE", today),
        )
        // `그대로 등록`을 고른 뒤에는 바로 보냄
        assertEquals(
            SubmitPastDateConfirm.Decision.Proceed,
            SubmitPastDateConfirm.decide(mixed, "USE_BY", today, confirmed = true),
        )
        assertEquals(
            "유통기한 2024-08-28은(는) 오늘보다 이전이에요. 이대로 등록할까요?",
            SubmitPastDateConfirm.message("2024-08-28"),
        )
        assertEquals("이미 지난 날짜예요", SubmitPastDateConfirm.TITLE)
        assertEquals("날짜 고치기", SubmitPastDateConfirm.FIX_LABEL)
        assertEquals("그대로 등록", SubmitPastDateConfirm.PROCEED_LABEL)
    }
}
