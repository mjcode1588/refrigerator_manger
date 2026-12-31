package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 254: 되살린 필터 지키기, 고정 구역 크기 기준, 이어서 등록할 때 내릴 위치, 추천 결과로 내리기 풀기. */
class Phase254PoliciesTest {

    @Test
    fun restoredFilter_keptUntilListLoadedOnce() {
        // 앱이 되살아난 첫 화면: 장소 목록이 아직 비어 있다 → 되살린 선택을 그대로 둔다
        assertEquals(4L, RestoredFilterGuard.resolve(4L, emptyList(), loadedOnce = false))
        // 읽은 뒤: 있으면 그대로, 지워졌으면 푼다(Phase 110 그대로)
        assertEquals(4L, RestoredFilterGuard.resolve(4L, listOf(1L, 4L), loadedOnce = true))
        assertNull(RestoredFilterGuard.resolve(4L, listOf(1L, 2L), loadedOnce = true))
        // 읽은 뒤 모두 지워져 비었을 때도 푼다
        assertNull(RestoredFilterGuard.resolve(4L, emptyList(), loadedOnce = true))
    }

    @Test
    fun restoredFilter_noSelectionStaysNull() {
        assertNull(RestoredFilterGuard.resolve<Long>(null, emptyList(), loadedOnce = false))
        assertNull(RestoredFilterGuard.resolve<Long>(null, listOf(1L), loadedOnce = true))
        assertEquals("DAIRY", RestoredFilterGuard.resolve("DAIRY", emptyList(), loadedOnce = false))
        assertNull(RestoredFilterGuard.resolve("CUSTOM", listOf("DAIRY"), loadedOnce = true))
    }

    @Test
    fun pinnedHeader_fitsBelow45PercentOf640dp() {
        assertTrue(InventoryPinnedHeader.fits(140f))
        assertTrue(InventoryPinnedHeader.fits(287.9f))
        assertFalse(InventoryPinnedHeader.fits(288f))
        assertFalse(InventoryPinnedHeader.fits(400f))
    }

    @Test
    fun keepAddingFocus_scrollTargetIsNameBlockTop() {
        assertEquals(620, KeepAddingFocus.scrollTarget(620))
        assertEquals(0, KeepAddingFocus.scrollTarget(0))
        // 아직 위치를 못 읽었거나 이상한 값이면 맨 위
        assertEquals(0, KeepAddingFocus.scrollTarget(-5))
    }

    @Test
    fun pendingResultScroll_clearedWhenUserPicksAnotherRecommendation() {
        assertNull(MenuResultScrollPending.afterUserSelect(pendingId = 5, selectedId = 3))
        assertNull(MenuResultScrollPending.afterUserSelect(pendingId = 5, selectedId = null))
        // 기다리던 바로 그 추천을 골랐으면 그대로 둔다(화면에 올라오면 내려감)
        assertEquals(5L, MenuResultScrollPending.afterUserSelect(pendingId = 5, selectedId = 5))
        assertNull(MenuResultScrollPending.afterUserSelect(pendingId = null, selectedId = 5))
        assertTrue(MenuResultScrollPending.TIMEOUT_MS in 2_000L..10_000L)
    }
}
