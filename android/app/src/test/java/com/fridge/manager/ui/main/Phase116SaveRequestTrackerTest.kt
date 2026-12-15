package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase116SaveRequestTrackerTest {

    @Test
    fun secondStartWhileInFlightIsIgnored() {
        val tracker = SaveRequestTracker()
        val token = tracker.tryStart(SaveKeys.SHOPPING_CREATE)
        assertNotNull(token)
        // 회전 뒤 다시 만든 창에서 한 번 더 눌러도 두 번째 요청은 시작되지 않는다
        assertNull(tracker.tryStart(SaveKeys.SHOPPING_CREATE))
        assertEquals(setOf(SaveKeys.SHOPPING_CREATE), tracker.inFlight.value)
        // 다른 이름은 따로 진행
        assertNotNull(tracker.tryStart(SaveKeys.shoppingUpdate(3L)))
        assertEquals(2, tracker.inFlight.value.size)
    }

    @Test
    fun finishRecordsResultAndClearsInFlight() {
        val tracker = SaveRequestTracker()
        val token = tracker.tryStart(SaveKeys.CATEGORY_CREATE)!!
        tracker.finish(SaveKeys.CATEGORY_CREATE, token, "이미 있는 이름이에요")
        assertFalse(tracker.isInFlight(SaveKeys.CATEGORY_CREATE))
        assertEquals(SaveResult(token, "이미 있는 이름이에요"), tracker.results.value[SaveKeys.CATEGORY_CREATE])
        // 다시 시작하면 지난 결과는 지운다(새 창이 이전 결과로 닫히지 않게)
        val next = tracker.tryStart(SaveKeys.CATEGORY_CREATE)!!
        assertTrue(next > token)
        assertNull(tracker.results.value[SaveKeys.CATEGORY_CREATE])
    }

    @Test
    fun consumeRemovesOnlyMatchingToken() {
        val tracker = SaveRequestTracker()
        val key = SaveKeys.locationUpdate(5L)
        val first = tracker.tryStart(key)!!
        tracker.finish(key, first, null)
        tracker.consume(key, first + 100)
        assertNotNull(tracker.results.value[key])
        tracker.consume(key, first)
        assertNull(tracker.results.value[key])
    }

    @Test
    fun abandonAndStaleFinishDoNotRecordResult() {
        val tracker = SaveRequestTracker()
        val key = SaveKeys.LOCATION_CREATE
        val token = tracker.tryStart(key)!!
        tracker.abandon(key, token)
        assertFalse(tracker.isInFlight(key))
        assertTrue(tracker.results.value.isEmpty())
        // 이미 끝난 번호로 다시 끝내도 무시
        tracker.finish(key, token, null)
        assertTrue(tracker.results.value.isEmpty())
        val again = tracker.tryStart(key)!!
        tracker.finish(key, token, "old")
        assertTrue(tracker.isInFlight(key))
        tracker.finish(key, again, null)
        assertEquals(SaveResult(again, null), tracker.results.value[key])
    }

    @Test
    fun uiStateAppliesResultOnlyToAwaitingDialog() {
        val consumed = mutableListOf<Pair<String, Long>>()
        val state = SaveRequestUiState(
            inFlight = setOf(SaveKeys.categoryUpdate(1L)),
            results = mapOf(SaveKeys.SHOPPING_QUICK_ADD to SaveResult(4L, null)),
            consume = { key, token -> consumed += key to token },
        )
        assertTrue(state.isSaving(SaveKeys.categoryUpdate(1L)))
        assertFalse(state.isSaving(SaveKeys.categoryUpdate(2L)))
        assertTrue(state.shouldApply(SaveKeys.SHOPPING_QUICK_ADD, awaiting = true))
        // 닫았다 다시 연 창(기다리지 않음)은 반영하지 않는다
        assertFalse(state.shouldApply(SaveKeys.SHOPPING_QUICK_ADD, awaiting = false))
        assertFalse(state.shouldApply(SaveKeys.SHOPPING_CREATE, awaiting = true))
        state.consume(SaveKeys.SHOPPING_QUICK_ADD, 4L)
        assertEquals(listOf(SaveKeys.SHOPPING_QUICK_ADD to 4L), consumed)
    }

    @Test
    fun keysAreDistinctPerTarget() {
        val keys = setOf(
            SaveKeys.SHOPPING_QUICK_ADD,
            SaveKeys.SHOPPING_CREATE,
            SaveKeys.CATEGORY_CREATE,
            SaveKeys.LOCATION_CREATE,
            SaveKeys.shoppingUpdate(1L),
            SaveKeys.categoryUpdate(1L),
            SaveKeys.locationUpdate(1L),
        )
        assertEquals(7, keys.size)
        assertEquals("shopping-update:42", SaveKeys.shoppingUpdate(42L))
    }
}
