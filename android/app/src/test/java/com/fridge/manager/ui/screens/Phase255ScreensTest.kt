package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.ShoppingItem
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.main.AddItemDraftState
import com.fridge.manager.ui.main.InputFieldLabels
import com.fridge.manager.ui.main.SaveKeys
import com.fridge.manager.ui.main.SaveRequestUiState
import com.fridge.manager.ui.main.SaveResult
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
 * Phase 255: 조건을 바꾸면 재고 목록이 맨 위에서 시작하는지(탭 복귀에는 보던 자리 그대로), 장보기 추가 뒤 기다림이
 * 사용자 조작·체크 해제에 끼어들지 않는지, 낮은 화면(가로)에서는 고정 구역이 목록과 함께 움직이는지,
 * 이어서 등록의 초점이 탭에 들어올 때 갑자기 뜨지 않는지, 되살린 필터가 가구 id 가 늦게 와도 남는지를
 * 글꼴 1.0·2.0 에서 실제로 그려 확인한다.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase255ScreensTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL

        /** 가로로 돌린 전화기(높이 360dp) */
        const val LANDSCAPE = "w740dp-h360dp"

        /** 작은 세로 화면(높이 640dp) */
        const val SMALL_PORTRAIT = "w360dp-h640dp"
    }

    @get:Rule
    val rule = createComposeRule()

    private val isCheckbox = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)
    private val verticalScroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

    @Composable
    private fun Scaled(content: @Composable () -> Unit) {
        val base = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = fontScale)) {
            FridgeTheme(content)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 재고: 조건이 바뀌면 맨 위에서 시작
    // ---------------------------------------------------------------------------------------------

    private val fridge = loc(1, null, "주방 냉장고", 0)
    private val cold = loc(2, 1, "냉장실", 0)
    private val pantry = loc(4, null, "팬트리", 1)
    private val allLocations = listOf(fridge, cold, pantry)

    private var householdId by mutableStateOf<Long?>(1L)
    private var inventoryLocations by mutableStateOf(allLocations)
    private var expiringOnlyInitial by mutableStateOf(false)
    private var expiringOpenRequest by mutableStateOf(0)

    @Composable
    private fun Inventory(items: List<FoodItem>) {
        InventoryScreen(
            households = listOf(HouseholdInfo(1, "우리집 냉장고", "OWNER"), HouseholdInfo(2, "부모님 댁", "MEMBER")),
            currentHouseholdId = householdId,
            categories = emptyList(),
            locationsTree = if (inventoryLocations.isEmpty()) emptyList() else listOf(fridge.copy(children = listOf(cold)), pantry),
            flatLocations = inventoryLocations,
            items = items,
            expiringOnlyInitial = expiringOnlyInitial,
            expiringOpenRequest = expiringOpenRequest,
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

    private fun num(n: Long) = n.toString().padStart(2, '0')

    /** 냉장실 30개(냉장01~30) + 팬트리 40개(품목01~40). 이름순이라 01 이 맨 앞, 품목40 이 맨 끝이다. */
    private fun coldAndPantryItems(state: ExpiryState = ExpiryState.NONE) =
        (1L..30L).map { item(it, 2, "냉장${num(it)}", state) } + (1L..40L).map { item(100 + it, 4, "품목${num(it)}", state) }

    private fun row(name: String) = rule.onNodeWithText(name, useUnmergedTree = true)

    private fun scrollInventoryToLastRow() {
        rule.inventoryList().performScrollToNode(hasText("품목40"))
        row("품목40").assertIsDisplayed()
        row("냉장01").assertDoesNotExist()
    }

    @Test
    fun inventory_zoneChipChangeStartsFilteredListAtTop() {
        rule.setScaledContent(fontScale) { Inventory(coldAndPantryItems()) }
        scrollInventoryToLastRow()

        // 아래쪽을 보다가 고정된 칩으로 장소를 바꾼다 → 걸러진 결과의 첫 줄부터 보인다
        rule.onNodeWithText("주방 냉장고").performClick()
        rule.waitForIdle()
        row("냉장01").assertIsDisplayed()
        row("품목40").assertDoesNotExist()

        // 다시 아래로 내려 `전체`로 돌아가도 맨 위에서 시작한다
        rule.inventoryList().performScrollToNode(hasText("냉장30"))
        row("냉장01").assertDoesNotExist()
        rule.onNodeWithText("주방 냉장고").performClick()
        rule.waitForIdle()
        row("냉장01").assertIsDisplayed()
    }

    @Test
    fun inventory_typingSearchStartsResultsAtTop() {
        rule.setScaledContent(fontScale) { Inventory(coldAndPantryItems()) }
        scrollInventoryToLastRow()

        rule.onNodeWithContentDescription("검색").performClick()
        rule.onNodeWithContentDescription("식재료 이름 검색").performTextInput("품목")
        rule.waitForIdle()

        // 결과(품목01~40)의 첫 줄부터 보인다
        row("품목01").assertIsDisplayed()
        row("품목40").assertDoesNotExist()
    }

    @Test
    fun inventory_tabReturnKeepsScrollPosition() {
        val restoration = StateRestorationTester(rule)
        restoration.setContent { Scaled { Inventory(coldAndPantryItems()) } }
        rule.onNodeWithText("팬트리").performClick()
        rule.waitForIdle()
        rule.inventoryList().performScrollToNode(hasText("품목40"))
        row("품목40").assertIsDisplayed()
        row("품목01").assertDoesNotExist()

        // 다른 탭에 다녀오거나 화면을 돌린 것과 같다: 조건이 그대로라 보던 자리도 그대로다
        restoration.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        row("품목40").assertIsDisplayed()
        row("품목01").assertDoesNotExist()
        row("냉장01").assertDoesNotExist()
    }

    @Test
    fun inventory_expiryNotificationOpensAtTopEvenWithRestoredScroll() {
        val restoration = StateRestorationTester(rule)
        restoration.setContent { Scaled { Inventory(coldAndPantryItems(ExpiryState.EXPIRING_SOON)) } }
        scrollInventoryToLastRow()

        // 알림을 눌러 `임박`으로 열렸다(화면이 다시 만들어지며 보던 자리가 되살아남) → 조건이 바뀌었으니 맨 위
        expiringOnlyInitial = true
        expiringOpenRequest = 1
        restoration.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        row("냉장01").assertIsDisplayed()
        row("품목40").assertDoesNotExist()
    }

    // ---------------------------------------------------------------------------------------------
    // 재고: 앱이 되살아난 첫 화면에 가구 id 가 없어도 되살린 필터가 남는다
    // ---------------------------------------------------------------------------------------------

    @Test
    fun inventory_restoredFiltersSurviveHouseholdIdArrivingLate() {
        val restoration = StateRestorationTester(rule)
        restoration.setContent { Scaled { Inventory(listOf(item(1, 4, "라면"), item(2, 2, "우유"), item(3, 4, "과자"))) } }
        rule.onNodeWithText("팬트리").performClick()
        rule.onNodeWithContentDescription("검색").performClick()
        rule.onNodeWithContentDescription("식재료 이름 검색").performTextInput("라면")
        rule.waitForIdle()
        row("과자").assertDoesNotExist()
        row("우유").assertDoesNotExist()

        // 앱이 종료됐다 되살아남: 첫 화면에는 가구도 장소도 아직 없다
        householdId = null
        inventoryLocations = emptyList()
        restoration.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        // 조금 뒤 같은 가구로 정해지고 장소를 읽는다 → 장소 필터와 검색어가 그대로다
        householdId = 1L
        inventoryLocations = allLocations
        rule.waitForIdle()
        rule.onNodeWithContentDescription("식재료 이름 검색").assertIsDisplayed().assertIsNotFocused()
        rule.onNode(hasText("라면") and SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText)).assertExists()
        rule.onNodeWithText("팬트리 · 1개", useUnmergedTree = true).assertExists()
        row("과자").assertDoesNotExist()
        row("우유").assertDoesNotExist()
    }

    @Test
    fun inventory_switchingHouseholdStillResetsFilters() {
        rule.setScaledContent(fontScale) { Inventory(listOf(item(1, 4, "라면"), item(2, 2, "우유"))) }
        rule.onNodeWithText("팬트리").performClick()
        rule.waitForIdle()
        row("우유").assertDoesNotExist()

        // 다른 가구로 바꾸면 지금처럼 필터가 풀린다
        householdId = 2L
        rule.waitForIdle()
        row("우유").assertExists()
        row("라면").assertExists()
    }

    // ---------------------------------------------------------------------------------------------
    // 낮은 화면(가로): 고정 구역이 목록과 함께 움직인다. 보통 세로 화면: 고정
    // ---------------------------------------------------------------------------------------------

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun inventory_headerScrollsWithListOnShortScreen() {
        rule.setScaledContent(fontScale) { Inventory(coldAndPantryItems()) }
        // 처음에는 제목·검색·칩이 맨 위에 보인다(목록의 첫 칸)
        rule.onNodeWithText("우리집 냉장고", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("검색").assertIsDisplayed()
        // 목록이 화면 높이를 거의 다 쓴다(고정 구역이 차지하지 않음)
        val list = rule.inventoryList().getUnclippedBoundsInRoot()
        assertTrue("목록이 화면 위에서 시작하지 않음: $list", list.top.value < 1f)

        // 내리면 함께 올라가 화면 밖으로 나가고, 품목 줄이 화면을 쓴다
        rule.inventoryList().performScrollToNode(hasText("품목40"))
        row("품목40").assertIsDisplayed()
        rule.onNodeWithText("우리집 냉장고", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithContentDescription("검색").assertDoesNotExist()
        rule.onNodeWithText("팬트리").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun inventory_shortScreenSearchAndFilterStillWork() {
        rule.setScaledContent(fontScale) { Inventory(listOf(item(1, 4, "라면"), item(2, 2, "우유"))) }
        rule.onNodeWithContentDescription("검색").performClick()
        rule.onNodeWithContentDescription("식재료 이름 검색").assertIsFocused().performTextInput("우유")
        rule.waitForIdle()
        row("라면").assertDoesNotExist()
        // 입력칸은 그대로 있고 초점도 남아 있다(목록이 맨 위로 맞춰져도 사라지지 않음)
        rule.onNodeWithContentDescription("식재료 이름 검색").assertIsDisplayed().assertIsFocused()
    }

    @Test
    @Config(qualifiers = SMALL_PORTRAIT)
    fun inventory_headerStaysPinnedOnSmallPortraitScreen() {
        rule.setScaledContent(fontScale) { Inventory(coldAndPantryItems()) }
        val chipTop = rule.onNodeWithText("팬트리").getUnclippedBoundsInRoot().top
        rule.inventoryList().performScrollToNode(hasText("품목40"))
        row("품목40").assertIsDisplayed()

        rule.onNodeWithText("우리집 냉장고", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("검색").assertIsDisplayed()
        assertEquals(chipTop, rule.onNodeWithText("팬트리").assertIsDisplayed().getUnclippedBoundsInRoot().top)
        // 목록은 고정 구역 아래에서 시작한다
        assertTrue(rule.inventoryList().getUnclippedBoundsInRoot().top.value > 60f)
    }

    // ---------------------------------------------------------------------------------------------
    // 장보기
    // ---------------------------------------------------------------------------------------------

    private var shoppingItems by mutableStateOf(emptyList<ShoppingItem>())
    private var saveState by mutableStateOf(SaveRequestUiState.Empty)
    private val created = mutableListOf<String>()
    private var nextToken = 1L

    /** 뷰모델 흉내: 저장 성공 결과를 남긴다(화면이 반영하면 지움). */
    private fun reportSuccess(saveKey: String) {
        val consume: (String, Long) -> Unit = { key, _ -> saveState = saveState.copy(results = saveState.results - key) }
        saveState = SaveRequestUiState(results = mapOf(saveKey to SaveResult(nextToken++, null)), consume = consume)
    }

    /** 뷰모델 흉내: 요청을 보내는 중으로 표시한다(이어서 넣는 줄이 `요청이 사라졌다`고 보고 멈추지 않게). */
    private fun markSaving(saveKey: String) {
        saveState = saveState.copy(inFlight = saveState.inFlight + saveKey)
    }

    private fun setShopping() {
        rule.setScaledContent(fontScale) {
            ShoppingListScreen(
                householdName = "우리집",
                items = shoppingItems,
                categories = emptyList(),
                onRefresh = {},
                // 뷰모델 흉내: 체크를 바로 뒤집는다
                onTogglePurchased = { target ->
                    shoppingItems = shoppingItems.map { if (it.id == target.id) it.copy(isPurchased = !it.isPurchased) else it }
                },
                onCreateItem = { name, _, _, _, _, saveKey ->
                    created += name
                    markSaving(saveKey)
                },
                onUpdateItem = { _, _, _ -> },
                onDeleteItem = {},
                onClearPurchased = {},
                saveState = saveState,
                householdId = 1,
            )
        }
    }

    private val quickAddField get() = rule.onNodeWithContentDescription("장보기 품목 바로 추가")

    private fun shoppingList() = rule.onNode(hasScrollToNodeAction() and verticalScroll)

    private fun check(name: String) = rule.onNode(hasText(name) and isCheckbox)

    /** 살 것 40개 + 구매 완료 5개(목록 맨 아래 구역) */
    private fun longListWithPurchased() =
        (1L..40L).map { shopping(it, "품목${num(it)}") } + (1L..5L).map { shopping(200 + it, "완료$it", purchased = true) }

    /** 바로 추가로 [name]을 넣고 성공 응답 + 목록 갱신까지 받는다(새 품목은 맨 앞). */
    private fun quickAddAndReceive(name: String, id: Long) {
        quickAddField.performTextInput(name)
        quickAddField.performImeAction()
        reportSuccess(SaveKeys.SHOPPING_QUICK_ADD)
        rule.waitForIdle()
        shoppingItems = listOf(shopping(id, name)) + shoppingItems
        rule.waitForIdle()
        check(name).assertIsDisplayed()
    }

    private fun scrollShoppingTo(name: String) {
        shoppingList().performScrollToNode(hasText(name) and isCheckbox)
        check(name).assertIsDisplayed()
    }

    @Test
    fun shopping_uncheckingPurchasedRowRightAfterOwnAddDoesNotJumpToTop() {
        shoppingItems = longListWithPurchased()
        setShopping()
        quickAddAndReceive("새우유", 99)

        // 추가한 바로 뒤(새 행을 기다리는 시간 안) 아래로 내려 완료한 것의 체크를 푼다 → `살 것`으로 돌아온다
        scrollShoppingTo("완료5")
        shoppingItems = shoppingItems.map { if (it.id == 205L) it.copy(isPurchased = false) else it }
        rule.waitForIdle()

        // 목록에 원래 있던 행이라 새 행이 아니다: 맨 위로 끌려 올라가지 않는다
        check("새우유").assertDoesNotExist()
        check("완료4").assertIsDisplayed()
    }

    @Test
    fun shopping_tappingCheckboxRightAfterOwnAddEndsTheWait() {
        shoppingItems = longListWithPurchased()
        setShopping()
        quickAddAndReceive("새우유", 99)

        scrollShoppingTo("완료5")
        check("완료5").performClick()
        rule.waitForIdle()
        assertEquals(false, shoppingItems.first { it.id == 205L }.isPurchased)
        check("새우유").assertDoesNotExist()

        // 행을 눌러 목록을 넘겨받았으니, 그 뒤 다른 가족이 넣은 행에도 올라가지 않는다
        shoppingItems = listOf(shopping(300, "가족이 넣은 것")) + shoppingItems
        rule.waitForIdle()
        check("가족이 넣은 것").assertDoesNotExist()
        check("새우유").assertDoesNotExist()
    }

    @Test
    fun shopping_userScrollRightAfterOwnAddEndsTheWait() {
        shoppingItems = longListWithPurchased()
        setShopping()
        quickAddAndReceive("새우유", 99)

        // 손으로 목록을 올려 본다
        shoppingList().performTouchInput { swipeUp() }
        rule.waitForIdle()
        check("새우유").assertDoesNotExist()

        // 기다리는 시간 안에 새 행이 생겨도(다른 가족의 추가·새로고침) 보던 자리를 지킨다
        shoppingItems = listOf(shopping(300, "가족이 넣은 것")) + shoppingItems
        rule.waitForIdle()
        check("가족이 넣은 것").assertDoesNotExist()
        check("새우유").assertDoesNotExist()
    }

    @Test
    fun shopping_newRowWithinWaitStillScrollsWhenUserDidNotTouchTheList() {
        shoppingItems = longListWithPurchased()
        setShopping()
        // 성공 알림이 목록 갱신보다 먼저 온다: 손대지 않았으면 지금처럼 새 행이 보이게 올린다(원래 목적)
        scrollShoppingTo("완료5")
        quickAddField.performTextInput("새우유")
        quickAddField.performImeAction()
        reportSuccess(SaveKeys.SHOPPING_QUICK_ADD)
        rule.waitForIdle()
        shoppingItems = listOf(shopping(99, "새우유")) + shoppingItems
        rule.waitForIdle()
        check("새우유").assertIsDisplayed()
    }

    @Test
    fun shopping_multiAddQueueLetsUserBrowseAfterFirstRow() {
        shoppingItems = longListWithPurchased()
        setShopping()
        scrollShoppingTo("완료5")

        quickAddField.performTextInput("가지, 나물, 다시마")
        quickAddField.performImeAction()
        rule.waitForIdle()
        assertEquals(listOf("가지"), created)

        // 첫 이름 성공: 방금 넣은 행이 보이게 올린다
        reportSuccess(SaveKeys.SHOPPING_QUICK_ADD)
        rule.waitForIdle()
        shoppingItems = listOf(shopping(301, "가지")) + shoppingItems
        rule.waitForIdle()
        check("가지").assertIsDisplayed()
        assertEquals(listOf("가지", "나물"), created)

        // 줄이 도는 동안 목록을 손으로 둘러본다 → 다음 이름이 들어와도 보던 자리를 지킨다
        shoppingList().performTouchInput { swipeUp() }
        rule.waitForIdle()
        check("가지").assertDoesNotExist()
        reportSuccess(SaveKeys.SHOPPING_QUICK_ADD)
        rule.waitForIdle()
        shoppingItems = listOf(shopping(302, "나물")) + shoppingItems
        rule.waitForIdle()
        assertEquals(listOf("가지", "나물", "다시마"), created)
        check("나물").assertDoesNotExist()
        check("가지").assertDoesNotExist()

        reportSuccess(SaveKeys.SHOPPING_QUICK_ADD)
        rule.waitForIdle()
        shoppingItems = listOf(shopping(303, "다시마")) + shoppingItems
        rule.waitForIdle()
        check("다시마").assertDoesNotExist()

        // 그 뒤 새로 추가하면 다시 방금 넣은 행이 보인다
        quickAddAndReceive("새우유", 99)
    }

    @Test
    fun shopping_multiAddQueueKeepsShowingNewRowsWhenUntouched() {
        shoppingItems = longListWithPurchased()
        setShopping()
        scrollShoppingTo("완료5")

        quickAddField.performTextInput("가지, 나물")
        quickAddField.performImeAction()
        rule.waitForIdle()
        reportSuccess(SaveKeys.SHOPPING_QUICK_ADD)
        rule.waitForIdle()
        shoppingItems = listOf(shopping(301, "가지")) + shoppingItems
        rule.waitForIdle()
        // 손대지 않고 아래로만 옮겨 둔다(화면이 스스로 옮긴 것처럼): 다음 이름이 들어오면 지금처럼 올린다
        shoppingList().performScrollToNode(hasText("완료5") and isCheckbox)
        reportSuccess(SaveKeys.SHOPPING_QUICK_ADD)
        rule.waitForIdle()
        shoppingItems = listOf(shopping(302, "나물")) + shoppingItems
        rule.waitForIdle()
        check("나물").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun shopping_headerScrollsWithListOnShortScreen() {
        shoppingItems = longListWithPurchased()
        setShopping()
        // 처음에는 제목·바로 추가 칸이 맨 위에 보인다(목록의 첫 칸)
        quickAddField.assertIsDisplayed()
        val list = shoppingList().getUnclippedBoundsInRoot()
        assertTrue("목록이 화면 위에서 시작하지 않음: $list", list.top.value < 1f)

        scrollShoppingTo("완료5")
        quickAddField.assertDoesNotExist()
        rule.onNodeWithContentDescription("새로고침").assertDoesNotExist()

        // 맨 위로 돌아가 추가하면 지금처럼 새 행이 보인다
        shoppingList().performScrollToNode(hasText("품목01") and isCheckbox)
        shoppingList().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -10_000f) }
        rule.waitForIdle()
        quickAddAndReceive("새우유", 99)
        quickAddField.assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = SMALL_PORTRAIT)
    fun shopping_headerStaysPinnedOnSmallPortraitScreen() {
        shoppingItems = longListWithPurchased()
        setShopping()
        val fieldTop = quickAddField.getUnclippedBoundsInRoot().top
        scrollShoppingTo("완료5")

        quickAddField.assertIsDisplayed()
        assertEquals(fieldTop, quickAddField.getUnclippedBoundsInRoot().top)
        rule.onNodeWithContentDescription("새로고침").assertIsDisplayed()
        assertTrue(shoppingList().getUnclippedBoundsInRoot().top.value > 60f)
    }

    // ---------------------------------------------------------------------------------------------
    // 등록: 이어서 등록의 초점은 화면이 떠 있는 동안 바뀐 것만 따라간다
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
    }

    private fun nameHeadingOffsetFromFormTop(): Float {
        val formTop = rule.onNode(verticalScroll).getUnclippedBoundsInRoot().top
        return (rule.onNodeWithText("품목명 *", useUnmergedTree = true).getUnclippedBoundsInRoot().top - formTop).value
    }

    @Test
    fun addItem_successWhileOnAnotherTabDoesNotOpenKeyboardOnReturn() {
        val draft = AddItemDraftState()
        var onAddTab by mutableStateOf(true)
        rule.setScaledContent(fontScale) {
            // 탭 화면과 같다: 떠날 때 상태를 저장하고 돌아오면 되살린다
            val holder = rememberSaveableStateHolder()
            if (onAddTab) holder.SaveableStateProvider("add") { AddItem(draft) }
        }
        val initialOffset = nameHeadingOffsetFromFormTop()

        // 등록을 보내고 결과가 오기 전에 다른 탭으로 갔다. 그 사이 등록이 성공해 폼이 비워졌다
        onAddTab = false
        rule.waitForIdle()
        rule.runOnIdle { registerAndKeepAdding(draft) }
        onAddTab = true
        rule.waitForIdle()

        // 탭에 들어오자마자 화면이 내려가거나 키보드가 뜨지 않는다
        rule.onNodeWithContentDescription(InputFieldLabels.ITEM_NAME).assertIsNotFocused()
        assertEquals(initialOffset, nameHeadingOffsetFromFormTop(), 1f)

        // 화면이 떠 있는 동안 등록하면 지금처럼 이름 칸으로 내리고 초점을 준다
        rule.runOnIdle { registerAndKeepAdding(draft) }
        rule.waitForIdle()
        rule.onNodeWithContentDescription(InputFieldLabels.ITEM_NAME).assertIsDisplayed().assertIsFocused()
        assertTrue(nameHeadingOffsetFromFormTop() in 0f..40f)
    }

    @Test
    fun addItem_restoredAfterProcessDeathDoesNotOpenKeyboard() {
        var draft = AddItemDraftState()
        val restoration = StateRestorationTester(rule)
        restoration.setContent { Scaled { AddItem(draft) } }
        val initialOffset = nameHeadingOffsetFromFormTop()
        val first = draft
        rule.runOnIdle { registerAndKeepAdding(first) }
        rule.waitForIdle()
        rule.onNodeWithContentDescription(InputFieldLabels.ITEM_NAME).assertIsFocused()

        // 앱이 종료됐다 되살아남: 입력 상태는 새로 만들어져 횟수가 0 이고, 처리한 횟수(1)만 되살아난다
        draft = AddItemDraftState()
        restoration.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        rule.onNodeWithContentDescription(InputFieldLabels.ITEM_NAME).assertIsNotFocused()

        // 그 뒤 등록하면(횟수 0 → 1, 되살린 처리 횟수와 우연히 같아도) 이름 칸으로 내리고 초점을 준다
        val second = draft
        rule.runOnIdle { registerAndKeepAdding(second) }
        rule.waitForIdle()
        rule.onNodeWithContentDescription(InputFieldLabels.ITEM_NAME).assertIsDisplayed().assertIsFocused()
        assertTrue("처음 위치: $initialOffset", nameHeadingOffsetFromFormTop() in 0f..40f)
    }

    // ---------------------------------------------------------------------------------------------
    // 가짜 데이터
    // ---------------------------------------------------------------------------------------------

    private fun loc(id: Long, parentId: Long?, name: String, sortOrder: Int) = StorageLocationNode(
        id = id, householdId = 1, parentId = parentId, name = name, storageType = "FRIDGE",
        icon = null, sortOrder = sortOrder, depth = if (parentId == null) 0 else 1, fullPath = name,
    )

    private fun item(id: Long, locationId: Long, name: String, state: ExpiryState = ExpiryState.NONE) = FoodItem(
        id = id, householdId = 1, locationId = locationId, locationPath = "", name = name, category = "ETC",
        quantity = 1.0, unit = "개", expiryDate = null, expiryType = "USE_BY", dDay = null,
        expiryState = state, status = "ACTIVE", memo = null,
    )

    private fun shopping(id: Long, name: String, purchased: Boolean = false) = ShoppingItem(
        id = id,
        householdId = 1,
        name = name,
        category = "ETC",
        quantity = 1.0,
        unit = "개",
        memo = null,
        isPurchased = purchased,
        purchasedBy = null,
        purchasedByNickname = null,
        purchasedAt = null,
        createdBy = 1,
        createdAt = "2026-12-17T01:00:00Z",
        updatedAt = "2026-12-17T01:00:00Z",
    )
}
