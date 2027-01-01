package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.fridge.manager.core.diagnostics.DiagnosticErrorKind
import com.fridge.manager.core.diagnostics.DiagnosticEvent
import com.fridge.manager.domain.menu.AiProviderPreference
import com.fridge.manager.domain.menu.AiUsageLogic
import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.AiQuotaBucket
import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.FreeQuotaExhaustedNotice
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.MenuRecommendation
import com.fridge.manager.domain.model.MissingIngredient
import com.fridge.manager.core.datastore.NotificationSettings
import com.fridge.manager.domain.model.RecommendedMenu
import com.fridge.manager.domain.model.ShoppingItem
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.components.DiagnosticErrorBannerCard
import com.fridge.manager.ui.main.AddItemDraftState
import com.fridge.manager.ui.main.AddLotEntryPolicy
import com.fridge.manager.ui.main.AiEngineSetting
import com.fridge.manager.ui.main.CatalogMenuMark
import com.fridge.manager.ui.main.CookedMenuUsage
import com.fridge.manager.ui.main.ExcludeOnceIngredients
import com.fridge.manager.ui.main.ExcludeOnceInlineError
import com.fridge.manager.ui.main.LargeFontRowLayout
import com.fridge.manager.ui.main.MenuCatalogFallback
import com.fridge.manager.ui.main.MenuMainButtonLabel
import com.fridge.manager.ui.main.MenuStageLabel
import com.fridge.manager.ui.main.ShoppingMoveBar
import com.fridge.manager.ui.main.ShoppingQuickAddPlaceholder
import com.fridge.manager.ui.theme.FridgeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phase 269: 대신 고른 메뉴 표시, 진행 카드의 쉬운 단계 글, 설정의 `AI 추천 방식`, 조건 창 안 안내, 등록 화면 순서,
 * 장보기 아래 고정 버튼·큰 글씨 행, 메뉴 카드 상태 복원을 글꼴 1.0·2.0 에서 실제로 그려 확인한다.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase269ScreensTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL
    }

    @get:Rule
    val rule = createComposeRule()

    private val stacked get() = LargeFontRowLayout.useStackedRow(fontScale)
    private val isCheckbox = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)

    private fun count(text: String, substring: Boolean = false) =
        rule.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().size

    @Composable
    private fun Scaled(content: @Composable () -> Unit) {
        val base = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = fontScale)) {
            FridgeTheme(content)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 1. 대신 고른 메뉴 표시
    // ---------------------------------------------------------------------------------------------

    private val recipeUrl = "https://www.10000recipe.com/recipe/list.html?q=%EB%91%90%EB%B6%80"

    private fun menu(
        title: String = "두부김치",
        summary: String = "매콤한 두부김치",
        recipeSource: String = "웹 레시피",
        missing: List<String> = emptyList(),
        dishType: String? = null,
    ) = RecommendedMenu(
        title = title,
        summary = summary,
        cookMinutes = 15,
        difficulty = "보통",
        recipeUrl = recipeUrl,
        recipeSource = recipeSource,
        usedExpiringItems = emptyList(),
        availableIngredients = listOf(
            AvailableIngredient("두부", "1모", matchedItemId = 1, fridgeQuantity = 1.0, fridgeUnit = "모", daysUntilExpiry = 2),
        ),
        missingIngredients = missing.map { MissingIngredient(name = it, requiredAmount = "1개", category = "ETC") },
        dishType = dishType,
    )

    private val catalogMenu = menu(
        summary = "냉장고에 있는 재료(두부, 김치)로 만들 수 있는 요리예요. 만드는 법은 레시피 링크에서 확인해 주세요.",
        recipeSource = MenuCatalogFallback.RECIPE_SOURCE,
        dishType = "국물",
    )

    @Composable
    private fun MenuCard(menu: RecommendedMenu, expanded: Boolean, fridgeOnly: Boolean = false) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            RecommendedMenuCard(
                recommendationId = 7,
                serverMenuIndex = 0,
                menu = menu,
                fridgeOnly = fridgeOnly,
                requestMaxCookMinutes = null,
                expanded = expanded,
                onToggleExpanded = {},
                onOpenUrl = {},
                onPlayVideo = { _, _ -> },
                onAddMissingToShopping = { _, _, _, _ -> },
                isAddingMissing = false,
                activeItems = emptyList(),
                onApplyCookedUsage = { _, _ -> true },
                isApplyingCookedUsage = false,
                onRecordCookedOnly = { true },
            )
        }
    }

    @Test
    fun catalogMenuCard_foldedShowsPillBesideTitle() {
        assertTrue(MenuCatalogFallback.isFallback(catalogMenu))
        rule.setScaledContent(fontScale) { MenuCard(catalogMenu, expanded = false) }

        val pill = rule.onNodeWithText(CatalogMenuMark.PILL_LABEL, useUnmergedTree = true).assertIsDisplayed()
        pill.assertTextFits()
        val bounds = pill.getUnclippedBoundsInRoot()
        assertTrue("화면 안: $bounds", bounds.left >= 0.dp && bounds.right <= 360.5.dp)
        rule.onNodeWithContentDescription(CatalogMenuMark.PILL_DESCRIPTION, useUnmergedTree = true).assertExists()
        // 제목은 알약에 눌리지 않고 다 보인다(알약은 제목 아래 줄)
        val title = rule.onNodeWithText("두부김치", useUnmergedTree = true).assertIsDisplayed()
        title.assertTextFits()
        assertTrue(bounds.top >= title.getUnclippedBoundsInRoot().bottom)
        // 접힌 카드에는 펼친 카드의 안내가 없다
        assertEquals(0, count(CatalogMenuMark.EXPANDED_NOTE))
    }

    @Test
    fun catalogMenuCard_expandedTellsWhereAmountsAre() {
        rule.setScaledContent(fontScale) { MenuCard(catalogMenu, expanded = true) }
        val summaryBottom = rule.onNodeWithText(catalogMenu.summary, useUnmergedTree = true).getUnclippedBoundsInRoot().bottom
        val note = rule.onNodeWithText(CatalogMenuMark.EXPANDED_NOTE, useUnmergedTree = true)
        assertTrue(note.getUnclippedBoundsInRoot().top >= summaryBottom)
        val recipeTop = rule.onNodeWithText("만개의레시피에서 레시피 찾기", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        assertTrue("안내가 레시피 버튼 위", note.getUnclippedBoundsInRoot().bottom <= recipeTop)
        note.performScrollTo().assertIsDisplayed().assertTextFits()
        assertEquals(1, count(CatalogMenuMark.PILL_LABEL))
    }

    @Test
    fun normalMenuCard_hasNoCatalogMark() {
        // 모델이 만든 메뉴에 검색 링크만 붙은 것은 대신 고른 메뉴가 아니다
        val normal = menu(recipeSource = MenuCatalogFallback.RECIPE_SOURCE)
        assertEquals(false, MenuCatalogFallback.isFallback(normal))
        rule.setScaledContent(fontScale) { MenuCard(normal, expanded = true) }
        rule.onNodeWithText("두부김치", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, count(CatalogMenuMark.PILL_LABEL))
        assertEquals(0, count(CatalogMenuMark.EXPANDED_NOTE))
        assertEquals(0, rule.onAllNodes(hasContentDescription(CatalogMenuMark.PILL_DESCRIPTION), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun fallbackNoticeBanner_fitsAtLargeFont() {
        val notice = "조건에 맞는 메뉴를 다 찾지 못해, 냉장고 재료로 만들 수 있는 요리를 대신 골랐어요. 분량은 레시피에서 확인해 주세요."
        rule.setScaledContent(fontScale) { Column { FallbackNoticeBanner(notice = notice) } }
        val node = rule.onNodeWithText(notice, useUnmergedTree = true).assertIsDisplayed()
        node.assertTextFits()
        val b = node.getUnclippedBoundsInRoot()
        assertTrue("화면 안: $b", b.left >= 0.dp && b.right <= 360.5.dp)
    }

    // ---------------------------------------------------------------------------------------------
    // 2. 진행 카드
    // ---------------------------------------------------------------------------------------------

    @Test
    fun progressCard_showsPlainStageAndUsualDuration() {
        var stage by mutableStateOf<String?>("AI 메뉴 생성 중 (gpt-5.6-luna)...")
        rule.mainClock.autoAdvance = false
        rule.setScaledContent(fontScale) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                MenuGeneratingProgressCard(stage = stage, startedAtMs = null, fridgeOnly = true, selectedCount = 2)
            }
        }
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithText(MenuStageLabel.PICKING, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        rule.onNodeWithText(MenuStageLabel.USUAL_DURATION, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        // 서버 글(모델 이름)은 보이지 않는다
        assertEquals(0, count("gpt", substring = true))
        assertEquals(0, count("AI 메뉴 생성 중", substring = true))
        // 큰 빈 상자를 없애 카드가 한 화면에 다 들어온다
        val cardBottom = rule.onNodeWithText("선택 주재료 2개 · 냉장고 재료 전용", useUnmergedTree = true)
            .assertIsDisplayed().getUnclippedBoundsInRoot().bottom
        assertTrue("카드가 너무 김: $cardBottom", cardBottom < 560.dp)

        stage = "네트워크 재연결 중... (2/3)"
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithText("${MenuStageLabel.RECONNECTING} (2/3)", useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        stage = "딥리서치 에이전트 실행 중..."
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithText(MenuStageLabel.RESEARCHING, useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, count("딥리서치", substring = true))
    }

    // ---------------------------------------------------------------------------------------------
    // 4. 설정의 `AI 추천 방식`, 제목 옆 칩
    // ---------------------------------------------------------------------------------------------

    @Test
    fun settings_aiEngineRowOpensSelectorSheet() {
        var preference by mutableStateOf(AiProviderPreference.AUTO)
        rule.setScaledContent(fontScale) {
            FamilyAndSettingsScreen(
                nickname = "엄마",
                householdName = "행복한 우리집",
                householdRole = "OWNER",
                memberCount = 3,
                inviteCode = null,
                activities = emptyList(),
                categories = emptyList(),
                flatLocations = emptyList(),
                activeItems = emptyList(),
                diagnosticLogs = emptyList(),
                notificationSettings = NotificationSettings(enabled = true, alertDays = 3, hour = 9, minute = 0),
                onGenerateInvite = {},
                onUpdateNotificationSettings = {},
                onUpdateProfile = { _, _, _ -> },
                onCreateCategory = { _, _, _ -> },
                onUpdateCategory = { _, _, _, _ -> },
                onSwapCategoryOrder = { _, _ -> },
                onDeleteCategory = { _, _ -> },
                onCreateLocation = { _, _, _, _ -> },
                onUpdateLocation = { _, _, _, _, _, _ -> },
                onSwapLocationOrder = { _, _ -> },
                onDeleteLocation = { _, _, _, _ -> },
                onClearDiagnosticLogs = {},
                onCopiedMessage = {},
                onLogout = {},
                aiProviderPreference = preference,
                onAiProviderPreferenceChange = { preference = it },
            )
        }
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(AiEngineSetting.ROW_TITLE))
        rule.onNodeWithText(AiEngineSetting.ROW_TITLE, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        // 줄 끝에 지금 고른 방식이 보인다
        rule.onNode(hasText(AiEngineSetting.ROW_TITLE) and hasText(AiProviderPreference.AUTO.label)).assertIsDisplayed()
        rule.onNode(hasText(AiEngineSetting.ROW_TITLE) and hasClickAction()).assertHeightIsAtLeast(48.dp).performClick()

        // 시트: 설명과 네 가지 방식(조건 창에 있던 것과 같은 선택)
        rule.onNodeWithText(AiEngineSetting.SHEET_HINT, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        fun chip(pref: AiProviderPreference) =
            rule.onNode(hasText(pref.label) and hasClickAction() and !hasText(AiEngineSetting.ROW_TITLE))
        AiProviderPreference.entries.forEach { pref -> chip(pref).performScrollTo().assertIsDisplayed() }
        rule.onNodeWithText(AiProviderPreference.AUTO.description, useUnmergedTree = true).performScrollTo().assertTextFits()
        chip(AiProviderPreference.GEMINI_FREE).performClick()
        assertEquals(AiProviderPreference.GEMINI_FREE, preference)
        rule.onNodeWithText(AiProviderPreference.GEMINI_FREE.description, useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        rule.onNode(hasText(AiEngineSetting.CLOSE_LABEL) and hasClickAction()).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(0, count(AiEngineSetting.SHEET_HINT))
        // 줄의 값이 바뀌어 있다
        rule.onNode(hasText(AiEngineSetting.ROW_TITLE) and hasText(AiProviderPreference.GEMINI_FREE.label)).assertIsDisplayed()
    }

    private val tofu = item(1, "두부")

    private fun status(mode: String = "live", key: Boolean = true, limit: Int = 3, remaining: Int = 2) = AiMenuStatus(
        aiMenuMode = mode, pipelineMode = "single", openaiModel = "m", fallbackModels = emptyList(),
        apiKeyConfigured = key, dailyLimit = limit, usedToday = limit - remaining, remainingToday = remaining,
    )

    @Composable
    private fun TodayMenu(
        status: AiMenuStatus? = status(),
        recommendations: List<MenuRecommendation> = emptyList(),
        onGenerate: () -> Unit = {},
        regenerateRequest: Long = 0L,
        onMessage: (String) -> Unit = {},
        activeItems: List<FoodItem> = listOf(tofu),
    ) {
        TodayMenuScreen(
            household = HouseholdInfo(id = 1, name = "우리집", role = "OWNER"),
            activeItemCount = activeItems.size,
            recommendations = recommendations,
            isGenerating = false,
            aiMenuStatus = status,
            activeItems = activeItems,
            onGenerate = { _, _, _, _, _, _, _, _ -> onGenerate() },
            onAddMissingToShopping = { _, _, _, _ -> },
            onCopiedMessage = onMessage,
            regenerateRequest = regenerateRequest,
        )
    }

    @Test
    fun todayMenu_headerChipHidesReadyAndApiKeyWords() {
        var status by mutableStateOf(status(limit = 0, remaining = 0))
        rule.setScaledContent(fontScale) { TodayMenu(status = status) }
        rule.onNodeWithText("오늘 메뉴", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, count("AI 준비됨"))

        status = status(key = false)
        rule.waitForIdle()
        assertEquals(0, count("API", substring = true))
        rule.onNodeWithText("준비 중", useUnmergedTree = true).assertIsDisplayed().assertTextFits()

        status = status(mode = "stub")
        rule.waitForIdle()
        rule.onNodeWithText("테스트 모드", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, count("준비 중"))
    }

    // ---------------------------------------------------------------------------------------------
    // 5. 이번만 뺄 재료: 넣지 못한 까닭을 창 안에 보인다
    // ---------------------------------------------------------------------------------------------

    @Test
    fun conditionSheet_excludeErrorIsShownInsideTheSheet() {
        val messages = mutableListOf<String>()
        rule.setScaledContent(fontScale) { TodayMenu(onMessage = { messages += it }) }
        rule.onNode(hasText("조건 변경") and hasClickAction()).performClick()
        rule.onNodeWithText("추천 조건 설정", useUnmergedTree = true).assertIsDisplayed()

        val field = rule.onNode(hasSetTextAction() and hasContentDescription(ExcludeOnceIngredients.TITLE))
        val add = rule.onNode(hasText(ExcludeOnceIngredients.ADD_LABEL) and hasClickAction())
        field.performScrollTo().performTextInput("두부")
        add.performScrollTo().performClick()
        rule.onNodeWithText(ExcludeOnceIngredients.HELPER, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        assertEquals(0, count(ExcludeOnceInlineError.DUPLICATE))

        // 같은 이름을 다시 넣으면 스낵바(창 뒤에 가려짐)가 아니라 도움말 줄에 알려 준다
        field.performScrollTo().performTextInput("두부")
        add.performScrollTo().performClick()
        rule.onNodeWithText(ExcludeOnceInlineError.DUPLICATE, useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed().assertTextFits()
        assertEquals(0, count(ExcludeOnceIngredients.HELPER))
        assertEquals(emptyList<String>(), messages)

        // 입력을 고치면 안내가 지워지고, 새 이름은 들어간다
        field.performScrollTo().performTextInput("와 버섯")
        assertEquals(0, count(ExcludeOnceInlineError.DUPLICATE))
        add.performScrollTo().performClick()
        assertEquals(0, count(ExcludeOnceInlineError.DUPLICATE))
        rule.onNodeWithText(ExcludeOnceIngredients.HELPER, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        assertEquals(emptyList<String>(), messages)
    }

    // ---------------------------------------------------------------------------------------------
    // 3·11. `다시 추천받기`, 큰 버튼 글
    // ---------------------------------------------------------------------------------------------

    private fun recommendation(id: Long, menus: List<RecommendedMenu>) = MenuRecommendation(
        id = id, householdId = 1, modelName = "m", menus = menus, createdAt = "2026-12-30T03:00:00Z",
    )

    @Test
    fun todayMenu_mainButtonSaysOtherMenuWhenResultIsShown() {
        var recs by mutableStateOf(emptyList<MenuRecommendation>())
        rule.setScaledContent(fontScale) { TodayMenu(recommendations = recs) }
        rule.onNode(hasText(MenuMainButtonLabel.FIRST) and hasClickAction()).assertIsDisplayed()

        recs = listOf(recommendation(5, listOf(menu())))
        rule.waitForIdle()
        val label = MenuMainButtonLabel.text(hasRecommendation = true, dailyLimit = 3, remainingToday = 2)
        assertEquals("다른 메뉴 추천받기 (오늘 2회 남음)", label)
        rule.onNode(hasText(label) and hasClickAction()).assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithText(label, useUnmergedTree = true).assertTextFits()
        assertEquals(0, count(MenuMainButtonLabel.FIRST))
    }

    @Test
    fun todayMenu_regenerateRequestStartsGenerateOnceOrExplainsWhyNot() {
        var request by mutableStateOf(0L)
        var status by mutableStateOf(status())
        var generated = 0
        val messages = mutableListOf<String>()
        rule.setScaledContent(fontScale) {
            TodayMenu(status = status, onGenerate = { generated++ }, regenerateRequest = request, onMessage = { messages += it })
        }
        rule.waitForIdle()
        assertEquals(0, generated)

        request = 1L
        rule.waitForIdle()
        assertEquals(1, generated)
        assertEquals(emptyList<String>(), messages)

        // 오늘 횟수를 다 썼으면 시작하지 않고 까닭을 알린다
        status = status(remaining = 0)
        rule.waitForIdle()
        request = 2L
        rule.waitForIdle()
        assertEquals(1, generated)
        assertEquals(listOf("오늘의 AI 메뉴 추천은 하루 3회까지 이용할 수 있어요. 내일 0시에 초기화돼요."), messages)
    }

    // ---------------------------------------------------------------------------------------------
    // 10. 메뉴 카드 상태 복원
    // ---------------------------------------------------------------------------------------------

    @Test
    fun menuCard_uncheckedMissingIngredientsSurviveRecreation() {
        val restoration = StateRestorationTester(rule)
        val withMissing = menu(missing = listOf("대파", "고추장"))
        restoration.setContent { Scaled { MenuCard(withMissing, expanded = true) } }

        rule.onNode(hasText("부족 재료 2개 장보기에 추가") and hasClickAction()).performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("대파 장보기 선택").performScrollTo().performClick()
        rule.onNode(hasText("부족 재료 1개 장보기에 추가") and hasClickAction()).assertExists()

        restoration.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        rule.onNode(hasText("부족 재료 1개 장보기에 추가") and hasClickAction()).performScrollTo().assertIsDisplayed()
        assertEquals(0, count("부족 재료 2개 장보기에 추가"))
        // 다시 체크하면 돌아온다
        rule.onNodeWithContentDescription("대파 장보기 선택").performScrollTo().performClick()
        rule.onNode(hasText("부족 재료 2개 장보기에 추가") and hasClickAction()).assertExists()
    }

    @Test
    fun todayMenu_expandedMenuSurvivesRecreation() {
        val restoration = StateRestorationTester(rule)
        val recs = listOf(recommendation(5, listOf(menu("두부김치"), menu("김치찌개"))))
        restoration.setContent { Scaled { TodayMenu(recommendations = recs) } }
        val list = rule.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasText("두부김치"))
        // 처음에는 첫 메뉴가 펼쳐져 있다
        assertEquals(1, count(CookedMenuUsage.BUTTON_LABEL))

        // 첫 메뉴를 접는다(펼친 메뉴 없음)
        rule.onNodeWithText("두부김치", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals(0, count(CookedMenuUsage.BUTTON_LABEL))

        restoration.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("두부김치"))
        rule.onNodeWithText("두부김치", useUnmergedTree = true).assertIsDisplayed()
        // 다시 만들어도 접힌 그대로다(저장하지 않으면 첫 메뉴가 다시 펼쳐진다)
        assertEquals(0, count(CookedMenuUsage.BUTTON_LABEL))
    }

    // ---------------------------------------------------------------------------------------------
    // 6·7. 등록 화면: 품목명이 맨 위, 쉬운 말
    // ---------------------------------------------------------------------------------------------

    private val fridge = loc(1, null, "주방 냉장고")
    private val cold = loc(2, 1, "냉장실")

    @Test
    fun addItem_nameFieldIsFirstAndJargonIsGone() {
        rule.setScaledContent(fontScale) {
            AddItemScreen(
                householdName = "우리집",
                draft = AddItemDraftState(),
                categories = emptyList(),
                flatLocations = listOf(fridge, cold),
                onSubmit = { _, _ -> },
                onGoToInventory = {},
            )
        }
        // 내리지 않아도 품목명 칸이 보인다(큰 글씨 포함)
        val name = rule.onNodeWithText("품목명 *", useUnmergedTree = true).assertIsDisplayed()
        name.assertTextFits()
        val nameBounds = name.getUnclippedBoundsInRoot()
        assertTrue("품목명이 화면 위쪽: $nameBounds", nameBounds.top < 260.dp)
        // AI 등록·사진 구역은 그 아래
        val photoTop = rule.onNodeWithText("사진으로 등록 (선택)", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        assertTrue("사진 구역이 품목명 아래: $photoTop / $nameBounds", photoTop > nameBounds.bottom)

        // 쓰는 사람에게 필요 없는 말은 없다
        assertEquals(0, count("WebP", substring = true))
        assertEquals(0, count("1280px", substring = true))
        rule.onNodeWithText("식재료 사진을 찍어 함께 저장해요.", useUnmergedTree = true).performScrollTo().assertIsDisplayed().assertTextFits()

        // 유통기한 빠른 칩·묶음 추가 버튼의 새 글
        assertEquals(0, count("+3일"))
        listOf("3일 뒤", "1주 뒤", "1개월 뒤").forEach { label ->
            rule.onNodeWithText(label, useUnmergedTree = true).performScrollTo().assertIsDisplayed().assertTextFits()
        }
        assertEquals("유통기한이 다른 묶음 추가", AddLotEntryPolicy.LABEL)
        rule.onNodeWithText(AddLotEntryPolicy.LABEL, useUnmergedTree = true).performScrollTo().assertIsDisplayed().assertTextFits()
        assertEquals(0, count("유통기한 다른 병 추가"))
    }

    // ---------------------------------------------------------------------------------------------
    // 8·9. 장보기: 아래 고정 버튼, 큰 글씨 행
    // ---------------------------------------------------------------------------------------------

    private var moved = 0

    @Composable
    private fun Shopping(items: List<ShoppingItem>, locations: List<StorageLocationNode> = listOf(fridge, cold)) {
        ShoppingListScreen(
            householdName = "우리집",
            items = items,
            categories = emptyList(),
            flatLocations = locations,
            onRefresh = {},
            onTogglePurchased = {},
            onCreateItem = { _, _, _, _, _, _ -> },
            onUpdateItem = { _, _, _ -> },
            onDeleteItem = {},
            onClearPurchased = {},
            onMoveToInventory = { _, _ -> moved++ },
        )
    }

    @Test
    fun shopping_moveButtonIsPinnedAtBottomWhenPurchasedRowsExist() {
        val items = (1L..30L).map { shopping(it, "품목$it") } +
            listOf(shopping(31, "산우유", purchased = true), shopping(32, "산두부", purchased = true))
        rule.setScaledContent(fontScale) { Shopping(items) }

        // 내리지 않아도 보인다(구매 완료 줄은 30개 아래라 화면 밖)
        val label = ShoppingMoveBar.label(2)
        assertEquals("구매한 2개 냉장고에 넣기", label)
        val button = rule.onNode(hasText(label) and hasClickAction()).assertIsDisplayed().assertIsEnabled()
        button.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(300.dp)
        rule.onNodeWithText(label, useUnmergedTree = true).assertTextFits()
        val barTop = button.getUnclippedBoundsInRoot().top
        assertTrue("화면 아래쪽: $barTop", barTop > 500.dp && button.getUnclippedBoundsInRoot().bottom <= 740.5.dp)
        rule.onNode(hasText("산우유") and isCheckbox).assertDoesNotExist()

        // 위의 바로 추가 칸은 그대로 고정돼 있다
        val quickAdd = rule.onNodeWithText(ShoppingQuickAddPlaceholder.text("우리집", fontScale), useUnmergedTree = true)
            .assertIsDisplayed()
        assertTrue(quickAdd.getUnclippedBoundsInRoot().bottom < barTop)

        // 목록 끝까지 내려도 마지막 행은 버튼에 가려지지 않고, 목록 안의 작은 버튼도 그대로 있다
        val list = rule.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasText("산두부") and isCheckbox)
        val lastRow = rule.onNode(hasText("산두부") and isCheckbox).assertIsDisplayed()
        assertTrue(lastRow.getUnclippedBoundsInRoot().bottom <= barTop + 0.5.dp)
        list.performScrollToNode(hasText("냉장고에 넣기") and hasClickAction())
        rule.onNode(hasText("냉장고에 넣기") and hasClickAction()).assertIsDisplayed()
        quickAdd.assertIsDisplayed()
        button.assertIsDisplayed()

        // 누르면 옮기기 창이 열린다(목록 안 버튼과 같은 동작)
        button.performClick()
        rule.waitForIdle()
        assertTrue("옮기기 창에 구매한 품목이 보임", count("산우유", substring = true) >= 2)
    }

    @Test
    fun shopping_noPinnedBarWithoutPurchasedRows() {
        rule.setScaledContent(fontScale) { Shopping((1L..5L).map { shopping(it, "품목$it") }) }
        rule.onNode(hasText("품목1") and isCheckbox).assertIsDisplayed()
        assertEquals(0, count("냉장고에 넣기", substring = true))
    }

    @Test
    @Config(sdk = [34], application = Application::class, qualifiers = "w640dp-h360dp")
    fun shopping_shortScreenDoesNotPinTheBar() {
        val items = listOf(shopping(1, "대파"), shopping(2, "산우유", purchased = true))
        rule.setScaledContent(fontScale) { Shopping(items) }
        assertEquals(0, count(ShoppingMoveBar.label(1)))
        // 목록 안의 작은 버튼은 그대로 쓸 수 있다
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("냉장고에 넣기") and hasClickAction())
        rule.onNode(hasText("냉장고에 넣기") and hasClickAction()).assertIsDisplayed()
    }

    @Test
    fun shopping_largeFontRowShowsLongNameAndMemoOnItsOwnLine() {
        val longName = "국산유기농방울토마토한팩"
        assertEquals(12, longName.length)
        val memo = "된장찌개용 · 200g"
        rule.setScaledContent(fontScale) { Shopping(listOf(shopping(1, longName, memo = memo))) }

        val name = rule.onNodeWithText(longName, useUnmergedTree = true).assertIsDisplayed()
        val edit = rule.onNodeWithContentDescription("$longName 수정").assertIsDisplayed()
        val delete = rule.onNodeWithContentDescription("$longName 삭제").assertIsDisplayed()
        edit.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        delete.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        assertTrue(delete.getUnclippedBoundsInRoot().right <= 360.5.dp)
        if (stacked) {
            // 큰 글씨: 이름은 두 줄까지 말줄임 없이, 메모는 분류와 따로 한 줄, 수정·삭제는 위아래
            name.assertTextFits()
            val memoNode = rule.onNodeWithText(memo, useUnmergedTree = true).assertIsDisplayed()
            assertTrue(memoNode.getUnclippedBoundsInRoot().top >= name.getUnclippedBoundsInRoot().bottom)
            assertEquals(0, count("기타 · $memo"))
            assertTrue(delete.getUnclippedBoundsInRoot().top >= edit.getUnclippedBoundsInRoot().bottom)
        } else {
            // 기본 글씨: 지금까지처럼 한 줄(분류 · 메모), 수정·삭제는 나란히
            name.assertSingleLineFitsOrEllipsized()
            assertEquals(0, count(memo))
            assertEquals(1, count(memo, substring = true))
            assertEquals(edit.getUnclippedBoundsInRoot().top, delete.getUnclippedBoundsInRoot().top)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 12. 누름 영역·무료 사용량 카드
    // ---------------------------------------------------------------------------------------------

    @Test
    fun diagnosticBanner_closeButtonHasFullTouchTarget() {
        val event = DiagnosticEvent(
            id = 1, timestamp = "2026-12-30 12:00:00", method = "POST", path = "/menu",
            statusCode = 502, errorKind = DiagnosticErrorKind.HTTP_ERROR, summary = "메뉴 추천 중 문제가 생겼어요.",
        )
        rule.setScaledContent(fontScale) { Column { DiagnosticErrorBannerCard(event = event, onDismiss = {}) } }
        rule.onNodeWithContentDescription("닫기").assertIsDisplayed().assertTouchHeightIsEqualTo(48.dp).assertTouchWidthIsEqualTo(48.dp)
    }

    private fun bucket(key: String, label: String, remaining: Long) = AiQuotaBucket(
        bucket = key, label = label, modelName = "m", configured = true, tokenLimit = 1000, tokensUsed = 1000 - remaining,
        tokensRemaining = remaining, tokenUsagePercent = (1000 - remaining) / 10.0, requestLimit = null, requestsUsed = 0,
        requestsRemaining = null, searchLimit = 0, searchesUsed = 0, searchesRemaining = 0,
        status = if (remaining > 0) "AVAILABLE" else "EXHAUSTED", resetsAt = "2026-12-31T00:00:00Z",
    )

    @Test
    fun freeQuotaCard_fitsAndKeepsEngineSwitch() {
        val quotas = listOf(
            bucket(AiUsageLogic.BUCKET_OPENAI_BULK, "대량 작업 버킷", 0),
            bucket(AiUsageLogic.BUCKET_GEMINI_FREE, "Gemini 무료 API 버킷", 500),
        )
        val tried = mutableListOf<AiProviderPreference>()
        rule.setScaledContent(fontScale) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                FreeQuotaExhaustedCard(
                    notice = FreeQuotaExhaustedNotice(
                        message = null,
                        resetsAt = "2026-12-31T00:00:00Z",
                        exhaustedBuckets = listOf(AiUsageLogic.BUCKET_OPENAI_BULK),
                    ),
                    quotas = quotas,
                    currentPreference = AiProviderPreference.OPENAI_BULK,
                    actionsEnabled = true,
                    onTryWithPreference = { tried += it },
                    onOpenUsage = {},
                    onDismiss = {},
                )
            }
        }
        listOf(
            "무료 AI 사용량이 모두 소진되었어요",
            "오늘 추천 횟수는 차감되지 않았어요.",
            "유료 과금을 막기 위해 무료 한도를 넘는 AI 호출은 자동으로 차단돼요. 초기화 이후 다시 시도해 주세요.",
            "소진된 버킷: 대량 작업 버킷",
            "아직 남아 있는 다른 AI 엔진으로 시도해 볼 수 있어요",
            "무료 AI 사용량 자세히 보기",
        ).forEach { text ->
            val node = rule.onNodeWithText(text, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            node.assertTextFits()
            assertTrue(text, node.getUnclippedBoundsInRoot().right <= 360.5.dp)
        }
        // 엔진을 바꿔 다시 추천받는 버튼은 이 카드에 그대로 있다
        val alt = "${AiProviderPreference.GEMINI_FREE.label}로 다시 추천"
        rule.onNodeWithText(alt, useUnmergedTree = true).performScrollTo().assertTextFits()
        val altButton = rule.onNode(hasText(alt) and hasClickAction()).performScrollTo().assertIsDisplayed()
        assertTrue(altButton.getUnclippedBoundsInRoot().right <= 360.5.dp)
        altButton.performClick()
        assertEquals(listOf(AiProviderPreference.GEMINI_FREE), tried)
        rule.onNodeWithContentDescription("닫기").performScrollTo().assertTouchHeightIsEqualTo(48.dp)
    }

    // ---------------------------------------------------------------------------------------------
    // 13. 품목 상세: `폐기`·`다 먹었어요`는 아래 고정
    // ---------------------------------------------------------------------------------------------

    @Test
    fun itemDetail_actionBarIsPinnedBelowScrollingContent() {
        var consumed = 0
        val long = item(9, "우유").copy(memo = "메모 ".repeat(120), locationPath = "주방 냉장고 > 냉장실")
        rule.setScaledContent(fontScale) {
            FoodItemDetailSheetContent(
                item = long,
                categories = emptyList(),
                onDismiss = {},
                onEditClick = {},
                onAdjustQuantity = { _, _ -> },
                onMoveClick = {},
                onRecordRemaining = { _, _, _ -> },
                onConsumeItem = { consumed++ },
                onDiscardItem = {},
            )
        }
        // 내용이 화면보다 길어도 내리지 않고 누를 수 있다
        val eat = rule.onNode(hasText("다 먹었어요") and hasClickAction()).assertIsDisplayed().assertIsEnabled()
        val discard = rule.onNode(hasText("폐기") and hasClickAction()).assertIsDisplayed()
        eat.assertHeightIsAtLeast(48.dp)
        val barTop = eat.getUnclippedBoundsInRoot().top
        assertTrue("버튼이 화면 안: $barTop", eat.getUnclippedBoundsInRoot().bottom <= 740.5.dp)
        rule.assertTextsFit("다 먹었어요", "폐기")
        // 내용은 버튼 위에서만 움직인다
        val memo = rule.onNodeWithText(long.memo!!, useUnmergedTree = true).performScrollTo()
        assertEquals(barTop, eat.getUnclippedBoundsInRoot().top)
        assertEquals(discard.getUnclippedBoundsInRoot().top, barTop)
        assertTrue(memo.getUnclippedBoundsInRoot().bottom > 0.dp)
        eat.performClick()
        assertEquals(1, consumed)
    }

    // ---------------------------------------------------------------------------------------------
    // 가짜 데이터
    // ---------------------------------------------------------------------------------------------

    private fun loc(id: Long, parentId: Long?, name: String) = StorageLocationNode(
        id = id, householdId = 1, parentId = parentId, name = name, storageType = "FRIDGE",
        icon = null, sortOrder = id.toInt(), depth = if (parentId == null) 0 else 1, fullPath = name,
    )

    private fun item(id: Long, name: String) = FoodItem(
        id = id, householdId = 1, locationId = 2, locationPath = "", name = name, category = "ETC",
        quantity = 1.0, unit = "개", expiryDate = null, expiryType = "USE_BY", dDay = null,
        expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null,
    )

    private fun shopping(id: Long, name: String, purchased: Boolean = false, memo: String? = null) = ShoppingItem(
        id = id,
        householdId = 1,
        name = name,
        category = "ETC",
        quantity = 1.0,
        unit = "개",
        memo = memo,
        isPurchased = purchased,
        purchasedBy = if (purchased) 1 else null,
        purchasedByNickname = if (purchased) "엄마" else null,
        purchasedAt = if (purchased) "2026-12-30T01:00:00Z" else null,
        createdBy = 1,
        createdAt = "2026-12-17T01:00:00Z",
        updatedAt = "2026-12-17T01:00:00Z",
    )
}
