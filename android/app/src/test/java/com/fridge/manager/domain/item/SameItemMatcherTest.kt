package com.fridge.manager.domain.item

import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 38: 같은 품목 찾기 규칙·합치기 요청 만들기 (`06-item-lots.md` 4.12, 5.3절). */
class SameItemMatcherTest {
    private fun item(
        id: Long,
        name: String = "김",
        unit: String = "봉",
        status: String = "ACTIVE",
        updatedAt: String? = "2026-12-01T00:00:00Z",
        expiryType: String = "BEST_BEFORE",
        quantity: Double = 2.0,
        locationPath: String = "냉장고 > 위칸",
    ) = FoodItem(
        id = id,
        householdId = 1,
        locationId = 3,
        locationPath = locationPath,
        name = name,
        category = "ETC",
        quantity = quantity,
        unit = unit,
        expiryDate = null,
        expiryType = expiryType,
        dDay = null,
        expiryState = ExpiryState.NONE,
        status = status,
        memo = null,
        updatedAt = updatedAt,
    )

    // ---- 이름 정규화 ----

    @Test
    fun `이름 정규화 - 앞뒤 공백 제거, 연속 공백 1칸, 영문 소문자`() {
        assertEquals("서울 우유 1l", SameItemMatcher.normalizeName("  서울   우유\t1L "))
        assertEquals("coke zero", SameItemMatcher.normalizeName("Coke  ZERO"))
        assertEquals("", SameItemMatcher.normalizeName("   "))
    }

    @Test
    fun `이름이 정규화 후 같으면 후보`() {
        val items = listOf(item(1, name = "Coke  Zero"), item(2, name = "콜라"))
        val found = SameItemMatcher.findCandidates(" coke zero ", "봉", items)
        assertEquals(listOf(1L), found.map { it.id })
    }

    @Test
    fun `이름 부분 일치나 공백 유무가 다르면 후보가 아니다`() {
        val items = listOf(item(1, name = "김밥"), item(2, name = "서울우유"))
        assertTrue(SameItemMatcher.findCandidates("김", null, items).isEmpty())
        assertTrue(SameItemMatcher.findCandidates("서울 우유", null, items).isEmpty())
    }

    @Test
    fun `빈 이름은 후보를 찾지 않는다`() {
        assertTrue(SameItemMatcher.findCandidates("  ", null, listOf(item(1, name = " "))).isEmpty())
    }

    // ---- 단위 ----

    @Test
    fun `단위는 앞뒤 공백 제거 후 같아야 하고 새 쪽이 비면 통과`() {
        assertTrue(SameItemMatcher.unitsMatch(" 봉 ", "봉"))
        assertTrue(SameItemMatcher.unitsMatch("", "봉"))
        assertTrue(SameItemMatcher.unitsMatch("  ", "봉"))
        assertTrue(SameItemMatcher.unitsMatch(null, "봉"))
        assertFalse(SameItemMatcher.unitsMatch("개", "봉"))
    }

    @Test
    fun `단위가 다르면 후보에서 빠진다`() {
        val items = listOf(item(1, unit = "봉"), item(2, unit = "개"))
        assertEquals(listOf(2L), SameItemMatcher.findCandidates("김", "개", items).map { it.id })
    }

    // ---- 상태·정렬 ----

    @Test
    fun `ACTIVE 품목만 후보`() {
        val items = listOf(item(1, status = "CONSUMED"), item(2, status = "DISCARDED"), item(3))
        assertEquals(listOf(3L), SameItemMatcher.findCandidates("김", "봉", items).map { it.id })
    }

    @Test
    fun `후보는 updated_at 내림차순, 같으면 id 내림차순`() {
        val items = listOf(
            item(1, updatedAt = "2026-12-01T00:00:00Z"),
            item(2, updatedAt = "2026-12-05T00:00:00Z"),
            item(3, updatedAt = "2026-12-05T00:00:00Z"),
            item(4, updatedAt = "2026-11-30T23:00:00Z"),
        )
        assertEquals(listOf(3L, 2L, 1L, 4L), SameItemMatcher.findCandidates("김", "봉", items).map { it.id })
    }

    @Test
    fun `updated_at 은 오프셋을 반영해 비교하고 읽을 수 없으면 뒤로`() {
        val items = listOf(
            // 2026-12-05T00:00Z 와 같은 시각 → id 내림차순
            item(1, updatedAt = "2026-12-05T09:00:00+09:00"),
            item(2, updatedAt = "2026-12-05T00:00:00.000000Z"),
            // 오프셋 없는 값은 UTC 로 본다
            item(3, updatedAt = "2026-12-06T00:00:00"),
            item(4, updatedAt = null),
            item(5, updatedAt = "garbage"),
        )
        assertEquals(listOf(3L, 2L, 1L, 5L, 4L), SameItemMatcher.findCandidates("김", "봉", items).map { it.id })
    }

    // ---- 표시 문구 ----

    @Test
    fun `후보 보조 문구는 장소 · 합계 수량 단위`() {
        assertEquals("냉장고 > 위칸 · 2.5봉", SameItemMatcher.candidateLabel(item(1, quantity = 2.5)))
        assertEquals("냉동실 · 1개", SameItemMatcher.candidateLabel(item(1, quantity = 1.0, unit = " ", locationPath = "냉동실")))
    }

    @Test
    fun `성공·부분 실패 문구`() {
        assertEquals("'김'에 묶음 2개를 추가했어요", SameItemMatcher.mergeSuccessMessage("김", 2))
        assertEquals("오류", SameItemMatcher.mergePartialFailureMessage("오류", 0))
        assertEquals("오류 (묶음 1개는 이미 추가됐어요)", SameItemMatcher.mergePartialFailureMessage("오류", 1))
    }

    @Test
    fun `MERGE_UNIT_MISMATCH 는 사용자 문구로, 모르는 코드는 null`() {
        assertTrue(SameItemMatcher.userMessageForErrorCode("MERGE_UNIT_MISMATCH")!!.contains("단위"))
        assertNull(SameItemMatcher.userMessageForErrorCode("ITEM_NOT_FOUND"))
        assertNull(SameItemMatcher.userMessageForErrorCode(null))
    }

    // ---- 등록 탭 합치기 요청 ----

    @Test
    fun `등록 탭 - 행 1개면 그 수량과 기한으로 묶음 1개`() {
        val result = SameItemMatcher.buildMergeLots(
            listOf(LotDraftRow(2.0, "2026-12-20")),
            "USE_BY",
            item(1),
        )
        assertEquals(LotInputResult.Ok(listOf(LotInput(2.0, "2026-12-20"))), result)
    }

    @Test
    fun `등록 탭 - 행이 여러 개면 행마다 묶음`() {
        val result = SameItemMatcher.buildMergeLots(
            listOf(LotDraftRow(2.0, "2026-12-20"), LotDraftRow(1.0, "2026-12-31")),
            "USE_BY",
            item(1),
        ) as LotInputResult.Ok
        assertEquals(listOf(LotInput(2.0, "2026-12-20"), LotInput(1.0, "2026-12-31")), result.value)
    }

    @Test
    fun `등록 탭 - 합칠 품목이 기한 없는 품목이면 기한을 보내지 않는다`() {
        val result = SameItemMatcher.buildMergeLots(
            listOf(LotDraftRow(2.0, "2026-12-20"), LotDraftRow(1.0, "2026-12-31")),
            "USE_BY",
            item(1, expiryType = "NONE"),
        ) as LotInputResult.Ok
        assertEquals(listOf(LotInput(2.0, null), LotInput(1.0, null)), result.value)
    }

    @Test
    fun `등록 탭 - 입력 쪽이 기한 없음이면 첫 행만, 기한 null`() {
        val result = SameItemMatcher.buildMergeLots(
            listOf(LotDraftRow(3.0, "2026-12-20"), LotDraftRow(1.0, "2026-12-31")),
            "NONE",
            item(1),
        ) as LotInputResult.Ok
        assertEquals(listOf(LotInput(3.0, null)), result.value)
    }

    @Test
    fun `등록 탭 - 잘못된 수량·날짜는 Invalid`() {
        assertTrue(
            SameItemMatcher.buildMergeLots(listOf(LotDraftRow(0.0, "2026-12-20")), "USE_BY", item(1))
                is LotInputResult.Invalid,
        )
        assertTrue(
            SameItemMatcher.buildMergeLots(listOf(LotDraftRow(1.0, "12/20")), "USE_BY", item(1))
                is LotInputResult.Invalid,
        )
    }

    // ---- 냉장고에 넣기 요청 ----

    @Test
    fun `이동 요청 - 합칠 품목이 없으면 기존처럼 새 품목`() {
        val plan = SameItemMatcher.buildMoveEntry(10, 3, "2026-12-17", null)
        assertEquals(MoveEntryPlan(10, 3, "2026-12-17", "USE_BY", null), plan)
        assertEquals(MoveEntryPlan(10, 3, null, "NONE", null), SameItemMatcher.buildMoveEntry(10, 3, null, null))
    }

    @Test
    fun `이동 요청 - 합치면 merge_into_item_id 를 넣는다`() {
        val plan = SameItemMatcher.buildMoveEntry(10, 3, "2026-12-17", item(7))
        assertEquals(MoveEntryPlan(10, 3, "2026-12-17", "USE_BY", 7), plan)
    }

    @Test
    fun `이동 요청 - 기한 없는 품목에 합치면 기한 null`() {
        val plan = SameItemMatcher.buildMoveEntry(10, 3, "2026-12-17", item(7, expiryType = "NONE"))
        assertEquals(MoveEntryPlan(10, 3, null, "NONE", 7), plan)
    }

    @Test
    fun `등록 탭 - 단위를 바꾸지 않아 단위가 null 이면 이름만으로 찾는다`() {
        val items = listOf(item(1, unit = "봉"), item(2, unit = "팩"))
        assertEquals(listOf(2L, 1L), SameItemMatcher.findCandidates("김", null, items).map { it.id })
    }

    @Test
    fun `합칠 묶음에는 단위가 없다 - 기존 품목 단위를 따른다`() {
        val result = SameItemMatcher.buildMergeLots(listOf(LotDraftRow(1.0, "2026-12-20")), "USE_BY", item(1, unit = "봉"))
            as LotInputResult.Ok
        // LotInput 은 수량·기한·메모만 가진다 (CreateItemLotRequest 에 unit 없음)
        assertEquals(LotInput(1.0, "2026-12-20", null), result.value.single())
    }
}
