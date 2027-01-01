package com.fridge.manager.ui.main

import com.fridge.manager.core.network.ValidationErrorMessages
import com.fridge.manager.domain.model.MenuRecommendation
import com.fridge.manager.domain.model.RecommendedMenu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 272: 메뉴 자리 바뀜(`MENU_CHANGED`)·바꾸기 복구·목록 합치기·문구. */
class Phase272PoliciesTest {

    private fun menu(title: String) = RecommendedMenu(
        title = title, summary = "s", cookMinutes = 10, difficulty = "보통", recipeUrl = null, recipeSource = "웹 레시피",
        usedExpiringItems = emptyList(), availableIngredients = emptyList(), missingIngredients = emptyList(),
    )

    private fun rec(id: Long, vararg titles: String) = MenuRecommendation(
        id = id, householdId = 1, modelName = "m", menus = titles.map { menu(it) },
        createdAt = "2026-12-30T03:00:00Z",
    )

    @Test
    fun menuChangedTitleAndPrompt() {
        val held = listOf(rec(9, "가", "나"))
        assertEquals("나", MenuChanged.titleOf(held, CookedMenuRef(9, 1)))
        assertNull(MenuChanged.titleOf(held, CookedMenuRef(9, 5)))
        assertNull(MenuChanged.titleOf(held, CookedMenuRef(8, 0)))
        assertNull(MenuChanged.titleOf(held, CookedMenuRef(9, -1)))
        assertTrue(MenuChanged.isMenuChanged("MENU_CHANGED"))
        assertFalse(MenuChanged.isMenuChanged(MenuReplace.CODE_CONFLICT))
        assertEquals("메뉴가 바뀌었어요. 화면을 새로 불러올게요.", MenuChanged.MESSAGE)
        assertFalse(UserMessageTone.isFormal(MenuChanged.MESSAGE) || UserMessageTone.hasJargon(MenuChanged.MESSAGE))

        val ref = CookedMenuRef(9, 1)
        val cooked = MenuFollowUpPrompt.afterCooked(1, ref, "나")
        assertEquals(MenuFollowUpAction.Like(ref, "나"), cooked.action)
        assertNull(MenuChanged.promptAfterSlotChanged(cooked, ref))
        assertSame(cooked, MenuChanged.promptAfterSlotChanged(cooked, CookedMenuRef(9, 0)))
        val dislike = MenuFollowUpPrompt.afterDislike(2, ref = ref, remainingToday = 2)
        assertEquals("다음 추천부터 덜 보여 드릴게요 (오늘 2회 남음)", dislike.message)
        assertNull(MenuChanged.promptAfterSlotChanged(dislike, ref))
        assertEquals(MenuFeedbackPolicy.DISLIKE_MESSAGE, MenuFollowUpPrompt.afterDislike(3).message)
        assertSame(null, MenuChanged.promptAfterSlotChanged(null, ref))
    }

    @Test
    fun replaceRecovery() {
        // 응답을 받지 못했거나 5xx 면 목록을 새로 받는다
        assertTrue(MenuReplaceRecovery.shouldRefreshAfterFailure(null, null))
        assertTrue(MenuReplaceRecovery.shouldRefreshAfterFailure(500, null))
        assertTrue(MenuReplaceRecovery.shouldRefreshAfterFailure(504, null))
        assertTrue(MenuReplaceRecovery.shouldRefreshAfterFailure(409, MenuChanged.CODE))
        assertTrue(MenuReplaceRecovery.shouldRefreshAfterFailure(404, MenuReplace.CODE_MENU_NOT_FOUND))
        assertFalse(MenuReplaceRecovery.shouldRefreshAfterFailure(409, MenuReplace.CODE_CONFLICT))
        assertFalse(MenuReplaceRecovery.shouldRefreshAfterFailure(429, "RATE_LIMITED"))
        // 키는 분명한 거절(4xx, 408 제외)에서만 버린다
        assertTrue(MenuReplaceRecovery.isDefinitiveFailure(409))
        assertTrue(MenuReplaceRecovery.isDefinitiveFailure(422))
        assertFalse(MenuReplaceRecovery.isDefinitiveFailure(408))
        assertFalse(MenuReplaceRecovery.isDefinitiveFailure(500))
        assertFalse(MenuReplaceRecovery.isDefinitiveFailure(null))
    }

    @Test
    fun listThatStartedBeforeAReplaceKeepsTheHeldRecommendation() {
        val freshness = MenuListFreshness()
        val stale = rec(9, "가", "나")
        val replaced = rec(9, "가", "계란말이")
        val token = freshness.requestToken()
        freshness.markReplaced(9)
        val merged = freshness.merge(listOf(stale, rec(8, "라")), listOf(replaced), token)
        assertSame(replaced, merged[0])
        assertEquals(listOf(9L, 8L), merged.map { it.id })
        // 바꾼 뒤에 시작한 목록은 서버 값
        val later = freshness.requestToken()
        assertSame(stale, freshness.merge(listOf(stale), listOf(replaced), later)[0])
        // 비우면 잊는다
        freshness.reset()
        assertSame(stale, freshness.merge(listOf(stale), listOf(replaced), token)[0])
    }

    @Test
    fun submissionKeysForMenuActions() {
        val keys = SubmissionKeyStore()
        val scope = SubmissionScopes.menuReplace(9, 1)
        val first = keys.keyFor(scope, 1L to listOf(9L, 1, "김치찌개"))
        assertEquals(first, keys.keyFor(scope, 1L to listOf(9L, 1, "김치찌개")))
        assertNotEquals(first, keys.keyFor(scope, 1L to listOf(9L, 1, "계란말이")))
        assertNotEquals(scope, SubmissionScopes.menuReplace(9, 2))
        keys.drop(scope)
        assertNull(keys.currentKey(scope))
        val catalog = keys.keyFor(SubmissionScopes.MENU_FROM_CATALOG, 1L to listOf(listOf("가", "나"), false, 30))
        assertEquals(catalog, keys.keyFor(SubmissionScopes.MENU_FROM_CATALOG, 1L to listOf(listOf("가", "나"), false, 30)))
        assertNotEquals(catalog, keys.keyFor(SubmissionScopes.MENU_FROM_CATALOG, 1L to listOf(listOf("가", "나"), true, 30)))
    }

    @Test
    fun validationLocAndCatalogTexts() {
        val titles = """{"detail":[{"type":"value_error","loc":["body","titles"],"msg":"x"}]}"""
        assertTrue(ValidationErrorMessages.locMentions(titles, "titles"))
        assertTrue(ValidationErrorMessages.locMentions("""{"detail":[{"loc":["body","a"]},{"loc":["body","titles",0]}]}""", "titles"))
        assertFalse(ValidationErrorMessages.locMentions("""{"detail":[{"loc":["body","max_cook_minutes"]}]}""", "titles"))
        assertFalse(ValidationErrorMessages.locMentions("""{"error":{"code":"IDEMPOTENCY_KEY_REUSED"}}""", "titles"))
        assertFalse(ValidationErrorMessages.locMentions("not json", "titles"))

        assertEquals("요리를 골라 주세요", CatalogPick.buttonLabel(0))
        assertEquals("고른 1개로 메뉴 만들기", CatalogPick.buttonLabel(1))
        assertEquals("펼침", CatalogPick.EXPANDED_STATE)
        assertEquals("접힘", CatalogPick.COLLAPSED_STATE)
        assertTrue(CatalogPick.chipsEnabled(CatalogPickState()))
        assertFalse(CatalogPick.chipsEnabled(CatalogPickState(isCreating = true)))
        assertFalse(CatalogPick.chipsEnabled(CatalogPickState(dailyCapReached = true)))
    }

    @Test
    fun locationDeleteParticleFollowsLastWord() {
        assertTrue(LocationDeleteCopy.cascadeConfirm("냉장고", 2, 3).startsWith("'냉장고' 장소와 보관 중 품목 3개와 하위 장소 2개가 삭제되고"))
        assertTrue(LocationDeleteCopy.cascadeConfirm("팬트리", 0, 0).startsWith("'팬트리' 장소가 삭제되고"))
    }
}
