package com.fridge.manager.ui.main

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fridge.manager.core.datastore.AiMenuPreferences
import com.fridge.manager.domain.item.ResolvedItemImport
import com.fridge.manager.domain.menu.AiProviderPreference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * Phase 94: 등록 초안 `SavedStateHandle` 저장·복원, 진행 중 추천 기억의 설정 저장소 저장·삭제.
 * (코루틴 람다가 클래스 파일 이름에 메서드 이름을 쓰므로 테스트 이름은 ASCII로 둔다.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase94SavedStateTest {

    @Test
    fun draft_survivesSavedStateRoundTrip_withoutPhotos() {
        val first = SavedStateHandle()
        val draft = AddItemDraftState(today = { LocalDate.of(2026, 12, 15) })
        AddItemDraftSaved.attach(first, draft)
        draft.importText = "AI 답변"
        draft.loadImports(
            listOf(
                ResolvedItemImport("우유", null, null, 1.0, null, "USE_BY", null, null),
                ResolvedItemImport("계란", null, null, 10.0, "개", "USE_BY", null, null),
            ),
        )
        draft.importText = "다시 붙여 넣은 답변"

        // 프로세스 종료 직전 저장 → 새 프로세스에서 되살린 handle
        val saved = first.savedStateProvider().saveState()
        val second = SavedStateHandle.createHandle(saved, null)
        val restored = AddItemDraftState(today = { LocalDate.of(2026, 12, 15) })
        AddItemDraftSaved.attach(second, restored)

        assertEquals("우유", restored.name)
        assertEquals("다시 붙여 넣은 답변", restored.importText)
        assertEquals(listOf("계란"), restored.importQueue.map { it.name })
        assertNull(restored.photos)
    }

    @Test
    fun pendingRecommendation_isStoredAndClearedWithoutTouchingProviderPreference() = runBlocking {
        val prefs = AiMenuPreferences(ApplicationProvider.getApplicationContext<Application>())
        prefs.setProviderPreference(AiProviderPreference.AUTO)
        prefs.clearPendingRecommendation()
        assertNull(prefs.readPendingRecommendation())

        prefs.setPendingRecommendation(householdId = 7L, recommendationId = 42L, savedAtMs = 1_000L)
        assertEquals(AiMenuPreferences.PendingRecommendation(7L, 42L, 1_000L), prefs.readPendingRecommendation())

        prefs.clearPendingRecommendation()
        assertNull(prefs.readPendingRecommendation())
        assertEquals(AiProviderPreference.AUTO, prefs.providerPreferenceFlow.first())
    }
}
