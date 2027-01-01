package com.fridge.manager.ui.main

import android.app.Application
import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Phase 98: 메뉴 추천 입력(가구 번호 포함) 저장 변환 왕복. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase98SavedStateTest {

    private val saverScope = SaverScope { true }

    @Test
    fun householdInputs_surviveSaverRoundTrip() {
        val values = listOf(
            TodayMenuHouseholdInputs(7L, listOf(3L, 1L), 42L),
            TodayMenuHouseholdInputs(null, emptyList(), null),
            // Phase 226: 이번만 뺄 재료도 왕복
            TodayMenuHouseholdInputs(7L, listOf(3L), 42L, excludeIngredients = listOf("두부", "버섯")),
        )
        for (value in values) {
            val saved = with(TodayMenuHouseholdInputs.Saver) { saverScope.save(value) }!!
            assertEquals(value, TodayMenuHouseholdInputs.Saver.restore(saved))
        }
    }

    // Phase 226: 예전에 저장한 값(이번만 뺄 재료 키 없음)도 그대로 복원한다
    // Phase 261: 예전에 저장된 동네 값(`region`·`regionEdited`)은 읽지 않고 버린다
    @Test
    fun householdInputs_restoreOldBundleWithoutExclusions() {
        val old = android.os.Bundle().apply {
            putLong("owner", 7L)
            putLongArray("items", longArrayOf(3L, 1L))
            putLong("recommendation", 42L)
            putString("region", "부산 해운대")
            putBoolean("regionEdited", true)
        }
        assertEquals(
            TodayMenuHouseholdInputs(7L, listOf(3L, 1L), 42L),
            TodayMenuHouseholdInputs.Saver.restore(old),
        )
        // 다시 저장하면 동네 키가 남지 않는다
        val resaved = with(TodayMenuHouseholdInputs.Saver) {
            saverScope.save(TodayMenuHouseholdInputs.Saver.restore(old)!!)
        }!!
        assertEquals(false, resaved.containsKey("region"))
        assertEquals(false, resaved.containsKey("regionEdited"))
    }
}
