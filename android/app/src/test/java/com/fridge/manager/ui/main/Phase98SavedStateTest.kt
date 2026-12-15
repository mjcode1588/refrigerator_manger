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
            TodayMenuHouseholdInputs(7L, listOf(3L, 1L), 42L, "부산 해운대", regionEdited = true),
            TodayMenuHouseholdInputs(null, emptyList(), null, "", regionEdited = false),
        )
        for (value in values) {
            val saved = with(TodayMenuHouseholdInputs.Saver) { saverScope.save(value) }!!
            assertEquals(value, TodayMenuHouseholdInputs.Saver.restore(saved))
        }
    }
}
