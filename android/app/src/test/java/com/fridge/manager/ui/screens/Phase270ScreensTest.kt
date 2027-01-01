package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.MenuCandidate
import com.fridge.manager.domain.model.MenuRecommendation
import com.fridge.manager.domain.model.MissingIngredient
import com.fridge.manager.domain.model.RecommendedMenu
import com.fridge.manager.ui.main.CatalogMenuMark
import com.fridge.manager.ui.main.CatalogPick
import com.fridge.manager.ui.main.CatalogPickConditions
import com.fridge.manager.ui.main.CatalogPickState
import com.fridge.manager.ui.main.CookedMenuRef
import com.fridge.manager.ui.main.CookedMenuUsage
import com.fridge.manager.ui.main.MenuCatalogFallback
import com.fridge.manager.ui.main.MenuFeedbackPolicy
import com.fridge.manager.ui.main.MenuReplace
import com.fridge.manager.ui.main.MenuReplaceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Phase 270: 펼친 메뉴 카드의 `이 메뉴 말고 다른 요리로` 를 글꼴 1.0·2.0 에서 실제로 그려 확인한다. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase270ScreensTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL
    }

    @get:Rule
    val rule = createComposeRule()

    private fun count(text: String, substring: Boolean = false) =
        rule.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun menu(
        title: String = "두부김치",
        missing: List<String> = emptyList(),
        recipeSource: String = "웹 레시피",
        summary: String = "매콤한 두부김치",
    ) = RecommendedMenu(
        title = title,
        summary = summary,
        cookMinutes = 15,
        difficulty = "보통",
        recipeUrl = "https://www.10000recipe.com/recipe/list.html?q=%EB%91%90%EB%B6%80",
        recipeSource = recipeSource,
        usedExpiringItems = emptyList(),
        availableIngredients = listOf(
            AvailableIngredient("두부", "1모", matchedItemId = 1, fridgeQuantity = 1.0, fridgeUnit = "모", daysUntilExpiry = 2),
        ),
        missingIngredients = missing.map { MissingIngredient(name = it, requiredAmount = "1개", category = "ETC") },
    )

    @Composable
    private fun MenuCard(
        state: MenuReplace.ButtonState?,
        expanded: Boolean = true,
        onReplace: (CookedMenuRef) -> Unit = {},
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (state == null) {
                // 기본값: 버튼 없음
                RecommendedMenuCard(
                    recommendationId = 7, serverMenuIndex = 0, menu = menu(), fridgeOnly = false, requestMaxCookMinutes = null,
                    expanded = expanded, onToggleExpanded = {}, onOpenUrl = {}, onPlayVideo = { _, _ -> },
                    onAddMissingToShopping = { _, _, _, _ -> }, isAddingMissing = false, activeItems = emptyList(),
                    onApplyCookedUsage = { _, _ -> true }, isApplyingCookedUsage = false, onRecordCookedOnly = { true },
                )
            } else {
                RecommendedMenuCard(
                    recommendationId = 7, serverMenuIndex = 0, menu = menu(), fridgeOnly = false, requestMaxCookMinutes = null,
                    expanded = expanded, onToggleExpanded = {}, onOpenUrl = {}, onPlayVideo = { _, _ -> },
                    onAddMissingToShopping = { _, _, _, _ -> }, isAddingMissing = false, activeItems = emptyList(),
                    onApplyCookedUsage = { _, _ -> true }, isApplyingCookedUsage = false, onRecordCookedOnly = { true },
                    replaceState = state, onReplaceMenu = onReplace,
                )
            }
        }
    }

    private fun button(label: String = MenuReplace.BUTTON_LABEL) = rule.onNode(hasText(label) and hasClickAction())

    @Test
    fun replaceButton_fitsUnderFeedbackAndAboveIngredients() {
        val tapped = mutableListOf<CookedMenuRef>()
        rule.setScaledContent(fontScale) { MenuCard(MenuReplace.ButtonState.ENABLED, onReplace = { tapped += it }) }

        val node = button().performScrollTo().assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        val b = node.getUnclippedBoundsInRoot()
        assertTrue("화면 안: $b", b.left >= 0.dp && b.right <= 360.5.dp)
        rule.onNodeWithText(MenuReplace.BUTTON_LABEL, useUnmergedTree = true).assertTextFits()
        val caption = rule.onNodeWithText(MenuReplace.CAPTION, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        caption.assertTextFits()
        val c = caption.getUnclippedBoundsInRoot()
        assertTrue("안내가 화면 안: $c", c.left >= 0.dp && c.right <= 360.5.dp)
        // 버튼 → 안내 순서로 세로로 놓인다
        assertTrue(c.top >= button().getUnclippedBoundsInRoot().bottom)
        // 평가 줄 아래, 재료 위
        val feedbackBottom = rule.onNodeWithText(MenuFeedbackPolicy.CAPTION, useUnmergedTree = true).getUnclippedBoundsInRoot().bottom
        assertTrue(button().getUnclippedBoundsInRoot().top >= feedbackBottom)
        val ingredientsTop = rule.onNodeWithText("냉장고에 있는 재료", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        assertTrue("재료 위", rule.onNodeWithText(MenuReplace.CAPTION, useUnmergedTree = true).getUnclippedBoundsInRoot().bottom <= ingredientsTop)

        button().performScrollTo().performClick()
        assertEquals(listOf(CookedMenuRef(7, 0)), tapped)
    }

    @Test
    fun replaceButton_busyShowsProgressAndIgnoresTaps() {
        var taps = 0
        rule.setScaledContent(fontScale) { MenuCard(MenuReplace.ButtonState.BUSY, onReplace = { taps++ }) }
        button(MenuReplace.BUSY_LABEL).performScrollTo().assertIsDisplayed().assertIsNotEnabled().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithText(MenuReplace.BUSY_LABEL, useUnmergedTree = true).assertTextFits()
        assertEquals(0, count(MenuReplace.BUTTON_LABEL))
        button(MenuReplace.BUSY_LABEL).performClick()
        assertEquals(0, taps)
        // 다른 버튼(평가)은 그대로 누를 수 있다
        rule.onNode(hasText(MenuFeedbackPolicy.label(com.fridge.manager.domain.model.MenuRating.LIKE)) and hasClickAction()).assertIsEnabled()
        rule.onNodeWithText(MenuReplace.CAPTION, useUnmergedTree = true).performScrollTo().assertTextFits()
    }

    @Test
    fun replaceButton_disabledWhenNoMoreReplacement() {
        var taps = 0
        rule.setScaledContent(fontScale) { MenuCard(MenuReplace.ButtonState.DISABLED, onReplace = { taps++ }) }
        button().performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        button().performClick()
        assertEquals(0, taps)
        assertEquals(0, count(MenuReplace.BUSY_LABEL))
    }

    @Test
    fun replaceButton_absentByDefaultAndWhenFolded() {
        var state by mutableStateOf<MenuReplace.ButtonState?>(null)
        var expanded by mutableStateOf(true)
        rule.setScaledContent(fontScale) { MenuCard(state, expanded = expanded) }
        rule.onNodeWithText("두부김치", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, count(MenuReplace.BUTTON_LABEL))
        assertEquals(0, count(MenuReplace.CAPTION))

        state = MenuReplace.ButtonState.HIDDEN
        rule.waitForIdle()
        assertEquals(0, count(MenuReplace.BUTTON_LABEL))

        state = MenuReplace.ButtonState.ENABLED
        expanded = false
        rule.waitForIdle()
        assertEquals(0, count(MenuReplace.BUTTON_LABEL))
        assertEquals(0, count(MenuReplace.CAPTION))
    }

    // ---- 오늘 메뉴 화면 ----

    private val tofu = FoodItem(
        id = 1, householdId = 1, locationId = 2, locationPath = "", name = "두부", category = "ETC",
        quantity = 1.0, unit = "개", expiryDate = null, expiryType = "USE_BY", dDay = null,
        expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null,
    )

    private val status = AiMenuStatus(
        aiMenuMode = "live", pipelineMode = "single", openaiModel = "m", fallbackModels = emptyList(),
        apiKeyConfigured = true, dailyLimit = 3, usedToday = 1, remainingToday = 2,
    )

    private fun recommendation(id: Long, menus: List<RecommendedMenu>) = MenuRecommendation(
        id = id, householdId = 1, modelName = "m", menus = menus, createdAt = "2026-12-30T03:00:00Z",
    )

    @Composable
    private fun TodayMenu(
        recommendations: List<MenuRecommendation>,
        isGenerating: Boolean = false,
        replaceState: MenuReplaceState = MenuReplaceState(),
        onReplace: (CookedMenuRef) -> Boolean = { false },
    ) {
        TodayMenuScreen(
            household = HouseholdInfo(id = 1, name = "우리집", role = "OWNER"),
            activeItemCount = 1,
            recommendations = recommendations,
            isGenerating = isGenerating,
            aiMenuStatus = status,
            activeItems = listOf(tofu),
            onGenerate = { _, _, _, _, _, _, _, _ -> },
            onAddMissingToShopping = { _, _, _, _ -> },
            menuReplaceState = replaceState,
            onReplaceMenu = onReplace,
        )
    }

    private fun scrollTo(text: String) =
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))

    @Test
    fun todayMenu_replaceButtonHiddenWhileGeneratingWholeRecommendation() {
        var generating by mutableStateOf(true)
        val recs = listOf(recommendation(5, listOf(menu("두부김치"), menu("김치찌개"))))
        rule.setScaledContent(fontScale) { TodayMenu(recs, isGenerating = generating) }
        scrollTo("두부김치")
        rule.waitForIdle()
        assertEquals(0, count(MenuReplace.BUTTON_LABEL))
        assertEquals(0, count(MenuReplace.CAPTION))

        generating = false
        rule.waitForIdle()
        scrollTo("두부김치")
        // 펼친 카드(첫 메뉴)에만 하나
        assertEquals(1, count(MenuReplace.BUTTON_LABEL))
    }

    @Test
    fun todayMenu_replacedCardStaysExpandedAndStartsClean() {
        var recs by mutableStateOf(listOf(recommendation(5, listOf(menu("두부김치", missing = listOf("대파", "고추장")), menu("김치찌개")))))
        var replaceState by mutableStateOf(MenuReplaceState())
        val tapped = mutableListOf<CookedMenuRef>()
        rule.setScaledContent(fontScale) {
            TodayMenu(recs, replaceState = replaceState, onReplace = { tapped += it; true })
        }
        scrollTo("두부김치")
        // 부족 재료 하나의 체크를 푼다
        rule.onNodeWithContentDescription("대파 장보기 선택").performScrollTo().performClick()
        rule.onNode(hasText("부족 재료 1개 장보기에 추가") and hasClickAction()).assertExists()

        button().performScrollTo().performClick()
        assertEquals(listOf(CookedMenuRef(5, 0)), tapped)

        // 바꾸는 중: 그 카드만 진행 표시
        replaceState = MenuReplaceState(inFlight = setOf(CookedMenuRef(5, 0)))
        rule.waitForIdle()
        button(MenuReplace.BUSY_LABEL).assertIsNotEnabled()

        // 서버가 첫 자리만 바꿔 돌려줬다(요리 목록 메뉴)
        val catalog = menu(
            title = "계란말이",
            missing = listOf("대파", "우유"),
            recipeSource = MenuCatalogFallback.RECIPE_SOURCE,
            summary = "냉장고에 있는 재료(두부)로 만들 수 있는 요리예요. 만드는 법은 레시피 링크에서 확인해 주세요.",
        )
        recs = listOf(recs[0].copy(menus = listOf(catalog, recs[0].menus[1])))
        replaceState = MenuReplaceState()
        rule.waitForIdle()

        scrollTo("계란말이")
        assertEquals(0, count("두부김치"))
        // 같은 자리가 펼쳐진 채로 남는다
        assertEquals(1, count(CookedMenuUsage.BUTTON_LABEL))
        assertEquals(1, count(MenuReplace.BUTTON_LABEL))
        button().assertIsEnabled()
        // 새 메뉴의 부족 재료는 모두 체크로 시작한다(같은 이름 `대파`도)
        rule.onNode(hasText("부족 재료 2개 장보기에 추가") and hasClickAction()).assertExists()
        assertEquals(0, count("부족 재료 1개 장보기에 추가"))
        // 요리 목록 메뉴 표시가 붙는다
        if (MenuCatalogFallback.isFallback(catalog)) assertTrue(count(CatalogMenuMark.PILL_LABEL) >= 1)
    }

    @Test
    fun todayMenu_limitReachedDisablesButton() {
        val recs = listOf(recommendation(5, listOf(menu("두부김치"), menu("김치찌개"))))
        rule.setScaledContent(fontScale) { TodayMenu(recs, replaceState = MenuReplaceState(limitReached = setOf(5L))) }
        scrollTo("두부김치")
        button().performScrollTo().assertIsDisplayed().assertIsNotEnabled()
    }

    // ---- 냉장고 재료로 만들 수 있는 요리 ----

    private val candidates = listOf(
        MenuCandidate("김치찌개", "찌개", 25, listOf("김치", "돼지고기")),
        MenuCandidate("떡국", "국물", 20, listOf("소고기"), missingMain = listOf("떡")),
        MenuCandidate("계란말이", "전", 10, listOf("계란")),
        MenuCandidate("소고기버섯들깨칼국수전골", "국물", 40, listOf("소고기"), missingMain = listOf("칼국수면", "들깨가루")),
        MenuCandidate("두부조림", "조림", 15, listOf("두부")),
    )

    private val loaded = CatalogPickState(candidates = candidates, conditions = CatalogPickConditions(false, 30))

    /** 뷰모델처럼 칩 누름을 [CatalogPick.toggle] 로 반영한다. */
    @Composable
    private fun PickSection(
        initial: CatalogPickState,
        expanded: Boolean = true,
        onCreate: (List<String>) -> Unit = {},
        onReload: () -> Unit = {},
    ) {
        var state by androidx.compose.runtime.remember { mutableStateOf(initial) }
        var open by androidx.compose.runtime.remember { mutableStateOf(expanded) }
        Column(Modifier.verticalScroll(rememberScrollState())) {
            CatalogPickSection(
                state = state,
                expanded = open,
                onToggleExpanded = { open = !open },
                onToggleCandidate = { title ->
                    val t = CatalogPick.toggle(state.selected, title)
                    state = state.copy(selected = t.selected, limitHint = t.limitHit)
                },
                onCreate = { onCreate(state.selected) },
                onReload = onReload,
                createEnabled = CatalogPick.canCreate(state, isGeneratingMenu = false),
            )
        }
    }

    private fun chip(candidate: MenuCandidate) =
        rule.onNode(hasText(CatalogPick.chipLabel(candidate)) and hasClickAction())

    @Test
    fun catalogSection_collapsedShowsOnlyHeaderAndExpands() {
        rule.setScaledContent(fontScale) { PickSection(loaded, expanded = false) }
        rule.onNodeWithText(CatalogPick.TITLE, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        assertEquals(0, count(CatalogPick.EXPLANATION))
        assertEquals(0, count("김치찌개", substring = true))
        rule.onNode(hasText(CatalogPick.TITLE) and hasClickAction()).assertHeightIsAtLeast(48.dp).performClick()
        rule.onNodeWithText(CatalogPick.EXPLANATION, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        chip(candidates[0]).assertIsDisplayed()
        rule.onNode(hasText(CatalogPick.TITLE) and hasClickAction()).performClick()
        assertEquals(0, count(CatalogPick.EXPLANATION))
    }

    @Test
    fun catalogSection_chipsFitAndFourthSelectionIsBlocked() {
        val created = mutableListOf<List<String>>()
        rule.setScaledContent(fontScale) { PickSection(loaded, onCreate = { created += it }) }
        assertEquals("떡국 · 20분 · +떡", CatalogPick.chipLabel(candidates[1]))
        candidates.forEach { c ->
            val node = chip(c).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            val b = node.getUnclippedBoundsInRoot()
            assertTrue("${c.title} 화면 안: $b", b.left >= 0.dp && b.right <= 360.5.dp)
            rule.onNodeWithText(CatalogPick.chipLabel(c), useUnmergedTree = true).assertTextFits()
        }
        // 0개면 꺼져 있다
        rule.onNode(hasText(CatalogPick.buttonLabel(0)) and hasClickAction()).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText(CatalogPick.buttonLabel(0), useUnmergedTree = true).assertTextFits()

        chip(candidates[0]).performScrollTo().performClick()
        chip(candidates[1]).performScrollTo().performClick()
        chip(candidates[2]).performScrollTo().performClick()
        assertEquals(0, count(CatalogPick.LIMIT_HINT))
        rule.onNode(hasText(CatalogPick.buttonLabel(3)) and hasClickAction()).performScrollTo().assertIsEnabled()
        // 네 번째는 고르지 못하고 안내가 보인다
        chip(candidates[4]).performScrollTo().performClick()
        rule.onNodeWithText(CatalogPick.LIMIT_HINT, useUnmergedTree = true).performScrollTo().assertIsDisplayed().assertTextFits()
        rule.onNode(hasText(CatalogPick.buttonLabel(3)) and hasClickAction()).assertExists()
        assertEquals(0, count(CatalogPick.buttonLabel(4)))
        // 하나를 빼면 안내가 사라진다
        chip(candidates[1]).performScrollTo().performClick()
        assertEquals(0, count(CatalogPick.LIMIT_HINT))
        val create = rule.onNode(hasText(CatalogPick.buttonLabel(2)) and hasClickAction()).performScrollTo()
        create.assertIsEnabled().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithText(CatalogPick.buttonLabel(2), useUnmergedTree = true).assertTextFits()
        create.performClick()
        assertEquals(listOf(listOf("김치찌개", "계란말이")), created)
    }

    @Test
    fun catalogSection_loadingEmptyErrorAndCapStates() {
        var state by mutableStateOf(CatalogPickState(isLoading = true))
        var reloads = 0
        rule.setScaledContent(fontScale) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                CatalogPickSection(
                    state = state, expanded = true, onToggleExpanded = {}, onToggleCandidate = {}, onCreate = {},
                    onReload = { reloads++ }, createEnabled = CatalogPick.canCreate(state, false),
                )
            }
        }
        rule.onNodeWithText(CatalogPick.LOADING, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        assertEquals(0, count(CatalogPick.buttonLabel(0)))

        state = CatalogPickState(candidates = emptyList(), conditions = CatalogPickConditions(false, 30))
        rule.waitForIdle()
        rule.onNodeWithText(CatalogPick.EMPTY, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        assertEquals(0, count(CatalogPick.LOADING))
        assertEquals(0, count(CatalogPick.buttonLabel(0)))

        state = CatalogPickState(loadError = CatalogPick.LOAD_FAILED)
        rule.waitForIdle()
        rule.onNodeWithText(CatalogPick.LOAD_FAILED, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        rule.onNode(hasText(CatalogPick.RELOAD_LABEL) and hasClickAction()).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, reloads)

        // 하루 횟수를 다 쓰면 안내가 보이고 버튼이 꺼진다
        state = loaded.copy(selected = listOf("김치찌개"), dailyCapReached = true, inlineMessage = CatalogPick.DAILY_CAP_MESSAGE)
        rule.waitForIdle()
        rule.onNodeWithText(CatalogPick.DAILY_CAP_MESSAGE, useUnmergedTree = true).performScrollTo().assertIsDisplayed().assertTextFits()
        rule.onNode(hasText(CatalogPick.buttonLabel(1)) and hasClickAction()).performScrollTo().assertIsNotEnabled()

        // 만드는 중
        state = loaded.copy(selected = listOf("김치찌개"), isCreating = true)
        rule.waitForIdle()
        rule.onNode(hasText(CatalogPick.CREATING_LABEL) and hasClickAction()).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText(CatalogPick.CREATING_LABEL, useUnmergedTree = true).assertTextFits()
    }

    @Composable
    private fun TodayMenuWithCatalog(aiStatus: AiMenuStatus?, loads: MutableList<Pair<Boolean, Int?>>) {
        TodayMenuScreen(
            household = HouseholdInfo(id = 1, name = "우리집", role = "OWNER"),
            activeItemCount = 1,
            recommendations = emptyList(),
            isGenerating = false,
            aiMenuStatus = aiStatus,
            activeItems = listOf(tofu),
            onGenerate = { _, _, _, _, _, _, _, _ -> },
            onAddMissingToShopping = { _, _, _, _ -> },
            catalogPickState = loaded,
            onLoadMenuCandidates = { fridgeOnly, minutes -> loads += fridgeOnly to minutes },
        )
    }

    @Test
    fun todayMenu_catalogSectionCollapsedWhenAiIsAvailableAndLoadsWhenOpened() {
        val loads = mutableListOf<Pair<Boolean, Int?>>()
        rule.setScaledContent(fontScale) { TodayMenuWithCatalog(status, loads) }
        scrollTo(CatalogPick.TITLE)
        rule.onNodeWithText(CatalogPick.TITLE, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        assertEquals(0, count(CatalogPick.EXPLANATION))
        assertTrue("접혀 있으면 받지 않는다", loads.isEmpty())

        rule.onNode(hasText(CatalogPick.TITLE) and hasClickAction()).performClick()
        rule.waitForIdle()
        assertEquals(1, loads.size)
        scrollTo(CatalogPick.EXPLANATION)
        rule.onNodeWithText(CatalogPick.EXPLANATION, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun todayMenu_catalogSectionExpandedWhenDailyLimitReached() {
        val loads = mutableListOf<Pair<Boolean, Int?>>()
        rule.setScaledContent(fontScale) { TodayMenuWithCatalog(status.copy(usedToday = 3, remainingToday = 0), loads) }
        rule.waitForIdle()
        assertEquals(1, loads.size)
        scrollTo(CatalogPick.EXPLANATION)
        rule.onNodeWithText(CatalogPick.EXPLANATION, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(CatalogPick.chipLabel(candidates[0])))
        chip(candidates[0]).assertIsDisplayed()
        // 직접 접을 수 있다
        scrollTo(CatalogPick.TITLE)
        rule.onNode(hasText(CatalogPick.TITLE) and hasClickAction()).performClick()
        rule.waitForIdle()
        assertEquals(0, count(CatalogPick.EXPLANATION))
    }

    @Test
    fun todayMenu_catalogSectionExpandedWhenAiIsNotReady() {
        val loads = mutableListOf<Pair<Boolean, Int?>>()
        rule.setScaledContent(fontScale) { TodayMenuWithCatalog(status.copy(apiKeyConfigured = false), loads) }
        rule.waitForIdle()
        assertTrue(loads.isNotEmpty())
        scrollTo(CatalogPick.EXPLANATION)
        rule.onNodeWithText(CatalogPick.EXPLANATION, useUnmergedTree = true).assertIsDisplayed()
    }
}
