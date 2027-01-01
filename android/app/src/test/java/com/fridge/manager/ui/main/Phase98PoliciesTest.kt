package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 98: 프로세스 종료 뒤 메뉴 추천 입력 복원, 복원된 시트 대상이 끝내 없을 때 정리. */
class Phase98PoliciesTest {

    private fun reconcile(
        saved: TodayMenuHouseholdInputs,
        householdId: Long?,
        initialRec: Long? = null,
    ) = TodayMenuHouseholdInputs.reconcile(saved, householdId, initialRec)

    // ── 메뉴 추천 입력 ── (Phase 261: 동네 입력을 없앴다)

    @Test
    fun `복원 직후 가구를 아직 모르면 저장한 값을 그대로 둔다`() {
        val saved = TodayMenuHouseholdInputs(1L, listOf(3L, 4L), 9L)
        assertSame(saved, reconcile(saved, householdId = null))
    }

    @Test
    fun `가구가 정해져도 저장한 가구와 같으면 고른 재료와 추천을 유지한다`() {
        val saved = TodayMenuHouseholdInputs(1L, listOf(3L, 4L), 9L)
        assertSame(saved, reconcile(saved, householdId = 1L, initialRec = 2L))
    }

    @Test
    fun `저장한 가구와 다른 가구면 기본값으로 되돌린다`() {
        val saved = TodayMenuHouseholdInputs(1L, listOf(3L), 9L, excludeIngredients = listOf("두부"))
        assertEquals(
            TodayMenuHouseholdInputs(2L, emptyList(), 5L),
            reconcile(saved, householdId = 2L, initialRec = 5L),
        )
    }

    @Test
    fun `가구를 모를 때 저장한 값은 정해진 가구의 값으로 이어 쓴다`() {
        val fresh = TodayMenuHouseholdInputs.initial(null, null)
        val adopted = reconcile(fresh.copy(selectedItemIds = listOf(7L)), householdId = 3L, initialRec = 8L)
        assertEquals(TodayMenuHouseholdInputs(3L, listOf(7L), 8L), adopted)

        val chosen = TodayMenuHouseholdInputs(null, emptyList(), 4L)
        assertEquals(chosen.copy(ownerHouseholdId = 3L), reconcile(chosen, householdId = 3L, initialRec = 8L))
    }

    @Test
    fun `맞춘 결과를 다시 맞춰도 같다`() {
        val cases = listOf(
            TodayMenuHouseholdInputs(null, listOf(1L), null),
            TodayMenuHouseholdInputs(1L, listOf(1L), 2L),
            TodayMenuHouseholdInputs(2L, emptyList(), null),
        )
        for (saved in cases) {
            val once = reconcile(saved, householdId = 1L, initialRec = 6L)
            assertEquals(once, reconcile(once, householdId = 1L, initialRec = 6L))
        }
    }

    // ── 복원된 시트 대상 ──

    @Test
    fun `목록을 읽기 전에는 대상을 지우지 않는다`() {
        assertFalse(RestoredSheetTarget.shouldClear(targetId = 5L, loadedIds = null))
    }

    @Test
    fun `목록을 읽은 뒤에도 없는 대상은 한 번도 나타나지 않았어도 지운다`() {
        assertTrue(RestoredSheetTarget.shouldClear(targetId = 5L, loadedIds = setOf(1L, 2L)))
        assertTrue(RestoredSheetTarget.shouldClear(targetId = 5L, loadedIds = emptySet()))
        assertFalse(RestoredSheetTarget.shouldClear(targetId = 5L, loadedIds = setOf(5L)))
        assertFalse(RestoredSheetTarget.shouldClear(targetId = null, loadedIds = emptySet()))
    }

    @Test
    fun `다른 가구의 목록이거나 아직 읽기 전이면 읽은 목록으로 보지 않는다`() {
        val items = listOf(10L, 11L)
        assertEquals(setOf(10L, 11L), RestoredSheetTarget.loadedIdsFor(1L, 1L, items) { it })
        assertNull(RestoredSheetTarget.loadedIdsFor(2L, 1L, items) { it })
        assertNull(RestoredSheetTarget.loadedIdsFor(1L, null, emptyList<Long>()) { it })
        assertNull(RestoredSheetTarget.loadedIdsFor(null, null, emptyList<Long>()) { it })
        assertEquals(emptySet<Long>(), RestoredSheetTarget.loadedIdsFor(1L, 1L, emptyList<Long>()) { it })
    }
}
