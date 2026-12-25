package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.ItemLot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer
import java.time.LocalDate
import java.time.YearMonth

class Phase110PoliciesTest {

    private fun nfd(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD)

    private fun item(
        id: Long,
        name: String,
        dDay: Int? = null,
        memo: String? = null,
        lots: List<ItemLot> = emptyList(),
    ) = FoodItem(
        id = id,
        householdId = 1,
        locationId = 1,
        locationPath = "냉장",
        name = name,
        category = "ETC",
        quantity = 1.0,
        unit = "개",
        expiryDate = null,
        expiryType = "NONE",
        dDay = dDay,
        expiryState = ExpiryState.NONE,
        status = "ACTIVE",
        memo = memo,
        lots = lots,
    )

    private fun lot(id: Long, openedAt: String? = null) =
        ItemLot(id = id, quantity = 1.0, expiryDate = null, dDay = null, expiryState = ExpiryState.NONE, openedAt = openedAt)

    // 검색: 분리형(NFD) 한글 이름·검색어도 찾고, 대소문자 구분 없음
    @Test
    fun search_matchesDecomposedHangulAndIgnoresCase() {
        assertTrue(InventorySearch.matches("우유", nfd("서울우유"), null))
        assertTrue(InventorySearch.matches(nfd("우유"), "서울우유", null))
        assertTrue(InventorySearch.matches("두부", "콩", nfd("두부 대신")))
        assertTrue(InventorySearch.matches("MILK", "Milk Tea", null))
        assertTrue(InventorySearch.matches("  ", "아무거나", null))
        assertFalse(InventorySearch.matches("치즈", nfd("서울우유"), nfd("메모")))
    }

    // 이름순: 한국어 정렬 규칙 + NFC, 분리형 이름이 맨 앞으로 가지 않음, 같은 이름은 id 순
    @Test
    fun nameOrder_usesKoreanCollatorOnNfcThenId() {
        val items = listOf(
            item(1, "다시마"),
            item(2, nfd("나물")),
            item(3, "가지"),
            item(5, "가지"),
            item(4, "가지"),
        )
        val sorted = InventoryItemOrder.sort(items, sortByName = true).map { it.id }
        assertEquals(listOf(3L, 4L, 5L, 2L, 1L), sorted)
    }

    /** Phase 215 */
    @Test
    fun `recent sort puts the latest registered first and unknown modes fall back to expiry`() {
        val items = listOf(item(1, "다시마"), item(5, "가지"), item(3, "나물"))
        assertEquals(listOf(5L, 3L, 1L), InventoryItemOrder.sort(items, InventorySortMode.RECENT).map { it.id })
        assertEquals(listOf(5L, 3L, 1L), InventoryItemOrder.sort(items, InventorySortMode.NAME).map { it.id })
        assertEquals(
            InventoryItemOrder.sort(items, sortByName = false).map { it.id },
            InventoryItemOrder.sort(items, "???").map { it.id },
        )
        assertEquals(true, InventorySortMode.isDefault("???"))
        assertEquals(false, InventorySortMode.isDefault(InventorySortMode.RECENT))
    }

    // 이름순: 대소문자는 1차 기준이 아님(apple 이 Banana 앞)
    @Test
    fun nameOrder_isNotCaseSensitiveAtPrimaryLevel() {
        val sorted = InventoryItemOrder.sort(listOf(item(1, "banana"), item(2, "Cherry"), item(3, "Apple")), true)
        assertEquals(listOf(3L, 1L, 2L), sorted.map { it.id })
    }

    // 기한순: D-day 빠른 순, 기한 없음 맨 뒤, 같은 D-day 는 이름순 규칙
    @Test
    fun expiryOrder_tieBreaksWithNameComparator() {
        val items = listOf(
            item(1, "없음", dDay = null),
            item(2, "다시마", dDay = 3),
            item(3, nfd("나물"), dDay = 3),
            item(4, "가지", dDay = 1),
        )
        assertEquals(listOf(4L, 3L, 2L, 1L), InventoryItemOrder.sort(items, sortByName = false).map { it.id })
    }

    // 필터: 지워진 장소·카테고리는 선택 해제
    @Test
    fun filterSelection_clearsMissingValues() {
        assertEquals(2L, InventoryFilterSelection.keepIfPresent(2L, listOf(1L, 2L)))
        assertNull(InventoryFilterSelection.keepIfPresent(3L, listOf(1L, 2L)))
        assertNull(InventoryFilterSelection.keepIfPresent(3L, emptyList()))
        assertNull(InventoryFilterSelection.keepIfPresent<Long>(null, listOf(1L)))
        assertEquals("VEG", InventoryFilterSelection.keepIfPresent("VEG", setOf("VEG", "MEAT")))
        assertNull(InventoryFilterSelection.keepIfPresent("FISH", setOf("VEG", "MEAT")))
    }

    // 임박 필터: 알림으로 열면 켜고, 가구가 바뀌면 끄며 A->B->A 로 돌아와도 다시 켜지 않음
    @Test
    fun expiringTracker_resetsOnHouseholdSwitch() {
        val t = ExpiringOpenTracker()
        assertFalse(t.initialExpiring(false, 0, 1L))
        assertTrue(t.initialExpiring(true, 1, 1L))
        assertFalse(t.initialExpiring(true, 1, 2L))
        assertFalse(t.initialExpiring(true, 1, 1L))
        // 알림을 다시 누르면(새 요청) 다시 켬
        assertTrue(t.initialExpiring(true, 2, 2L))
    }

    // 임박 필터: 앱이 막 켜져 가구를 아직 모를 때 연 요청은 처음 정해지는 가구에서 유지(Phase 100 흐름)
    @Test
    fun expiringTracker_keepsRequestWhenHouseholdBecomesKnown() {
        val t = ExpiringOpenTracker()
        assertTrue(t.initialExpiring(true, 1, null))
        assertTrue(t.initialExpiring(true, 1, 7L))
        assertFalse(t.initialExpiring(true, 1, 8L))
    }

    // 월 바뀜: 불러온 월과 KST 오늘의 월이 다를 때만 다시 불러옴
    @Test
    fun monthRollover_reloadsOnlyWhenMonthChanged() {
        val nov = YearMonth.of(2026, 11)
        assertTrue(MonthlyStatsMonthRollover.shouldReload(nov, LocalDate.of(2026, 12, 1)))
        assertFalse(MonthlyStatsMonthRollover.shouldReload(nov, LocalDate.of(2026, 11, 30)))
        assertFalse(MonthlyStatsMonthRollover.shouldReload(null, LocalDate.of(2026, 12, 1)))
        assertTrue(MonthlyStatsMonthRollover.shouldReload(YearMonth.of(2026, 12), LocalDate.of(2027, 1, 1)))
    }

    // 폐기 확인: id 로 지금 목록에서 다시 찾고, 없으면 null(창 닫음), 최신 이름을 씀
    @Test
    fun discardTarget_resolvesFromCurrentItems() {
        val items = listOf(item(1, "우유"), item(2, "두부"))
        assertEquals("두부", DiscardConfirmTarget.resolve(2L, items)?.name)
        assertNull(DiscardConfirmTarget.resolve(3L, items))
        assertNull(DiscardConfirmTarget.resolve(null, items))
        assertEquals("새 이름", DiscardConfirmTarget.resolve(1L, listOf(item(1, "새 이름")))?.name)
    }

    // 묶음 표시: 묶음 2개 이상이면 묶음 N, 개봉 묶음이 있으면 개봉
    @Test
    fun lotChips_showCountAndOpened() {
        assertEquals(emptyList<String>(), InventoryLotChips.labels(item(1, "a")))
        assertEquals(emptyList<String>(), InventoryLotChips.labels(item(1, "a", lots = listOf(lot(1)))))
        assertEquals(listOf("개봉"), InventoryLotChips.labels(item(1, "a", lots = listOf(lot(1, "2026-12-10")))))
        assertEquals(listOf("묶음 3"), InventoryLotChips.labels(item(1, "a", lots = listOf(lot(1), lot(2), lot(3)))))
        assertEquals(
            listOf("묶음 2", "개봉"),
            InventoryLotChips.labels(item(1, "a", lots = listOf(lot(1, "2026-12-10"), lot(2)))),
        )
    }
}
