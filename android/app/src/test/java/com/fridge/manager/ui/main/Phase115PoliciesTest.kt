package com.fridge.manager.ui.main

import com.fridge.manager.core.diagnostics.DiagnosticErrorKind
import com.fridge.manager.core.diagnostics.DiagnosticEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase115PoliciesTest {

    private fun event(code: String?, status: Int?, summary: String, hint: String? = null) = DiagnosticEvent(
        id = 1,
        timestamp = "t",
        method = "POST",
        path = "/api/v1/households/1/menu-recommendations",
        statusCode = status,
        errorKind = DiagnosticErrorKind.HTTP_ERROR,
        serverErrorCode = code,
        summary = summary,
        hint = hint,
    )

    @Test
    fun everyListedCodeHasUserMessageWithoutEnvOrProviderNames() {
        val codes = listOf(
            "AI_NOT_CONFIGURED", "AI_AUTH_ERROR", "AI_RATE_LIMITED", "AI_TIMEOUT", "AI_RECOMMENDATION_FAILED",
            "NO_FRIDGE_ONLY_MENU_FOUND", "NO_MENU_FOUND", "AI_FREE_QUOTA_EXHAUSTED", "AI_DAILY_LIMIT_REACHED",
        )
        val forbidden = listOf("OPENAI", "GEMINI", "API_KEY", "_KEY", "PY_AI", "env", "OpenAI", "Gemini", "환경 변수")
        for (code in codes) {
            val msg = Phase115MenuFailure.userMessage(code)
            assertTrue(code, !msg.isNullOrBlank())
            forbidden.forEach { assertFalse("$code: $it", msg!!.contains(it)) }
        }
        assertNull(Phase115MenuFailure.userMessage("SOMETHING_ELSE"))
        assertNull(Phase115MenuFailure.userMessage(null))
    }

    @Test
    fun statusFollowsServerPerCode() {
        assertEquals(503, Phase115MenuFailure.statusFor("AI_NOT_CONFIGURED"))
        assertEquals(502, Phase115MenuFailure.statusFor("AI_AUTH_ERROR"))
        assertEquals(429, Phase115MenuFailure.statusFor("AI_RATE_LIMITED"))
        assertEquals(504, Phase115MenuFailure.statusFor("AI_TIMEOUT"))
        assertEquals(422, Phase115MenuFailure.statusFor("NO_MENU_FOUND"))
        assertEquals(422, Phase115MenuFailure.statusFor("NO_FRIDGE_ONLY_MENU_FOUND"))
        assertEquals(429, Phase115MenuFailure.statusFor("AI_FREE_QUOTA_EXHAUSTED"))
        assertEquals(502, Phase115MenuFailure.statusFor(null))
        assertNull(Phase115MenuFailure.statusFor("UNKNOWN_CODE"))
        assertEquals(DiagnosticErrorKind.TIMEOUT, Phase115MenuFailure.errorKindFor("AI_TIMEOUT"))
        assertEquals(DiagnosticErrorKind.HTTP_ERROR, Phase115MenuFailure.errorKindFor("NO_MENU_FOUND"))
    }

    @Test
    fun presentKeepsServerMessageOnlyInHint() {
        val raw = event("AI_NOT_CONFIGURED", 503, "OPENAI_API_KEY 환경 변수를 설정하세요", hint = "detail")
        val shown = Phase115MenuFailure.present(raw)
        assertEquals(Phase115MenuFailure.userMessage("AI_NOT_CONFIGURED"), shown.summary)
        assertEquals("서버 메시지: OPENAI_API_KEY 환경 변수를 설정하세요 / detail", shown.hint)
        assertEquals(503, shown.statusCode)
        // 문구가 없는 코드는 그대로
        val other = event("INVALID_SELECTED_ITEMS", 400, "선택한 품목을 찾을 수 없습니다")
        assertEquals(other, Phase115MenuFailure.present(other))
    }

    @Test
    fun normalOutcomesHaveNoHttpBadge() {
        val noMenu = Phase115MenuFailure.present(event("NO_MENU_FOUND", 422, "server"))
        assertEquals(noMenu.summary, Phase115MenuFailure.toastMessage(noMenu))
        assertFalse(Phase115MenuFailure.showBadge(noMenu))
        val daily = event("AI_DAILY_LIMIT_REACHED", 429, "x")
        assertFalse(Phase115MenuFailure.toastMessage(daily).contains("HTTP"))
        val failed = Phase115MenuFailure.present(event("AI_RECOMMENDATION_FAILED", 502, "x"))
        assertTrue(Phase115MenuFailure.toastMessage(failed).startsWith("HTTP 502: "))
        assertTrue(Phase115MenuFailure.showBadge(failed))
    }

    @Test
    fun refreshItemsOnlyForStaleSelectionErrors() {
        assertTrue(Phase115MenuFailure.shouldRefreshItems("INVALID_SELECTED_ITEMS"))
        assertTrue(Phase115MenuFailure.shouldRefreshItems("EMPTY_FRIDGE_INVENTORY"))
        assertFalse(Phase115MenuFailure.shouldRefreshItems("NO_MENU_FOUND"))
        assertFalse(Phase115MenuFailure.shouldRefreshItems(null))
    }

    @Test
    fun emptySuccessIsTreatedAsFailure() {
        assertTrue(Phase115MenuFailure.isEmptySuccess("SUCCEEDED", 0))
        assertFalse(Phase115MenuFailure.isEmptySuccess("SUCCEEDED", 2))
        assertFalse(Phase115MenuFailure.isEmptySuccess("FAILED", 0))
        assertEquals("추천할 메뉴를 찾지 못했어요. 조건을 바꿔 다시 시도해 주세요.", Phase115MenuFailure.EMPTY_RESULT_MESSAGE)
    }

    @Test
    fun resumeAfterHouseholdSwitchOnlyWithPendingAndIdle() {
        assertTrue(Phase115HouseholdSwitchResume.shouldResume(42L, isGenerating = false))
        assertFalse(Phase115HouseholdSwitchResume.shouldResume(null, isGenerating = false))
        assertFalse(Phase115HouseholdSwitchResume.shouldResume(42L, isGenerating = true))
    }

    @Test
    fun linkShownOnlyForSafeWebUrls() {
        assertEquals("https://www.10000recipe.com/recipe/1", Phase115LinkPolicy.linkOrNull(" https://www.10000recipe.com/recipe/1 "))
        // Phase 121: http는 https로 올린 주소
        assertEquals("https://shop.test/p", Phase115LinkPolicy.linkOrNull("http://shop.test/p"))
        assertNull(Phase115LinkPolicy.linkOrNull("javascript:alert(1)"))
        assertNull(Phase115LinkPolicy.linkOrNull("intent://x#Intent;end"))
        assertNull(Phase115LinkPolicy.linkOrNull("https:///nohost"))
        assertNull(Phase115LinkPolicy.linkOrNull(""))
        assertNull(Phase115LinkPolicy.linkOrNull(null))
    }
}
