package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 255: 조건이 바뀌면 재고 목록 올리기, 장보기 추가 뒤 기다림 끝내기, 낮은 화면에서 고정 풀기,
 * 이어서 등록할 때 초점, 가구별 필터의 주인.
 */
class Phase255PoliciesTest {

    private fun key(
        householdId: Long? = 1,
        locationId: Long? = null,
        includeSub: Boolean = true,
        category: String? = null,
        expiry: String = "ALL",
        sort: String = InventorySortMode.EXPIRY,
        search: String = "",
    ) = InventoryQueryScroll.key(householdId, locationId, includeSub, category, expiry, sort, search)

    @Test
    fun inventoryQuery_eachVisibleConditionChangesTheKey() {
        val base = key()
        assertNotEquals(base, key(locationId = 4))
        assertNotEquals(key(locationId = 4), key(locationId = 4, includeSub = false))
        assertNotEquals(base, key(category = "DAIRY"))
        assertNotEquals(base, key(expiry = "EXPIRING"))
        assertNotEquals(base, key(sort = InventorySortMode.NAME))
        assertNotEquals(base, key(search = "우유"))
        assertNotEquals(base, key(householdId = 2))
    }

    @Test
    fun inventoryQuery_searchIsComparedTrimmed() {
        assertEquals(key(search = "우유"), key(search = "  우유 "))
        assertEquals(key(), key(search = "   "))
        // 검색어에 구분자가 들어 있어도 다른 조건과 섞이지 않는다
        assertNotEquals(key(category = "A", search = "B"), key(category = "A|B"))
    }

    @Test
    fun inventoryQuery_noKeyUntilHouseholdIsKnown() {
        assertNull(key(householdId = null))
        assertNull(key(householdId = null, locationId = 4, search = "우유"))
    }

    @Test
    fun inventoryQuery_scrollsOnlyOnRealChange() {
        // 처음 그릴 때(직전 조건 없음)는 올리지 않는다
        assertFalse(InventoryQueryScroll.shouldScrollToTop(null, key()))
        // 탭 복귀·회전: 저장해 둔 조건과 같다 → 보던 자리 그대로
        assertFalse(InventoryQueryScroll.shouldScrollToTop(key(locationId = 4), key(locationId = 4)))
        // 조건이 바뀜(알림으로 `임박`이 켜진 채 되살아난 경우 포함) → 맨 위
        assertTrue(InventoryQueryScroll.shouldScrollToTop(key(), key(locationId = 4)))
        assertTrue(InventoryQueryScroll.shouldScrollToTop(key(), key(expiry = "EXPIRING")))
        // 가구가 아직 없으면 비교하지 않는다
        assertFalse(InventoryQueryScroll.shouldScrollToTop(key(), key(householdId = null)))
    }

    @Test
    fun shoppingOwnAdd_onlyIdsNewToWholeListCount() {
        val all = setOf(1L, 2L, 3L)
        // 완료한 3번의 체크를 풀어 `살 것`으로 돌아옴: 새 행이 아니다
        assertFalse(ShoppingOwnAddWindow.hasNewRow(all, listOf(1L, 2L, 3L)))
        // 정말 새로 생긴 행
        assertTrue(ShoppingOwnAddWindow.hasNewRow(all, listOf(9L, 1L, 2L)))
        // 삭제·순서 변경·빈 목록은 아니다
        assertFalse(ShoppingOwnAddWindow.hasNewRow(all, listOf(2L, 1L)))
        assertFalse(ShoppingOwnAddWindow.hasNewRow(all, emptyList()))
        assertTrue(ShoppingOwnAddWindow.hasNewRow(emptyList(), listOf(1L)))
    }

    @Test
    fun shoppingOwnAdd_userInteractionEndsTheWindow() {
        assertFalse(ShoppingOwnAddWindow.userTookOver(markedInteractions = 3, currentInteractions = 3))
        assertTrue(ShoppingOwnAddWindow.userTookOver(markedInteractions = 3, currentInteractions = 4))
    }

    @Test
    fun shoppingOwnAdd_queueScrollsFirstAndThenOnlyIfUntouched() {
        // 내가 방금 시작한 추가의 첫 성공: 그 전에 목록을 건드렸어도 올린다(새 행이 보여야 함)
        assertTrue(ShoppingOwnAddWindow.scrollOnConfirmed(continuation = false, markedInteractions = 0, currentInteractions = 5))
        // 이어서 넣는 줄의 두 번째부터: 건드리지 않았으면 올리고, 건드렸으면 그대로 둔다
        assertTrue(ShoppingOwnAddWindow.scrollOnConfirmed(continuation = true, markedInteractions = 5, currentInteractions = 5))
        assertFalse(ShoppingOwnAddWindow.scrollOnConfirmed(continuation = true, markedInteractions = 5, currentInteractions = 6))
        // 줄이 도는 동안 표시는 줄을 시작했을 때 값 그대로, 새로 시작하면 지금 값
        assertEquals(5, ShoppingOwnAddWindow.mark(continuation = true, previousMark = 5, currentInteractions = 8))
        assertEquals(8, ShoppingOwnAddWindow.mark(continuation = false, previousMark = 5, currentInteractions = 8))
    }

    @Test
    fun pinnedHeader_onlyOnTallEnoughScreens() {
        // 가로 화면(360dp)·창 나눠 쓰기: 고정하지 않는다
        assertFalse(PinnedHeaderPolicy.shouldPin(360, 1.0f))
        assertFalse(PinnedHeaderPolicy.shouldPin(479, 1.0f))
        assertTrue(PinnedHeaderPolicy.shouldPin(480, 1.0f))
        assertTrue(PinnedHeaderPolicy.shouldPin(640, 1.0f))
        // 큰 글씨: 고정 구역이 커서 조금 더 높아야 한다. 보통 세로 화면(640dp~)은 그대로 고정
        assertFalse(PinnedHeaderPolicy.shouldPin(360, 2.0f))
        assertFalse(PinnedHeaderPolicy.shouldPin(480, 2.0f))
        assertTrue(PinnedHeaderPolicy.shouldPin(560, 2.0f))
        assertTrue(PinnedHeaderPolicy.shouldPin(640, 2.0f))
        assertTrue(PinnedHeaderPolicy.shouldPin(480, Float.NaN))
    }

    @Test
    fun keepAdding_focusOnlyWhenCountChangesWhileComposed() {
        // 화면을 처음 그릴 때: 저장한 값과 달라도(탭을 떠난 사이 등록 성공, 앱이 되살아남) 초점을 주지 않는다
        assertFalse(KeepAddingEntry.shouldFocus(firstComposition = true, clearedCount = 1, handledCount = 0))
        assertFalse(KeepAddingEntry.shouldFocus(firstComposition = true, clearedCount = 0, handledCount = 3))
        assertFalse(KeepAddingEntry.shouldFocus(firstComposition = true, clearedCount = 2, handledCount = 2))
        // 화면이 떠 있는 동안 바뀜: 초점
        assertTrue(KeepAddingEntry.shouldFocus(firstComposition = false, clearedCount = 1, handledCount = 0))
        assertFalse(KeepAddingEntry.shouldFocus(firstComposition = false, clearedCount = 1, handledCount = 1))
    }

    @Test
    fun householdScopedFilters_ownerSurvivesTheFrameWithoutHousehold() {
        // 앱이 되살아난 첫 화면(가구 없음): 저장해 둔 가구를 그대로 쓴다 → 되살린 필터가 남는다
        assertEquals(1L, HouseholdScopedFilters.owner(ownerId = 1, currentHouseholdId = null))
        // 가구가 정해지면 그 가구. 다르면 키가 바뀌어 필터가 초기화된다
        assertEquals(1L, HouseholdScopedFilters.owner(ownerId = 1, currentHouseholdId = 1))
        assertEquals(2L, HouseholdScopedFilters.owner(ownerId = 1, currentHouseholdId = 2))
        assertEquals(2L, HouseholdScopedFilters.owner(ownerId = null, currentHouseholdId = 2))
        assertNull(HouseholdScopedFilters.owner(ownerId = null, currentHouseholdId = null))
    }
}
