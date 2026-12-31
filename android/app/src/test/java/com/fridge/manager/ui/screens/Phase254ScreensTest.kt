package com.fridge.manager.ui.screens

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.MenuRecommendation
import com.fridge.manager.domain.model.RecommendedMenu
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.components.ItemEditBottomSheet
import com.fridge.manager.ui.main.AddItemDraftState
import com.fridge.manager.ui.main.InputFieldLabels
import com.fridge.manager.ui.main.InventoryPinnedHeader
import com.fridge.manager.ui.main.ItemDeleteText
import com.fridge.manager.ui.main.MenuGenerateGate
import com.fridge.manager.ui.main.MenuResultScrollPending
import com.fridge.manager.ui.theme.FridgeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * Phase 254: 재고 화면 위쪽 고정(제목·검색 줄 + 장소 칩), 검색 초점·뒤로 가기, 되살린 장소 필터, 이어서 등록할 때
 * 이름 칸으로 내리기, 긴 창의 고정 버튼, 추천 결과로 내리기 풀기를 글꼴 1.0·2.0 에서 실제로 그려 확인한다.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase254ScreensTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL
    }

    @get:Rule
    val rule = createComposeRule()

    private fun button(label: String) = rule.onNode(hasText(label) and hasClickAction())

    private val verticalScroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

    // ---------------------------------------------------------------------------------------------
    // 재고: 제목·검색 줄과 장소 칩은 목록 밖에 고정
    // ---------------------------------------------------------------------------------------------

    private val fridge = loc(1, null, "주방 냉장고", 0)
    private val cold = loc(2, 1, "냉장실", 0)
    private val pantry = loc(4, null, "팬트리", 1)
    private val allLocations = listOf(fridge, cold, pantry)

    private var syncError by mutableStateOf<String?>(null)
    private var inventoryLocations by mutableStateOf(allLocations)

    @Composable
    private fun Inventory(items: List<FoodItem>, flatLocations: List<StorageLocationNode> = inventoryLocations) {
        InventoryScreen(
            households = listOf(HouseholdInfo(1, "우리집 냉장고", "OWNER")),
            currentHouseholdId = 1,
            categories = emptyList(),
            locationsTree = if (flatLocations.isEmpty()) emptyList() else listOf(fridge.copy(children = listOf(cold)), pantry),
            flatLocations = flatLocations,
            items = items,
            expiringOnlyInitial = false,
            syncError = syncError,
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
        )
    }

    private fun manyPantryItems() = (1L..40L).map { item(it, 4, "품목$it") }

    @Test
    fun inventory_titleSearchAndZoneChipsStayWhenListIsScrolled() {
        rule.setScaledContent(fontScale) { Inventory(manyPantryItems()) }
        val chipTop = rule.onNodeWithText("팬트리").getUnclippedBoundsInRoot().top

        rule.inventoryList().performScrollToNode(hasText("품목40"))
        rule.onNodeWithText("품목40", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("품목1", useUnmergedTree = true).assertDoesNotExist()

        // 목록을 끝까지 내려도 제목·검색·필터 버튼과 장소 칩은 그 자리에 있다
        rule.onNodeWithText("우리집 냉장고", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("검색").assertIsDisplayed()
        rule.onNodeWithContentDescription("필터 및 장소 관리").assertIsDisplayed()
        rule.onNodeWithText("팬트리").assertIsDisplayed()
        assertEquals(chipTop, rule.onNodeWithText("팬트리").getUnclippedBoundsInRoot().top)

        // 고정 구역은 작아야 한다: 높이 640dp 화면의 45% 아래(큰 글씨 포함)
        val pinnedHeight = rule.inventoryList().getUnclippedBoundsInRoot().top.value
        println("PHASE254 pinned header height fontScale=$fontScale: ${pinnedHeight}dp")
        assertTrue("고정 구역이 너무 큼: ${pinnedHeight}dp", InventoryPinnedHeader.fits(pinnedHeight))
        // 품목 줄이 여러 개 보일 만큼 목록이 남는다
        val listBounds = rule.inventoryList().getUnclippedBoundsInRoot()
        assertTrue("목록이 너무 작음: $listBounds", listBounds.bottom - listBounds.top > 300.dp)
    }

    @Test
    fun inventory_syncBannerAppearsInsideListWithoutMovingChips() {
        rule.setScaledContent(fontScale) { Inventory(manyPantryItems()) }
        val chipTop = rule.onNodeWithText("팬트리").getUnclippedBoundsInRoot().top
        val titleTop = rule.onNodeWithText("우리집 냉장고", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        val listTop = rule.inventoryList().getUnclippedBoundsInRoot().top

        syncError = "서버에 연결하지 못했어요"
        rule.waitForIdle()

        // 배너는 고정 구역 아래(목록 안)에 생기고, 칩과 제목은 움직이지 않는다
        val banner = rule.onNodeWithText("서버에 연결하지 못했어요", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(banner.getUnclippedBoundsInRoot().top >= listTop)
        rule.onNode(hasText("다시 시도") and hasClickAction()).assertIsDisplayed()
        assertEquals(chipTop, rule.onNodeWithText("팬트리").getUnclippedBoundsInRoot().top)
        assertEquals(titleTop, rule.onNodeWithText("우리집 냉장고", useUnmergedTree = true).getUnclippedBoundsInRoot().top)
        assertEquals(listTop, rule.inventoryList().getUnclippedBoundsInRoot().top)
    }

    @Test
    fun inventory_newFirstSectionIsVisibleWhenListIsAtTop() {
        var items by mutableStateOf(manyPantryItems())
        rule.setScaledContent(fontScale) { Inventory(items) }
        rule.onNode(isHeading() and hasContentDescription("팬트리, 품목 40개")).assertIsDisplayed()

        // 맨 위를 보고 있을 때 앞쪽 장소에 품목이 생기면(다른 가족의 등록·동기화) 화면 위쪽 밖이 아니라 보이는 곳에 생긴다
        items = listOf(item(100, 2, "우유")) + items
        rule.waitForIdle()
        rule.onNode(isHeading() and hasContentDescription("냉장실, 품목 1개")).assertIsDisplayed()
        rule.onNodeWithText("우유", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun inventory_locationHeaderSticksRightUnderPinnedBlock() {
        rule.setScaledContent(fontScale) { Inventory(listOf(item(100, 2, "우유")) + manyPantryItems()) }
        val list = rule.inventoryList()
        list.performScrollToNode(hasText("품목40"))

        // `전체` 보기의 장소 머리글은 고정 구역 바로 아래(목록 맨 위)에 붙어 있다
        val listTop = list.getUnclippedBoundsInRoot().top
        val header = rule.onNode(isHeading() and hasContentDescription("팬트리, 품목 40개")).assertIsDisplayed()
        val headerTop = header.getUnclippedBoundsInRoot().top
        assertTrue("머리글이 목록 맨 위에 붙지 않음: $headerTop / $listTop", abs((headerTop - listTop).value) <= 1f)
        // 고정된 칩 줄과 겹치지 않는다
        assertTrue(rule.onNodeWithText("팬트리").getUnclippedBoundsInRoot().bottom <= headerTop)
    }

    // ---------------------------------------------------------------------------------------------
    // 재고 검색: 아이콘으로 열면 초점, 뒤로 가기로 닫힘
    // ---------------------------------------------------------------------------------------------

    private var backDispatcher: OnBackPressedDispatcher? = null

    @Test
    fun inventory_searchIconFocusesFieldAndBackClosesIt() {
        rule.setScaledContent(fontScale) {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            Inventory(listOf(item(1, 4, "라면"), item(2, 2, "우유")))
        }
        rule.onNodeWithContentDescription("식재료 이름 검색").assertDoesNotExist()

        rule.onNodeWithContentDescription("검색").performClick()
        val field = rule.onNodeWithContentDescription("식재료 이름 검색")
        field.assertIsDisplayed().assertIsFocused()
        field.performTextInput("우유")
        rule.onNodeWithText("라면", useUnmergedTree = true).assertDoesNotExist()
        // 검색 중에도 장소 칩은 보인다
        rule.onNodeWithText("팬트리").assertIsDisplayed()

        // 뒤로 가기: 검색을 닫고 검색어도 비운다(`닫기` 버튼과 같음)
        rule.runOnIdle { backDispatcher!!.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("식재료 이름 검색").assertDoesNotExist()
        rule.onNodeWithContentDescription("검색").assertIsDisplayed()
        rule.onNodeWithText("라면", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("우리집 냉장고", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun inventory_closeButtonStillClosesSearch() {
        rule.setScaledContent(fontScale) { Inventory(listOf(item(1, 4, "라면"), item(2, 2, "우유"))) }
        rule.onNodeWithContentDescription("검색").performClick()
        rule.onNodeWithContentDescription("식재료 이름 검색").performTextInput("우유")
        button("닫기").assertIsDisplayed().performClick()
        rule.onNodeWithContentDescription("식재료 이름 검색").assertDoesNotExist()
        rule.onNodeWithText("라면", useUnmergedTree = true).assertExists()
    }

    @Test
    fun inventory_restoredSearchDoesNotGrabFocus() {
        val restoration = StateRestorationTester(rule)
        restoration.setContent { Scaled { Inventory(listOf(item(1, 4, "라면"), item(2, 2, "우유"))) } }
        rule.onNodeWithContentDescription("검색").performClick()
        rule.onNodeWithContentDescription("식재료 이름 검색").assertIsFocused().performTextInput("우유")

        // 화면을 돌리거나 다른 탭에 다녀온 것과 같다: 검색칸과 검색어는 남지만 키보드를 갑자기 띄우지 않는다
        restoration.emulateSavedInstanceStateRestore()

        rule.onNodeWithContentDescription("식재료 이름 검색").assertIsDisplayed().assertIsNotFocused().assert(hasText("우유"))
        rule.onNodeWithText("라면", useUnmergedTree = true).assertDoesNotExist()
    }

    // ---------------------------------------------------------------------------------------------
    // 재고: 앱이 되살아난 첫 화면(장소를 아직 못 읽음)에서도 장소 필터가 남는다
    // ---------------------------------------------------------------------------------------------

    @Test
    fun inventory_restoredLocationFilterSurvivesLocationsLoadingLate() {
        var startWithoutLocations = false
        var finishLoading: () -> Unit = {}
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            Scaled {
                // 되살아난 구성에서는 처음에 장소 목록이 비어 있다가 조금 뒤에 읽힌다
                var loaded by remember { mutableStateOf(!startWithoutLocations) }
                finishLoading = { loaded = true }
                Inventory(
                    items = listOf(item(1, 4, "라면"), item(2, 2, "우유")),
                    flatLocations = if (loaded) allLocations else emptyList(),
                )
            }
        }
        rule.onNodeWithText("팬트리").performClick()
        rule.onNodeWithText("팬트리 · 1개", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("우유", useUnmergedTree = true).assertDoesNotExist()

        startWithoutLocations = true
        restoration.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        // 장소를 읽기 전: 칩이 아직 없다
        rule.onNodeWithText("팬트리").assertDoesNotExist()

        rule.runOnIdle { finishLoading() }
        rule.waitForIdle()
        rule.onNodeWithText("팬트리").assertIsDisplayed()
        rule.onNodeWithText("팬트리 · 1개", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("우유", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun inventory_filterOnDeletedLocationIsStillCleared() {
        rule.setScaledContent(fontScale) { Inventory(listOf(item(1, 4, "라면"), item(2, 2, "우유"))) }
        rule.onNodeWithText("팬트리").performClick()
        rule.onNodeWithText("우유", useUnmergedTree = true).assertDoesNotExist()

        // 고른 장소가 지워지면(Phase 110) `전체`로 풀린다
        inventoryLocations = listOf(fridge, cold)
        rule.waitForIdle()
        rule.onNodeWithText("우유", useUnmergedTree = true).assertExists()
    }

    // ---------------------------------------------------------------------------------------------
    // 등록: `등록한 뒤 계속 입력` 뒤에는 이름 칸이 화면 위쪽에 오고 초점을 받는다
    // ---------------------------------------------------------------------------------------------

    @Composable
    private fun AddItem(draft: AddItemDraftState) {
        AddItemScreen(
            householdName = "우리집",
            draft = draft,
            categories = emptyList(),
            flatLocations = listOf(fridge, cold),
            onSubmit = { _, _ -> },
            onGoToInventory = {},
        )
    }

    /** 뷰모델 흉내: `등록한 뒤 계속 입력`을 켠 채 등록에 성공했다(폼을 비우고 횟수를 올림). */
    private fun registerAndKeepAdding(draft: AddItemDraftState) {
        draft.keepAdding = true
        draft.name = "우유"
        assertEquals(false, draft.onSubmitSucceeded())
        assertEquals("", draft.name)
    }

    private fun scrollFormBy(dp: Float) {
        rule.onNode(verticalScroll).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, dp * rule.density.density) }
        rule.waitForIdle()
    }

    private fun nameHeadingOffsetFromFormTop(): Float {
        val formTop = rule.onNode(verticalScroll).getUnclippedBoundsInRoot().top
        return (rule.onNodeWithText("품목명 *", useUnmergedTree = true).getUnclippedBoundsInRoot().top - formTop).value
    }

    @Test
    fun addItem_keepAddingScrollsNameFieldToTopAndFocusesIt() {
        val draft = AddItemDraftState()
        rule.setScaledContent(fontScale) { AddItem(draft) }
        val nameField = rule.onNodeWithContentDescription(InputFieldLabels.ITEM_NAME)
        // 처음 들어왔을 때는 그대로: 맨 위에서 시작하고 초점도 주지 않는다
        nameField.assertIsNotFocused()
        val initialOffset = nameHeadingOffsetFromFormTop()
        assertTrue("이름 칸 위에 다른 구역이 있어야 하는 테스트: $initialOffset", initialOffset > 60f)

        // 맨 아래 등록 버튼까지 내려가 등록했다 → 뷰모델이 폼을 비우고 횟수를 올린다
        scrollFormBy(5_000f)
        rule.runOnIdle { registerAndKeepAdding(draft) }
        rule.waitForIdle()

        // 이름 칸이 화면 위쪽에 오고(폼 위 여백만큼만 띄움) 초점을 받아 바로 적을 수 있다
        nameField.assertIsDisplayed().assertIsFocused()
        val offset = nameHeadingOffsetFromFormTop()
        assertTrue("이름 칸이 화면 위쪽에 오지 않음: $offset", offset in 0f..40f)
        nameField.performTextInput("두부")
        assertEquals("두부", draft.name)
    }

    @Test
    fun addItem_keepAddingDoesNotRefireWhenScreenIsRecreated() {
        val draft = AddItemDraftState()
        val restoration = StateRestorationTester(rule)
        restoration.setContent { Scaled { AddItem(draft) } }
        rule.runOnIdle { registerAndKeepAdding(draft) }
        rule.waitForIdle()
        rule.onNodeWithContentDescription(InputFieldLabels.ITEM_NAME).assertIsFocused()

        // 아래쪽 칸을 적으러 내려간 뒤 다른 탭에 다녀온다(횟수는 뷰모델에 남아 있다)
        scrollFormBy(5_000f)
        val before = nameHeadingOffsetFromFormTop()
        restoration.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        // 다시 이름 칸으로 끌려 올라가지 않고 초점도 다시 주지 않는다
        assertEquals(before, nameHeadingOffsetFromFormTop(), 1f)
        rule.onNodeWithContentDescription(InputFieldLabels.ITEM_NAME).assertIsNotFocused()
    }

    // ---------------------------------------------------------------------------------------------
    // 긴 창의 주 버튼은 아래에 고정
    // ---------------------------------------------------------------------------------------------

    private val menuItems = listOf(item(1, 2, "두부"), item(2, 2, "김치"))

    @Test
    fun conditionSheet_generateButtonIsPinnedBelowScrollingConditions() {
        var generated = 0
        rule.setScaledContent(fontScale) {
            TodayMenuScreen(
                household = HouseholdInfo(id = 1, name = "우리집", role = "OWNER"),
                activeItemCount = menuItems.size,
                recommendations = emptyList(),
                isGenerating = false,
                aiMenuStatus = AiMenuStatus(
                    aiMenuMode = "live", pipelineMode = "single", openaiModel = "m", fallbackModels = emptyList(),
                    apiKeyConfigured = true, daisoMcpEnabled = false, dailyLimit = 3, usedToday = 1, remainingToday = 2,
                ),
                activeItems = menuItems,
                onGenerate = { _, _, _, _, _, _, _, _, _, _, _ -> generated++ },
                onAddMissingToShopping = { _, _, _, _ -> },
            )
        }
        button("조건 변경").performClick()
        rule.onNodeWithText("추천 조건 설정", useUnmergedTree = true).assertIsDisplayed()

        // 내리지 않아도 추천받기 버튼이 보인다(큰 글씨 포함)
        val apply = button(MenuGenerateGate.applyButtonLabel(3, 2))
        apply.assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        val pinnedTop = apply.getUnclippedBoundsInRoot().top
        rule.onNodeWithText(MenuGenerateGate.applyButtonLabel(3, 2), useUnmergedTree = true).assertTextFits()

        // 고급 설정을 펼쳐 조건이 길어져도 버튼은 보이고, 조건은 버튼 위에서만 움직인다
        val advanced = rule.onNode(hasText("고급 설정") and hasClickAction())
        advanced.performScrollTo().performClick()
        rule.waitForIdle()
        val region = rule.onNodeWithText("주변 마트 기준 동네", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        apply.assertIsDisplayed()
        assertTrue(apply.getUnclippedBoundsInRoot().top >= pinnedTop - 1.dp)
        assertTrue(region.getUnclippedBoundsInRoot().bottom <= apply.getUnclippedBoundsInRoot().top)
        // 맨 위 제목까지 다시 올릴 수 있다
        rule.onNodeWithText("추천 조건 설정", useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        apply.performClick()
        assertEquals(1, generated)
        rule.onNodeWithText("추천 조건 설정").assertDoesNotExist()
    }

    @Test
    fun itemEditSheet_saveButtonIsPinnedBelowScrollingFields() {
        rule.setScaledContent(fontScale) {
            ItemEditBottomSheet(
                item = item(7, 2, "우유"),
                categories = emptyList(),
                flatLocations = listOf(fridge, cold),
                onDismiss = {},
                onSave = { _, _ -> },
                onDelete = {},
            )
        }
        // 내리지 않아도 저장 버튼이 보인다(큰 글씨 포함)
        val save = button("수정 내용 저장")
        save.assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        val saveTop = save.getUnclippedBoundsInRoot().top

        // 입력칸 맨 끝(메모·삭제)까지 내려도 저장 버튼은 그 자리, 삭제는 지금처럼 입력칸들 끝에 있다
        val delete = button(ItemDeleteText.BUTTON).performScrollTo().assertIsDisplayed()
        save.assertIsDisplayed()
        assertEquals(saveTop, save.getUnclippedBoundsInRoot().top)
        assertTrue(delete.getUnclippedBoundsInRoot().bottom <= saveTop)
        rule.onNodeWithText("메모 (선택)").performScrollTo().assertIsDisplayed()
        // 맨 위 제목까지 다시 올릴 수 있다
        rule.onNodeWithText("품목 정보 수정", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        save.assertIsDisplayed()
    }

    // ---------------------------------------------------------------------------------------------
    // 오늘 메뉴: 끝난 추천이 한참 올라오지 않으면 결과로 내리려던 것을 푼다
    // ---------------------------------------------------------------------------------------------

    private fun setTodayMenuWaitingForResult(
        recommendations: () -> List<MenuRecommendation>,
        latestCompleted: () -> Long?,
        onConsumed: () -> Unit,
    ) {
        rule.setScaledContent(fontScale) {
            TodayMenuScreen(
                household = HouseholdInfo(id = 1, name = "우리집", role = "OWNER"),
                activeItemCount = 2,
                recommendations = recommendations(),
                isGenerating = false,
                activeItems = menuItems,
                latestCompletedRecommendationId = latestCompleted(),
                onGenerate = { _, _, _, _, _, _, _, _, _, _, _ -> },
                onAddMissingToShopping = { _, _, _, _ -> },
                onLatestCompletedConsumed = onConsumed,
            )
        }
    }

    private fun resultTitleTop(): Float? =
        rule.onAllNodesWithText("두부김치", useUnmergedTree = true).fetchSemanticsNodes()
            .firstOrNull()?.let { it.boundsInRoot.top / rule.density.density }

    @Test
    fun todayMenu_pendingResultScrollExpiresWhenResultNeverShowsUp() {
        var recommendations by mutableStateOf(emptyList<MenuRecommendation>())
        var latestCompleted by mutableStateOf<Long?>(null)
        setTodayMenuWaitingForResult({ recommendations }, { latestCompleted }, { latestCompleted = null })

        // 추천이 끝났다고 알려 왔지만 목록에는 한참 올라오지 않는다
        latestCompleted = 5
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(MenuResultScrollPending.TIMEOUT_MS + 1_000)
        rule.waitForIdle()

        // 한참 뒤에 올라와도 화면이 갑자기 결과로 내려가지 않는다
        recommendations = listOf(recommendation(5))
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        val top = resultTitleTop()
        assertTrue("기다림이 풀리지 않아 결과로 내려감: $top", top == null || top >= 200f)
    }

    @Test
    fun todayMenu_resultArrivingWithinTimeoutStillScrolls() {
        var recommendations by mutableStateOf(emptyList<MenuRecommendation>())
        var latestCompleted by mutableStateOf<Long?>(null)
        setTodayMenuWaitingForResult({ recommendations }, { latestCompleted }, { latestCompleted = null })

        latestCompleted = 5
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        // 목록이 조금 늦게(기다리는 시간 안에) 올라오면 지금처럼 결과 카드까지 내린다
        recommendations = listOf(recommendation(5))
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()

        rule.onNodeWithText("두부김치", useUnmergedTree = true).assertIsDisplayed()
        val top = resultTitleTop()
        assertTrue("결과 카드가 위로 올라오지 않음: $top", top != null && top < 200f)
    }

    // ---------------------------------------------------------------------------------------------
    // 가짜 데이터
    // ---------------------------------------------------------------------------------------------

    @Composable
    private fun Scaled(content: @Composable () -> Unit) {
        val base = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = fontScale)) {
            FridgeTheme(content)
        }
    }

    private fun recommendation(id: Long) = MenuRecommendation(
        id = id, householdId = 1, modelName = "m", resolvedRegion = "서울",
        menus = listOf(menu("두부김치"), menu("김치찌개"), menu("두부조림")),
        createdAt = "2026-12-30T03:00:00Z",
    )

    private fun menu(title: String) = RecommendedMenu(
        title = title,
        summary = "매콤한 $title",
        cookMinutes = 15,
        difficulty = "보통",
        recipeUrl = "https://www.10000recipe.com/recipe/1",
        recipeSource = "만개의레시피",
        usedExpiringItems = emptyList(),
        availableIngredients = emptyList(),
        missingIngredients = emptyList(),
        estimatedMissingCostNearbyKrw = null,
        estimatedMissingCostOnlineKrw = null,
    )

    private fun loc(id: Long, parentId: Long?, name: String, sortOrder: Int) = StorageLocationNode(
        id = id, householdId = 1, parentId = parentId, name = name, storageType = "FRIDGE",
        icon = null, sortOrder = sortOrder, depth = if (parentId == null) 0 else 1, fullPath = name,
    )

    private fun item(id: Long, locationId: Long, name: String) = FoodItem(
        id = id, householdId = 1, locationId = locationId, locationPath = "", name = name, category = "ETC",
        quantity = 1.0, unit = "개", expiryDate = null, expiryType = "USE_BY", dDay = null,
        expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null,
    )
}
