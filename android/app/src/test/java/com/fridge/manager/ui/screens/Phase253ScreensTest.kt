package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.MenuRecommendation
import com.fridge.manager.domain.model.RecommendedMenu
import com.fridge.manager.domain.model.ShoppingItem
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.main.InitialListLoading
import com.fridge.manager.ui.main.MenuCatalogFallback
import com.fridge.manager.ui.main.SaveKeys
import com.fridge.manager.ui.main.SaveRequestUiState
import com.fridge.manager.ui.main.SaveResult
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
 * Phase 253: 장보기에 방금 추가한 행이 보이는지, 상세 추가 시트의 저장 버튼에 닿는지, 읽기 전 `불러오는 중`,
 * 대신 만든 메뉴 카드, 재고 필터 복원을 글꼴 1.0·2.0 에서 실제로 그려 확인한다.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase253ScreensTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL
    }

    @get:Rule
    val rule = createComposeRule()

    private val isCheckbox = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)

    // ---------------------------------------------------------------------------------------------
    // 장보기: 방금 추가한 행이 보인다
    // ---------------------------------------------------------------------------------------------

    private var shoppingItems by mutableStateOf(emptyList<ShoppingItem>())
    private var saveState by mutableStateOf(SaveRequestUiState.Empty)
    private val created = mutableListOf<Pair<String, String>>()
    private var nextToken = 1L

    /** 뷰모델 흉내: 저장 성공 결과를 남긴다(화면이 반영하면 지움). */
    private fun reportSuccess(saveKey: String) {
        val consume: (String, Long) -> Unit = { key, _ -> saveState = saveState.copy(results = saveState.results - key) }
        saveState = SaveRequestUiState(results = mapOf(saveKey to SaveResult(nextToken++, null)), consume = consume)
    }

    private fun setShopping(isInitialLoading: Boolean = false) {
        rule.setScaledContent(fontScale) {
            ShoppingListScreen(
                householdName = "우리집",
                items = shoppingItems,
                categories = emptyList(),
                onRefresh = {},
                onTogglePurchased = {},
                onCreateItem = { name, _, _, _, _, saveKey -> created += name to saveKey },
                onUpdateItem = { _, _, _ -> },
                onDeleteItem = {},
                onClearPurchased = {},
                saveState = saveState,
                isInitialLoading = isInitialLoading,
            )
        }
    }

    private fun longList() = (1L..40L).map { shopping(it, "품목$it") }

    private fun scrollToLastRow() {
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("품목40") and isCheckbox)
        rule.onNode(hasText("품목40") and isCheckbox).assertIsDisplayed()
        rule.onNode(hasText("품목1") and isCheckbox).assertDoesNotExist()
    }

    @Test
    fun shopping_quickAddedRowIsVisibleEvenWhenListWasScrolledDown() {
        shoppingItems = longList()
        setShopping()
        scrollToLastRow()

        rule.onNodeWithContentDescription("장보기 품목 바로 추가").performTextInput("새우유")
        rule.onNodeWithContentDescription("장보기 품목 바로 추가").performImeAction()
        assertEquals(listOf("새우유" to SaveKeys.SHOPPING_QUICK_ADD), created)

        // 서버 응답: 성공 결과가 먼저 오고, 목록은 조금 뒤에 갱신된다(새 품목은 맨 앞)
        reportSuccess(SaveKeys.SHOPPING_QUICK_ADD)
        rule.waitForIdle()
        shoppingItems = listOf(shopping(99, "새우유")) + shoppingItems
        rule.waitForIdle()

        rule.onNode(hasText("새우유") and isCheckbox).assertIsDisplayed()
        // 입력칸은 비워져 이어서 적을 수 있다
        rule.onNodeWithText(ShoppingQuickAddPlaceholder.text("우리집", fontScale), useUnmergedTree = true).assertExists()
    }

    @Test
    fun shopping_quickAddedRowIsVisibleWhenListUpdatesBeforeTheResult() {
        shoppingItems = longList()
        setShopping()
        scrollToLastRow()

        rule.onNodeWithContentDescription("장보기 품목 바로 추가").performTextInput("새우유")
        rule.onNodeWithContentDescription("장보기 품목 바로 추가").performImeAction()
        shoppingItems = listOf(shopping(99, "새우유")) + shoppingItems
        rule.waitForIdle()
        reportSuccess(SaveKeys.SHOPPING_QUICK_ADD)
        rule.waitForIdle()

        rule.onNode(hasText("새우유") and isCheckbox).assertIsDisplayed()
    }

    @Test
    fun shopping_rowAddedByFamilyDoesNotMoveTheList() {
        shoppingItems = longList()
        setShopping()
        scrollToLastRow()

        // 내가 추가하지 않은 변경(다른 가족·새로고침)은 보던 자리를 그대로 둔다
        shoppingItems = listOf(shopping(99, "가족이 넣은 것")) + shoppingItems
        rule.waitForIdle()

        rule.onNode(hasText("품목40") and isCheckbox).assertIsDisplayed()
        rule.onNode(hasText("가족이 넣은 것") and isCheckbox).assertDoesNotExist()
    }

    @Test
    fun shopping_editorSheetSaveButtonReachableAndCreateShowsNewRow() {
        shoppingItems = longList()
        setShopping()
        scrollToLastRow()

        rule.onNodeWithContentDescription("상세 입력으로 추가").performClick()
        rule.onNodeWithText("장보기 품목 추가").assertExists()
        // 큰 글씨에서도 저장 버튼은 시트 아래에 고정돼 보인다(입력칸만 스크롤)
        val save = rule.onNode(hasText("리스트에 추가") and hasClickAction())
        save.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithText("품목명").performTextInput("새두부")
        rule.onNodeWithText("메모 (선택)").performScrollTo().assertIsDisplayed()
        save.assertIsDisplayed().performClick()
        assertEquals(listOf("새두부" to SaveKeys.SHOPPING_CREATE), created)

        reportSuccess(SaveKeys.SHOPPING_CREATE)
        rule.waitForIdle()
        shoppingItems = listOf(shopping(99, "새두부")) + shoppingItems
        rule.waitForIdle()

        rule.onNodeWithText("장보기 품목 추가").assertDoesNotExist()
        rule.onNode(hasText("새두부") and isCheckbox).assertIsDisplayed()
    }

    @Test
    fun shopping_quickAddPlaceholderFitsOneLine() {
        setShopping()
        val text = ShoppingQuickAddPlaceholder.text("우리집", fontScale)
        val ellipsized = rule.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed().assertSingleLineFitsOrEllipsized()
        // 큰 글씨에서는 짧은 글이라 잘리지 않는다
        if (fontScale >= 1.3f) {
            assertEquals(ShoppingQuickAddPlaceholder.SHORT, text)
            assertEquals(false, ellipsized)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 읽기 전에는 `비어 있어요` 대신 `불러오는 중`
    // ---------------------------------------------------------------------------------------------

    @Test
    fun shopping_loadingPlaceholderBeforeFirstRead() {
        setShopping(isInitialLoading = true)
        rule.onNodeWithText(InitialListLoading.TEXT, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        rule.onNodeWithText("장보기 목록이 비어 있어요").assertDoesNotExist()
    }

    @Test
    fun shopping_emptyStateOnceLoaded() {
        setShopping(isInitialLoading = false)
        rule.onNodeWithText("장보기 목록이 비어 있어요").assertIsDisplayed()
        rule.onNodeWithText(InitialListLoading.TEXT, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun inventory_loadingPlaceholderBeforeFirstReadThenEmptyState() {
        var loading by mutableStateOf(true)
        rule.setScaledContent(fontScale) { Inventory(items = emptyList(), isInitialLoading = loading) }

        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(InitialListLoading.TEXT))
        rule.onNodeWithText(InitialListLoading.TEXT, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        rule.onNodeWithText("냉장고가 비어 있어요").assertDoesNotExist()

        loading = false
        rule.waitForIdle()
        rule.onNodeWithText(InitialListLoading.TEXT, useUnmergedTree = true).assertDoesNotExist()
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("냉장고가 비어 있어요"))
        rule.onNodeWithText("냉장고가 비어 있어요").assertIsDisplayed()
    }

    // ---------------------------------------------------------------------------------------------
    // 재고 필터는 화면을 다시 만들어도 남는다
    // ---------------------------------------------------------------------------------------------

    @Test
    fun inventory_locationFilterSurvivesRecreation() {
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = fontScale)) {
                FridgeTheme { Inventory(items = listOf(item(1, 4, "라면"), item(2, 2, "우유")), isInitialLoading = false) }
            }
        }
        val list = rule.onAllNodes(hasScrollToNodeAction()).onFirst()
        list.performScrollToNode(hasText("팬트리"))
        rule.onNodeWithText("팬트리").performClick()
        rule.onNodeWithText("팬트리 · 1개", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("우유", useUnmergedTree = true).assertDoesNotExist()

        // 다른 탭에 다녀오거나 화면을 돌린 것과 같다
        restoration.emulateSavedInstanceStateRestore()

        rule.onNodeWithText("팬트리 · 1개", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("우유", useUnmergedTree = true).assertDoesNotExist()
    }

    @androidx.compose.runtime.Composable
    private fun Inventory(items: List<FoodItem>, isInitialLoading: Boolean) {
        val fridge = loc(1, null, "주방 냉장고", 0)
        val cold = loc(2, 1, "냉장실", 0)
        val pantry = loc(4, null, "팬트리", 1)
        InventoryScreen(
            households = listOf(HouseholdInfo(1, "우리집 냉장고", "OWNER")),
            currentHouseholdId = 1,
            categories = emptyList(),
            locationsTree = listOf(fridge.copy(children = listOf(cold)), pantry),
            flatLocations = listOf(fridge, cold, pantry),
            items = items,
            expiringOnlyInitial = false,
            onSwitchHousehold = {},
            onUpdateHouseholdName = {},
            onCreateLocation = { _, _, _, _ -> },
            onUpdateLocation = { _, _, _, _, _, _ -> },
            onSwapLocationOrder = { _, _ -> },
            onDeleteLocation = { _, _, _, _ -> },
            onOpenAddItem = {},
            onUpdateItem = { _, _, _, _ -> },
            onAdjustQuantity = { _, _ -> },
            onMoveItem = { _, _ -> },
            onConsumeItem = { _, _, _, _ -> },
            onDiscardItem = {},
            isInitialLoading = isInitialLoading,
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 대신 만든 메뉴 카드
    // ---------------------------------------------------------------------------------------------

    private val opened = mutableListOf<String>()

    private fun setMenuCard(menu: RecommendedMenu, fridgeOnly: Boolean, expanded: Boolean = true) {
        rule.setScaledContent(fontScale) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RecommendedMenuCard(
                    recommendationId = 7,
                    serverMenuIndex = 0,
                    menu = menu,
                    fridgeOnly = fridgeOnly,
                    requestMaxCookMinutes = null,
                    expanded = expanded,
                    onToggleExpanded = {},
                    onOpenUrl = { opened += it },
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
    }

    private val recipeUrl = "https://www.10000recipe.com/recipe/list.html?q=%EB%91%90%EB%B6%80%EA%B9%80%EC%B9%98"

    private fun menu(summary: String, recipeSource: String) = RecommendedMenu(
        title = "두부김치",
        summary = summary,
        cookMinutes = 15,
        difficulty = "보통",
        recipeUrl = recipeUrl,
        recipeSource = recipeSource,
        usedExpiringItems = emptyList(),
        availableIngredients = listOf(
            AvailableIngredient("두부", "적당량", matchedItemId = 1, fridgeQuantity = null, fridgeUnit = null, daysUntilExpiry = 2),
            AvailableIngredient("김치", "적당량", matchedItemId = 2, fridgeQuantity = 1.0, fridgeUnit = "통", daysUntilExpiry = null),
        ),
        missingIngredients = emptyList(),
        estimatedMissingCostNearbyKrw = null,
        estimatedMissingCostOnlineKrw = null,
    )

    private val fallbackMenu = menu(
        summary = "냉장고에 있는 재료(두부, 김치)로 만들 수 있는 요리예요. 만드는 법은 레시피 링크에서 확인해 주세요.",
        recipeSource = MenuCatalogFallback.RECIPE_SOURCE,
    )

    @Test
    fun fallbackMenuCard_noReadyClaimsAndOneBigRecipeButton() {
        assertEquals(true, MenuCatalogFallback.isFallback(fallbackMenu))
        setMenuCard(fallbackMenu, fridgeOnly = true)

        // 다 갖췄다는 표시는 없다(양념·부재료를 적지 않은 메뉴)
        rule.onNodeWithText("장보기 불필요", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("추가 장보기 없이 지금 바로 만들 수 있어요", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("15분 · 보유 재료 2개", useUnmergedTree = true).assertExists()
        rule.onNodeWithText(MenuCatalogFallback.SEASONING_NOTE, useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed().assertTextFits()
        // 분량을 모를 때의 기본값은 보이지 않고, 보유량은 그대로 보인다
        rule.onNodeWithText("적당량", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("보유 1통", useUnmergedTree = true).assertExists()

        // 레시피 링크는 큰 버튼 하나(요리 이름을 함께 읽음) — 아래 작은 링크 줄은 없다
        val label = "만개의레시피에서 레시피 찾기"
        assertEquals(1, rule.onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes().size)
        rule.onNodeWithText(label, useUnmergedTree = true).performScrollTo().assertTextFits()
        rule.onNodeWithContentDescription("두부김치 $label")
            .performScrollTo().assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf(recipeUrl), opened)
        rule.onNodeWithText("만개의레시피 검색 보기", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun fallbackMenuCard_foldedHasNoNoShoppingPill() {
        setMenuCard(fallbackMenu, fridgeOnly = false, expanded = false)
        rule.onNodeWithText("두부김치", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("장보기 불필요", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun normalMenuCard_keepsReadyClaimsAndSearchLinkIsRelabelled() {
        // 모델이 만든 메뉴에 검색 링크만 붙은 것: 대신 만든 메뉴가 아니다
        setMenuCard(menu(summary = "매콤한 두부김치", recipeSource = "만개의레시피 검색"), fridgeOnly = true)

        rule.onNodeWithText("장보기 불필요", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("추가 장보기 없이 지금 바로 만들 수 있어요", useUnmergedTree = true).assertExists()
        rule.onNodeWithText(MenuCatalogFallback.SEASONING_NOTE, useUnmergedTree = true).assertDoesNotExist()
        // 검색 링크는 `…에서 레시피 찾기` — 아래 작은 링크 줄 그대로
        rule.onNodeWithContentDescription("두부김치 만개의레시피에서 레시피 찾기").assertDoesNotExist()
        rule.onNodeWithText("만개의레시피에서 레시피 찾기", useUnmergedTree = true).performScrollTo().assertIsDisplayed().assertTextFits()
        rule.onNode(hasText("만개의레시피에서 레시피 찾기") and hasClickAction()).performClick()
        assertEquals(listOf(recipeUrl), opened)
    }

    // ---------------------------------------------------------------------------------------------
    // 오늘 메뉴: 추천이 끝나면 결과 카드까지 내린다
    // ---------------------------------------------------------------------------------------------

    @Test
    fun todayMenu_scrollsToResultWhenRecommendationFinishes() {
        var recommendations by mutableStateOf(emptyList<MenuRecommendation>())
        var generating by mutableStateOf(true)
        var latestCompleted by mutableStateOf<Long?>(null)
        var consumed = 0
        rule.setScaledContent(fontScale) {
            TodayMenuScreen(
                household = HouseholdInfo(id = 1, name = "우리집", role = "OWNER"),
                activeItemCount = 2,
                recommendations = recommendations,
                isGenerating = generating,
                activeItems = listOf(item(1, 2, "두부"), item(2, 2, "김치")),
                latestCompletedRecommendationId = latestCompleted,
                onGenerate = { _, _, _, _, _, _, _, _, _, _, _ -> },
                onAddMissingToShopping = { _, _, _, _ -> },
                onLatestCompletedConsumed = {
                    consumed++
                    latestCompleted = null
                },
            )
        }
        rule.onNodeWithText("두부김치", useUnmergedTree = true).assertDoesNotExist()

        // 추천이 끝났다: 결과가 목록의 끝에 생기고, 방금 끝난 추천으로 알려 온다
        recommendations = listOf(
            MenuRecommendation(
                id = 5, householdId = 1, modelName = "m", resolvedRegion = "서울",
                menus = listOf(fallbackMenu, fallbackMenu.copy(title = "김치찌개"), fallbackMenu.copy(title = "두부조림")),
                createdAt = "2026-12-30T03:00:00Z",
            ),
        )
        generating = false
        latestCompleted = 5
        rule.waitForIdle()

        assertEquals(1, consumed)
        // 결과 카드가 보이는 곳까지 내려왔다(첫 메뉴는 펼쳐져 있다)
        rule.onNodeWithText("두부김치", useUnmergedTree = true).assertIsDisplayed()
        // 결과 칸이 화면 맨 위로 올라와 있다(내리지 않으면 조건 영역 아래 300dp 넘는 곳에 있다)
        val titleTop = rule.onNodeWithText("두부김치", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        assertTrue("결과 카드가 위로 올라오지 않음: $titleTop", titleTop < 200.dp)
    }

    // ---------------------------------------------------------------------------------------------
    // 가짜 데이터
    // ---------------------------------------------------------------------------------------------

    private fun loc(id: Long, parentId: Long?, name: String, sortOrder: Int) = StorageLocationNode(
        id = id, householdId = 1, parentId = parentId, name = name, storageType = "FRIDGE",
        icon = null, sortOrder = sortOrder, depth = if (parentId == null) 0 else 1, fullPath = name,
    )

    private fun item(id: Long, locationId: Long, name: String) = FoodItem(
        id = id, householdId = 1, locationId = locationId, locationPath = "", name = name, category = "ETC",
        quantity = 1.0, unit = "개", expiryDate = null, expiryType = "USE_BY", dDay = null,
        expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null,
    )

    private fun shopping(id: Long, name: String) = ShoppingItem(
        id = id,
        householdId = 1,
        name = name,
        category = "ETC",
        quantity = 1.0,
        unit = "개",
        memo = null,
        isPurchased = false,
        purchasedBy = null,
        purchasedByNickname = null,
        purchasedAt = null,
        createdBy = 1,
        createdAt = "2026-12-17T01:00:00Z",
        updatedAt = "2026-12-17T01:00:00Z",
    )
}
