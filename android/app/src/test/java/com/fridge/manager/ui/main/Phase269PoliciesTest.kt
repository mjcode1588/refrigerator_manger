package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.MenuRating
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 269: 오늘 메뉴·등록·장보기 다듬기의 순수 규칙. */
class Phase269PoliciesTest {

    // ---------------------------------------------------------------------------------------------
    // 진행 단계 글
    // ---------------------------------------------------------------------------------------------

    @Test
    fun stage_label_maps_server_stages_to_plain_words() {
        assertEquals("냉장고 재료를 살펴보고 있어요", MenuStageLabel.of("냉장고 재료 분석 중..."))
        assertEquals("어울리는 요리를 고르고 있어요", MenuStageLabel.of("AI 메뉴 생성 중 (gpt-5.6-luna)..."))
        assertEquals("어울리는 요리를 고르고 있어요", MenuStageLabel.of("AI 메뉴 생성 중..."))
        assertEquals("레시피를 찾아보고 있어요", MenuStageLabel.of("딥리서치 에이전트 실행 중..."))
        assertEquals("진행 중인 추천을 확인하고 있어요", MenuStageLabel.of("진행 중인 추천 확인 중..."))
    }

    @Test
    fun stage_label_keeps_retry_count_when_reconnecting() {
        assertEquals("연결이 잠깐 끊겼어요. 다시 확인하고 있어요 (2/3)", MenuStageLabel.of("네트워크 재연결 중... (2/3)"))
        assertEquals("연결이 잠깐 끊겼어요. 다시 확인하고 있어요 (1/3)", MenuStageLabel.of(" 네트워크 재연결 중... (1 / 3) "))
        assertEquals("연결이 잠깐 끊겼어요. 다시 확인하고 있어요", MenuStageLabel.of("네트워크 재연결 중..."))
    }

    @Test
    fun stage_label_falls_back_for_app_side_null_and_unknown() {
        val fallback = "메뉴를 준비하고 있어요"
        assertEquals(fallback, MenuStageLabel.of(null))
        assertEquals(fallback, MenuStageLabel.of(""))
        assertEquals(fallback, MenuStageLabel.of("   "))
        assertEquals(fallback, MenuStageLabel.of("AI 추천 요청 전송 중..."))
        assertEquals(fallback, MenuStageLabel.of("AI가 메뉴를 생성 중입니다..."))
        assertEquals(fallback, MenuStageLabel.of("AI 추천 준비 중..."))
        assertEquals(fallback, MenuStageLabel.of("stage_7 running (claude-x)"))
        assertEquals(fallback, MenuStageLabel.of("검증 단계 실행 중 (gpt-5.6-terra)..."))
    }

    @Test
    fun stage_label_never_shows_model_names_or_internal_words() {
        val raws = listOf(
            "AI 메뉴 생성 중 (gpt-5.6-luna)...",
            "AI 메뉴 생성 중 (gemini-3-flash)...",
            "딥리서치 에이전트 실행 중 (o5-deep-research)...",
            "냉장고 재료 분석 중 (gpt-5.6-luna)",
            "네트워크 재연결 중... (3/3)",
            "알 수 없는 단계 (gpt-x)",
            null,
        )
        for (raw in raws) {
            val shown = MenuStageLabel.of(raw)
            listOf("gpt", "gemini", "o5", "에이전트", "딥리서치", "AI", "...").forEach { word ->
                assertFalse("'$raw' → '$shown' 에 '$word'", shown.contains(word, ignoreCase = true))
            }
            assertTrue(shown, shown.contains("있어요"))
        }
        assertEquals("보통 1분 안에 끝나요", MenuStageLabel.USUAL_DURATION)
    }

    // ---------------------------------------------------------------------------------------------
    // 대신 고른 메뉴 표시·제목 옆 칩·큰 버튼
    // ---------------------------------------------------------------------------------------------

    @Test
    fun catalog_mark_texts() {
        assertEquals("레시피에서 확인", CatalogMenuMark.PILL_LABEL)
        assertEquals("대신 고른 메뉴, 분량과 만드는 법은 레시피에서 확인", CatalogMenuMark.PILL_DESCRIPTION)
        assertEquals("분량과 만드는 법은 아래 레시피에서 확인해 주세요.", CatalogMenuMark.EXPANDED_NOTE)
    }

    private fun status(
        mode: String = "live",
        key: Boolean = true,
        limit: Int = 3,
        remaining: Int = 2,
    ) = AiMenuStatus(
        aiMenuMode = mode, pipelineMode = "single", openaiModel = "m", fallbackModels = emptyList(),
        apiKeyConfigured = key, dailyLimit = limit, usedToday = limit - remaining, remainingToday = remaining,
    )

    @Test
    fun header_chip_hides_ready_and_renames_missing_key() {
        // `AI 준비됨`은 보이지 않는다
        assertNull(MenuHeaderChip.of(status(limit = 0, remaining = 0)))
        // `API 키 미설정` → `준비 중`
        assertEquals(MenuHeaderChip.Chip("준비 중", MenuHeaderChip.Tone.NEUTRAL), MenuHeaderChip.of(status(key = false)))
        // 시험용 서버일 때만 `테스트 모드`(열쇠가 없어도 이쪽이 먼저)
        assertEquals("테스트 모드", MenuHeaderChip.of(status(mode = "STUB", key = false))!!.text)
        assertEquals("오늘 2/3회", MenuHeaderChip.of(status())!!.text)
        assertEquals("오늘 추천 완료", MenuHeaderChip.of(status(remaining = 0))!!.text)
        listOf(status(), status(key = false), status(mode = "stub"), status(remaining = 0), status(limit = 0)).forEach {
            val text = MenuHeaderChip.of(it)?.text.orEmpty()
            assertFalse(text, text.contains("API") || text.contains("AI 준비됨"))
        }
    }

    @Test
    fun main_button_says_other_menu_once_a_result_is_shown() {
        assertEquals("메뉴 추천받기", MenuMainButtonLabel.text(hasRecommendation = false, dailyLimit = 3, remainingToday = 2))
        assertEquals(
            "다른 메뉴 추천받기 (오늘 2회 남음)",
            MenuMainButtonLabel.text(hasRecommendation = true, dailyLimit = 3, remainingToday = 2),
        )
        assertEquals("다른 메뉴 추천받기", MenuMainButtonLabel.text(hasRecommendation = true, dailyLimit = 0, remainingToday = 0))
        assertEquals("다른 메뉴 추천받기", MenuMainButtonLabel.text(hasRecommendation = true, dailyLimit = null, remainingToday = null))
        // 조건 창 버튼은 그대로
        assertEquals("이 조건으로 추천받기 (오늘 2회 남음)", MenuGenerateGate.applyButtonLabel(3, 2))
        assertEquals("이 조건으로 추천받기", MenuGenerateGate.applyButtonLabel(null, null))
    }

    // ---------------------------------------------------------------------------------------------
    // 이번만 뺄 재료: 창 안 안내
    // ---------------------------------------------------------------------------------------------

    @Test
    fun exclude_inline_error_tells_duplicate_from_full() {
        assertEquals("이미 넣은 재료예요", ExcludeOnceInlineError.of(1))
        assertEquals("이미 넣은 재료예요", ExcludeOnceInlineError.of(ExcludeOnceIngredients.MAX_ENTRIES - 1))
        assertEquals("20개까지 넣을 수 있어요", ExcludeOnceInlineError.of(ExcludeOnceIngredients.MAX_ENTRIES))
    }

    // ---------------------------------------------------------------------------------------------
    // 부족한 재료 체크 상태
    // ---------------------------------------------------------------------------------------------

    @Test
    fun missing_selection_defaults_to_all_checked_and_tracks_unchecked_names() {
        val all = listOf("대파", "두부", "고추장")
        var unchecked = emptyList<String>()
        assertEquals(all, MissingSelection.selected(all, unchecked) { it })
        unchecked = MissingSelection.set(unchecked, "두부", checked = false)
        unchecked = MissingSelection.set(unchecked, "두부", checked = false)
        assertEquals(listOf("두부"), unchecked)
        assertFalse(MissingSelection.isChecked(unchecked, "두부"))
        assertTrue(MissingSelection.isChecked(unchecked, "대파"))
        assertEquals(listOf("대파", "고추장"), MissingSelection.selected(all, unchecked) { it })
        unchecked = MissingSelection.set(unchecked, "두부", checked = true)
        assertEquals(emptyList<String>(), unchecked)
        // 장보기에 담은 재료는 체크가 풀린다(다시 눌러도 두 번 담기지 않게)
        unchecked = MissingSelection.uncheckAll(listOf("대파"), listOf("대파", "두부"))
        assertEquals(listOf("대파", "두부"), unchecked)
        assertEquals(listOf("고추장"), MissingSelection.selected(all, unchecked) { it })
    }

    // ---------------------------------------------------------------------------------------------
    // 평가 뒤 알림
    // ---------------------------------------------------------------------------------------------

    private fun decide(
        disabled: Boolean = false,
        generating: Boolean = false,
        limitReached: Boolean = false,
        provider: Boolean = true,
        items: Int = 3,
    ) = RegenerateFromSnackbar.decide(disabled, generating, limitReached, provider, items, dailyLimit = 3)

    @Test
    fun regenerate_action_follows_the_main_button_gate() {
        assertEquals(RegenerateFromSnackbar.Decision.Generate, decide())
        assertEquals(RegenerateFromSnackbar.Decision.Ignore, decide(generating = true))
        assertEquals(
            RegenerateFromSnackbar.Decision.Blocked("오늘의 AI 메뉴 추천은 하루 3회까지 이용할 수 있어요. 내일 0시에 초기화돼요."),
            decide(limitReached = true),
        )
        assertEquals(RegenerateFromSnackbar.Decision.Blocked(RegenerateFromSnackbar.NO_PROVIDER_MESSAGE), decide(provider = false))
        assertEquals(RegenerateFromSnackbar.Decision.Blocked(MenuGenerateGate.EMPTY_FRIDGE_TITLE), decide(items = 0))
        assertEquals(RegenerateFromSnackbar.Decision.Blocked(RegenerateFromSnackbar.PAUSED_MESSAGE), decide(disabled = true))
        // 시작하는 경우는 큰 버튼이 켜져 있을 때와 같다
        for (disabled in listOf(false, true)) for (gen in listOf(false, true)) for (limit in listOf(false, true)) {
            for (provider in listOf(false, true)) for (items in listOf(0, 2)) {
                val can = MenuGenerateGate.canGenerate(disabled, gen, limit, provider, items)
                val decision = decide(disabled, gen, limit, provider, items)
                assertEquals(can, decision == RegenerateFromSnackbar.Decision.Generate)
            }
        }
    }

    @Test
    fun follow_up_prompts() {
        val ref = CookedMenuRef(7, 1)
        val dislike = MenuFollowUpPrompt.afterDislike(3)
        assertEquals("다음 추천부터 덜 보여 드릴게요", dislike.message)
        assertEquals("다시 추천받기", dislike.actionLabel)
        assertEquals(MenuFollowUpAction.Regenerate, dislike.action)

        val cooked = MenuFollowUpPrompt.afterCooked(4, ref)
        assertEquals("요리 기록을 남겼어요. 맛은 어땠나요?", cooked.message)
        assertEquals("좋아요", cooked.actionLabel)
        assertEquals(MenuFollowUpAction.Like(ref), cooked.action)
        assertEquals("재료 3개를 정리했어요. 맛은 어땠나요?", MenuFollowUpPrompt.cookedUsageMessage("재료 3개를 정리했어요"))

        // 평가할 수 있고 아직 좋아요가 아닌 메뉴에만 묻는다
        assertTrue(MenuFollowUpPrompt.shouldAskTaste(ref, null))
        assertTrue(MenuFollowUpPrompt.shouldAskTaste(ref, MenuRating.DISLIKE))
        assertFalse(MenuFollowUpPrompt.shouldAskTaste(ref, MenuRating.LIKE))
        assertFalse(MenuFollowUpPrompt.shouldAskTaste(null, null))
        assertFalse(MenuFollowUpPrompt.shouldAskTaste(CookedMenuRef(7, -1), null))
    }

    // ---------------------------------------------------------------------------------------------
    // 등록·장보기
    // ---------------------------------------------------------------------------------------------

    @Test
    fun expiry_chips_and_add_lot_label() {
        assertEquals(listOf(3L to "3일 뒤", 7L to "1주 뒤", 30L to "1개월 뒤"), ExpiryQuickChips.OPTIONS)
        assertEquals(ExpiryQuickChips.OPTIONS, MoveQuickExpiry.OPTIONS)
        assertEquals("유통기한이 다른 묶음 추가", AddLotEntryPolicy.LABEL)
    }

    @Test
    fun shopping_move_bar_pins_only_with_purchased_rows_on_tall_screens() {
        assertEquals("구매한 2개 냉장고에 넣기", ShoppingMoveBar.label(2))
        assertTrue(ShoppingMoveBar.shouldPin(screenHeightDp = 740, purchasedCount = 2))
        assertTrue(ShoppingMoveBar.shouldPin(screenHeightDp = 480, purchasedCount = 1))
        assertFalse(ShoppingMoveBar.shouldPin(screenHeightDp = 479, purchasedCount = 2))
        assertFalse(ShoppingMoveBar.shouldPin(screenHeightDp = 740, purchasedCount = 0))
        assertFalse(ShoppingMoveBar.shouldPin(screenHeightDp = 740, purchasedCount = 2, keyboardVisible = true))
    }

    @Test
    fun shopping_stacked_row_rules() {
        assertEquals(1, ShoppingStackedRow.nameMaxLines(stacked = false))
        assertEquals(2, ShoppingStackedRow.nameMaxLines(stacked = true))
        assertTrue(ShoppingStackedRow.memoOnOwnLine(stacked = true, memo = "된장찌개용 · 200g"))
        assertFalse(ShoppingStackedRow.memoOnOwnLine(stacked = false, memo = "된장찌개용 · 200g"))
        assertFalse(ShoppingStackedRow.memoOnOwnLine(stacked = true, memo = " "))
        assertFalse(ShoppingStackedRow.memoOnOwnLine(stacked = true, memo = null))
    }

    // ---------------------------------------------------------------------------------------------
    // 말씨
    // ---------------------------------------------------------------------------------------------

    @Test
    fun tone_check_detects_formal_endings() {
        assertTrue(UserMessageTone.isFormal("메모를 삭제했습니다."))
        assertTrue(UserMessageTone.isFormal("자동 이동됩니다"))
        assertTrue(UserMessageTone.isFormal("점검 중입니다 (오전 3시까지)"))
        assertFalse(UserMessageTone.isFormal("메모를 삭제했어요."))
        assertTrue(UserMessageTone.hasJargon("내일 0시(KST)에 초기화돼요."))
        assertTrue(UserMessageTone.hasJargon("WebP 자동 압축"))
        assertFalse(UserMessageTone.hasJargon("내일 0시에 초기화돼요."))
    }

    @Test
    fun user_messages_use_the_soft_tone_without_jargon() {
        val samples = UserMessageTone.SAMPLES
        assertTrue("모은 글이 너무 적음: ${samples.size}", samples.size >= 50)
        samples.forEach { text ->
            assertTrue(text, text.isNotBlank())
            assertFalse("딱딱한 말씨: $text", UserMessageTone.isFormal(text))
            assertFalse("필요 없는 말: $text", UserMessageTone.hasJargon(text))
        }
    }

    @Test
    fun ai_engine_setting_texts() {
        assertEquals("AI 추천 방식", AiEngineSetting.ROW_TITLE)
        assertFalse(UserMessageTone.isFormal(AiEngineSetting.SHEET_HINT))
    }
}
