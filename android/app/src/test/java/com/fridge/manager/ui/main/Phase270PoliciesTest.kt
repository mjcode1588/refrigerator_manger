package com.fridge.manager.ui.main

import com.fridge.manager.data.repository.toMenuCandidateDomain
import com.fridge.manager.domain.model.MenuRecommendation
import com.fridge.manager.domain.model.RecommendedMenu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 270: `이 메뉴 말고 다른 요리로` 버튼 상태·오류 글·다시 보내기 규칙·자리 바꾸기. */
class Phase270PoliciesTest {

    private val ref = CookedMenuRef(9, 1)
    private val other = CookedMenuRef(9, 2)

    private fun menu(title: String) = RecommendedMenu(
        title = title, summary = "s", cookMinutes = 10, difficulty = "보통", recipeUrl = null, recipeSource = "웹 레시피",
        usedExpiringItems = emptyList(), availableIngredients = emptyList(), missingIngredients = emptyList(),
    )

    private fun rec(id: Long, vararg titles: String) = MenuRecommendation(
        id = id, householdId = 1, modelName = "m", menus = titles.map { menu(it) }, createdAt = "2026-12-30T03:00:00Z",
    )

    @Test
    fun buttonStateMachine() {
        val idle = MenuReplaceState()
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(ref, idle, isGenerating = false))
        // 추천 전체를 만드는 중이거나 서버 위치를 모르면 숨긴다
        assertEquals(MenuReplace.ButtonState.HIDDEN, MenuReplace.buttonState(ref, idle, isGenerating = true))
        assertEquals(MenuReplace.ButtonState.HIDDEN, MenuReplace.buttonState(CookedMenuRef(9, -1), idle, false))
        assertEquals(MenuReplace.ButtonState.HIDDEN, MenuReplace.buttonState(CookedMenuRef(0, 0), idle, false))

        // 누르면 그 카드만 진행 중, 또 누르면 무시
        val busy = idle.start(ref)!!
        assertEquals(MenuReplace.ButtonState.BUSY, MenuReplace.buttonState(ref, busy, false))
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(other, busy, false))
        assertNull(busy.start(ref))
        assertNotNull(busy.start(other))
        assertNull(idle.start(CookedMenuRef(9, -1)))

        // 성공·보통 실패면 다시 켜진다
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(ref, busy.succeeded(ref), false))
        assertEquals(idle, busy.failed(ref, "RATE_LIMITED"))
        assertEquals(idle, busy.failed(ref, MenuReplace.CODE_CONFLICT))
        assertEquals(idle, busy.failed(ref, null))
    }

    @Test
    fun limitReachedBlocksWholeRecommendationAndNoReplacementBlocksOneCard() {
        val limit = MenuReplaceState().start(ref)!!.failed(ref, MenuReplace.CODE_LIMIT_REACHED)
        assertTrue(limit.inFlight.isEmpty())
        assertEquals(MenuReplace.ButtonState.DISABLED, MenuReplace.buttonState(ref, limit, false))
        assertEquals(MenuReplace.ButtonState.DISABLED, MenuReplace.buttonState(other, limit, false))
        assertNull(limit.start(other))
        // 새 추천(다른 번호)은 다시 켜져 있다
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(CookedMenuRef(10, 1), limit, false))

        val none = MenuReplaceState().start(ref)!!.failed(ref, MenuReplace.CODE_NO_REPLACEMENT)
        assertEquals(MenuReplace.ButtonState.DISABLED, MenuReplace.buttonState(ref, none, false))
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(other, none, false))
        assertNull(none.start(ref))
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(CookedMenuRef(10, 1), none, false))
    }

    @Test
    fun conflictIsRetriedOnlyOnce() {
        assertTrue(MenuReplace.shouldRetry(MenuReplace.CODE_CONFLICT, attempt = 1))
        assertFalse(MenuReplace.shouldRetry(MenuReplace.CODE_CONFLICT, attempt = 2))
        for (code in listOf(MenuReplace.CODE_LIMIT_REACHED, MenuReplace.CODE_NO_REPLACEMENT, "RATE_LIMITED", null)) {
            assertFalse("$code", MenuReplace.shouldRetry(code, attempt = 1))
        }
        assertEquals(400L, MenuReplace.CONFLICT_RETRY_DELAY_MS)
    }

    @Test
    fun messages() {
        assertEquals("다른 요리로 바꿨어요: 계란말이", MenuReplace.successMessage("계란말이"))
        assertEquals("이 추천에서는 더 바꿀 수 없어요. 새로 추천받아 주세요.", MenuReplace.fallbackMessage(MenuReplace.CODE_LIMIT_REACHED))
        assertEquals("바꿀 만한 다른 요리를 찾지 못했어요.", MenuReplace.fallbackMessage(MenuReplace.CODE_NO_REPLACEMENT))
        assertEquals("다른 변경과 겹쳤어요. 잠시 후 다시 시도해 주세요.", MenuReplace.fallbackMessage(MenuReplace.CODE_CONFLICT))
        assertEquals(MenuReplace.GONE_MESSAGE, MenuReplace.fallbackMessage(MenuReplace.CODE_MENU_NOT_FOUND))
        assertEquals(MenuReplace.FAILED_MESSAGE, MenuReplace.fallbackMessage("RATE_LIMITED"))
        assertEquals(MenuReplace.FAILED_MESSAGE, MenuReplace.fallbackMessage(null))
        assertTrue(MenuReplace.shouldRefreshList(MenuReplace.CODE_RECOMMENDATION_NOT_FOUND))
        assertTrue(MenuReplace.shouldRefreshList(MenuReplace.CODE_NOT_SUCCEEDED))
        assertFalse(MenuReplace.shouldRefreshList(MenuReplace.CODE_LIMIT_REACHED))
        // 말씨: `~어요`
        val texts = listOf(
            MenuReplace.BUTTON_LABEL, MenuReplace.CAPTION, MenuReplace.BUSY_LABEL, MenuReplace.FAILED_MESSAGE,
            MenuReplace.LIMIT_REACHED_MESSAGE, MenuReplace.NO_REPLACEMENT_MESSAGE, MenuReplace.CONFLICT_MESSAGE,
            MenuReplace.GONE_MESSAGE, MenuReplace.successMessage("계란말이"),
        )
        texts.forEach { assertFalse(it, UserMessageTone.isFormal(it) || UserMessageTone.hasJargon(it)) }
    }

    @Test
    fun swapSlotChangesOnlyThatMenu() {
        val held = listOf(rec(9, "가", "나", "다"), rec(8, "라"))
        // Phase 272: 응답은 서버의 지금 값 — 다른 사람이 바꾼 다른 자리도 함께 반영한다(응답 전체)
        val response = rec(9, "가-서버", "계란말이", "다")
        val swapped = MenuReplace.swapSlot(held, response, menuIndex = 1)
        assertEquals(listOf("가-서버", "계란말이", "다"), swapped[0].menus.map { it.title })
        assertSame(response, swapped[0])
        assertSame(held[1], swapped[1])
        // 제목이 달라진 자리들(그 자리의 화면 평가 값을 버린다)
        assertEquals(listOf(0, 1), MenuReplace.changedSlots(held, response))
        assertEquals(listOf(1, 2), MenuReplace.changedSlots(held, rec(9, "가", "계란말이")))
        assertEquals(emptyList<Int>(), MenuReplace.changedSlots(listOf(held[1]), response))
        // 모양이 다르면 응답 전체
        assertSame(response, MenuReplace.swapSlot(listOf(rec(9, "가", "나")), response, 1)[0])
        assertSame(response, MenuReplace.swapSlot(held, response, 7)[0])
        // 들고 있지 않은 추천이면 그대로
        assertEquals(listOf(held[1]), MenuReplace.swapSlot(listOf(held[1]), response, 1))
    }

    @Test
    fun feedbackQueueForgetsReplacedMenu() {
        val queue = FeedbackSendQueue()
        queue.tap(ref, com.fridge.manager.domain.model.MenuRating.DISLIKE)
        assertTrue(queue.isInFlight(ref))
        assertTrue(queue.forget(ref))
        assertTrue(queue.snapshot().isEmpty())
        assertFalse(queue.isInFlight(ref))
        // 늦게 끝난 요청은 새 카드의 값을 건드리지 않고 알림도 없다
        assertEquals(FeedbackSendQueue.Step.Settled(null), queue.succeeded(ref, com.fridge.manager.domain.model.MenuRating.DISLIKE, true))
        assertTrue(queue.snapshot().isEmpty())
        assertFalse(queue.forget(ref))
    }

    @Test
    fun missingSelectionIsKeyedByTitleSoNewMenuStartsClean() {
        // 체크 상태는 추천 번호 + 메뉴 제목으로 저장한다 — 바뀐 메뉴는 제목이 달라 모두 체크로 시작한다
        assertTrue(MissingSelection.isChecked(emptyList(), "대파"))
    }

    // ---- 냉장고 재료로 만들 수 있는 요리 ----

    private fun candidate(title: String, minutes: Int? = 20, missing: List<String> = emptyList()) =
        com.fridge.manager.domain.model.MenuCandidate(title = title, minutes = minutes, missingMain = missing)

    @Test
    fun catalogChipLabel() {
        assertEquals("김치찌개 · 25분", CatalogPick.chipLabel(candidate("김치찌개", 25)))
        assertEquals("떡국 · 20분 · +떡", CatalogPick.chipLabel(candidate("떡국", 20, listOf("떡"))))
        assertEquals("잡채 · +당면 +시금치", CatalogPick.chipLabel(candidate("잡채", null, listOf("당면", "시금치"))))
        assertEquals("계란말이", CatalogPick.chipLabel(candidate("계란말이", null)))
        assertEquals("떡국, 20분, 떡 필요", CatalogPick.chipDescription(candidate("떡국", 20, listOf("떡"))))
        assertEquals("요리를 골라 주세요", CatalogPick.buttonLabel(0))
        assertEquals("고른 3개로 메뉴 만들기", CatalogPick.buttonLabel(3))
    }

    @Test
    fun catalogSelectionAllowsUpToThree() {
        var selected = emptyList<String>()
        for (title in listOf("가", "나", "다")) {
            val t = CatalogPick.toggle(selected, title)
            assertFalse(t.limitHit)
            selected = t.selected
        }
        assertEquals(listOf("가", "나", "다"), selected)
        // 네 번째는 넣지 않고 알린다
        val fourth = CatalogPick.toggle(selected, "라")
        assertTrue(fourth.limitHit)
        assertEquals(selected, fourth.selected)
        // 고른 것을 다시 누르면 빠진다(3개일 때도)
        val removed = CatalogPick.toggle(selected, "나")
        assertFalse(removed.limitHit)
        assertEquals(listOf("가", "다"), removed.selected)
        // 새 후보에 없는 선택은 버린다
        assertEquals(listOf("다"), CatalogPick.prune(selected, listOf(candidate("다"), candidate("마"))))
    }

    @Test
    fun catalogSectionIsExpandedOnlyWhenAiCannotBeUsed() {
        fun usable(
            disabled: Boolean = false, known: Boolean = true, key: Boolean = true, limit: Boolean = false,
            provider: Boolean = true, quota: Boolean = false,
        ) = CatalogPick.isAiUsable(disabled, known, key, limit, provider, quota)
        assertTrue(usable())
        assertTrue("상태를 아직 모르면 쓸 수 있다고 본다", usable(known = false, key = false))
        assertFalse(usable(disabled = true))
        assertFalse(usable(key = false))
        assertFalse(usable(limit = true))
        assertFalse(usable(provider = false))
        assertFalse(usable(quota = true))
        assertFalse(usable(known = false, quota = true))

        assertFalse(CatalogPick.isExpanded(userChoice = null, aiUsable = true))
        assertTrue(CatalogPick.isExpanded(userChoice = null, aiUsable = false))
        assertTrue(CatalogPick.isExpanded(userChoice = true, aiUsable = true))
        assertFalse(CatalogPick.isExpanded(userChoice = false, aiUsable = false))
    }

    @Test
    fun catalogCreateGateAndFailures() {
        val ready = CatalogPickState(candidates = listOf(candidate("가")), conditions = CatalogPickConditions(false, 30), selected = listOf("가"))
        assertTrue(CatalogPick.canCreate(ready, isGeneratingMenu = false))
        assertFalse(CatalogPick.canCreate(ready.copy(selected = emptyList()), false))
        assertFalse(CatalogPick.canCreate(ready.copy(isCreating = true), false))
        assertFalse(CatalogPick.canCreate(ready.copy(isLoading = true), false))
        assertFalse(CatalogPick.canCreate(ready.copy(dailyCapReached = true), false))
        assertFalse(CatalogPick.canCreate(ready, isGeneratingMenu = true))

        // Phase 272: `422` 는 검증 오류가 `titles` 를 가리킬 때만 후보 문제
        assertEquals(CatalogPick.CreateFailure.RefreshCandidates, CatalogPick.createFailure(422, null, titlesInvalid = true))
        assertEquals(CatalogPick.CreateFailure.Other, CatalogPick.createFailure(422, null))
        assertEquals(CatalogPick.CreateFailure.Other, CatalogPick.createFailure(422, "IDEMPOTENCY_KEY_REUSED"))
        assertEquals(CatalogPick.CreateFailure.Other, CatalogPick.createFailure(400, null, titlesInvalid = true))
        assertEquals(CatalogPick.CreateFailure.DailyCap, CatalogPick.createFailure(429, CatalogPick.CODE_DAILY_CAP))
        assertEquals(CatalogPick.CreateFailure.Other, CatalogPick.createFailure(429, "RATE_LIMITED"))
        assertEquals(CatalogPick.CreateFailure.Other, CatalogPick.createFailure(null, null))

        val texts = listOf(
            CatalogPick.TITLE, CatalogPick.EXPLANATION, CatalogPick.LOADING, CatalogPick.EMPTY, CatalogPick.LOAD_FAILED,
            CatalogPick.RELOAD_LABEL, CatalogPick.LIMIT_HINT, CatalogPick.CREATING_LABEL, CatalogPick.SUCCESS_MESSAGE,
            CatalogPick.CREATE_FAILED, CatalogPick.UNKNOWN_TITLE_MESSAGE, CatalogPick.DAILY_CAP_MESSAGE, CatalogPick.buttonLabel(2),
        )
        texts.forEach { assertFalse(it, UserMessageTone.isFormal(it) || UserMessageTone.hasJargon(it)) }
    }

    @Test
    fun catalogDtoParsingAndMapping() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val dto = json.decodeFromString<com.fridge.manager.core.network.MenuCandidatesDto>(
            """{"candidates":[{"title":"김치찌개","dish_type":"찌개","minutes":25,"owned_main":["김치","돼지고기"],
               "missing_main":[],"owned_optional":["두부","대파"],"extra":1},{"title":" 떡국 ","minutes":0,"missing_main":["떡"," "]}]}""",
        )
        assertEquals(2, dto.candidates.size)
        val first = dto.candidates[0].toMenuCandidateDomain()
        assertEquals(
            com.fridge.manager.domain.model.MenuCandidate(
                title = "김치찌개", dishType = "찌개", minutes = 25, ownedMain = listOf("김치", "돼지고기"),
                missingMain = emptyList(), ownedOptional = listOf("두부", "대파"),
            ),
            first,
        )
        val second = dto.candidates[1].toMenuCandidateDomain()
        assertEquals("떡국", second.title)
        assertNull(second.minutes)
        assertNull(second.dishType)
        assertEquals(listOf("떡"), second.missingMain)
        assertTrue(json.decodeFromString<com.fridge.manager.core.network.MenuCandidatesDto>("{}").candidates.isEmpty())

        // 요청 본문: 조리 시간 제한이 없으면 칸을 보내지 않는다
        val enc = kotlinx.serialization.json.Json
        assertEquals(
            """{"titles":["김치찌개","계란말이"],"fridge_only":false,"max_cook_minutes":30}""",
            enc.encodeToString(
                com.fridge.manager.core.network.MenuFromCatalogRequestDto.serializer(),
                com.fridge.manager.core.network.MenuFromCatalogRequestDto(listOf("김치찌개", "계란말이"), false, 30),
            ),
        )
        assertEquals(
            """{"titles":["김치찌개"],"fridge_only":true}""",
            enc.encodeToString(
                com.fridge.manager.core.network.MenuFromCatalogRequestDto.serializer(),
                com.fridge.manager.core.network.MenuFromCatalogRequestDto(listOf("김치찌개"), true, null),
            ),
        )
    }
}
