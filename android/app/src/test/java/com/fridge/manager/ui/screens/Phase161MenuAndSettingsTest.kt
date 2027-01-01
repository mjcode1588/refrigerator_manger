package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.model.ActivityLogItem
import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.MissingIngredient
import com.fridge.manager.domain.model.RecommendedMenu
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.components.CategoryManagementBottomSheet
import com.fridge.manager.ui.components.StorageLocationManagementBottomSheet
import com.fridge.manager.ui.main.ActivityUndoEligibility
import com.fridge.manager.ui.main.CookTimeOverCondition
import com.fridge.manager.ui.main.CookedMenuUsage
import com.fridge.manager.ui.main.InsufficientIngredientLabel
import com.fridge.manager.ui.main.LargeFontRowLayout
import com.fridge.manager.ui.main.MenuDishTypeLabel
import com.fridge.manager.ui.main.RowActionLabels
import com.fridge.manager.ui.main.RowIconButtonSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phase 161: 매일 쓰는 화면 ② — 오늘 메뉴 카드(접힌·펼친), 냉장고만 안내 카드, 활동 기록 줄, 보관 장소·분류 관리 시트를
 * 글꼴 1.0·2.0에서 그려 확인한다(3.78절 방식).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase161MenuAndSettingsTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL

        /** 테스트 화면 폭(`w360dp`). 시트·메뉴가 열려 창이 여럿이면 `onRoot()`를 못 쓰므로 고정값으로 본다. */
        private val SCREEN_WIDTH = 360.dp
    }

    @get:Rule
    val rule = createComposeRule()

    private val stacked get() = LargeFontRowLayout.useStackedRow(fontScale)

    private fun SemanticsNodeInteraction.bounds() = getUnclippedBoundsInRoot()

    private fun SemanticsNodeInteraction.assertInsideScreenWidth(): SemanticsNodeInteraction {
        val b = bounds()
        assertTrue("화면 밖: $b", b.left >= 0.dp && b.right <= SCREEN_WIDTH + 0.5.dp)
        return this
    }

    private fun hasClickLabel(label: String) = SemanticsMatcher("onClickLabel '$label'") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 143·149·151·153: 오늘 메뉴 카드
    // ---------------------------------------------------------------------------------------------

    private val menu = RecommendedMenu(
        title = "두부 된장찌개",
        summary = "구수한 된장찌개",
        cookMinutes = 40,
        difficulty = "쉬움",
        recipeUrl = null,
        recipeSource = "웹 레시피",
        usedExpiringItems = listOf("두부"),
        availableIngredients = listOf(
            AvailableIngredient("양파", "1개", matchedItemId = 3, fridgeQuantity = 2.0, fridgeUnit = "개", daysUntilExpiry = 10),
            AvailableIngredient("두부", "1모", matchedItemId = 1, fridgeQuantity = 1.0, fridgeUnit = "모", daysUntilExpiry = 1, insufficient = true),
            AvailableIngredient("애호박", "1/2개", matchedItemId = 2, fridgeQuantity = 1.0, fridgeUnit = "개", daysUntilExpiry = 2),
        ),
        missingIngredients = listOf(MissingIngredient("대파", "1대", "VEGETABLE")),
        reasonLine = "임박 재료 활용 · 두부 D-1, 애호박 D-2",
        dishType = "국물",
    )

    private var toggles = 0
    private val shoppingAdds = mutableListOf<List<String>>()

    private fun setMenuCard(expanded: Boolean) {
        rule.setScaledContent(fontScale) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RecommendedMenuCard(
                    recommendationId = 7,
                    serverMenuIndex = 0,
                    menu = menu,
                    fridgeOnly = false,
                    requestMaxCookMinutes = 30,
                    expanded = expanded,
                    onToggleExpanded = { toggles++ },
                    onOpenUrl = {},
                    onPlayVideo = { _, _ -> },
                    onAddMissingToShopping = { _, _, missing, done ->
                        shoppingAdds += missing.map { it.name }
                        done()
                    },
                    isAddingMissing = false,
                    activeItems = emptyList(),
                    onApplyCookedUsage = { _, _ -> true },
                    isApplyingCookedUsage = false,
                    onRecordCookedOnly = { true },
                )
            }
        }
    }

    @Test
    fun menuCard_foldedShowsReasonDishTypeAndOverTime() {
        setMenuCard(expanded = false)

        rule.onNodeWithText("두부 된장찌개", useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        // Phase 151: 메뉴 종류 라벨(화면 읽기 `메뉴 종류 국물`)
        rule.onNodeWithText("국물", useUnmergedTree = true).assertIsDisplayed().assertTextFits().assertInsideScreenWidth()
        rule.onNodeWithContentDescription(MenuDishTypeLabel.contentDescription("국물"), useUnmergedTree = true).assertExists()
        // Phase 153: 요청 조건(30분)보다 긴 조리 시간
        val summary = "40분(${CookTimeOverCondition.LABEL}) · 보유 재료 3개 · 부족 1개"
        rule.onNodeWithText(summary, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        // Phase 143·149: 이유 줄(서버 `reason_line`), 접힌 카드는 한 줄 — 넘치면 말줄임(…)이고 잘리지 않는다
        rule.onNodeWithText(menu.reasonLine!!, useUnmergedTree = true).assertIsDisplayed().assertSingleLineFitsOrEllipsized()
        // 접힌 카드에는 상세가 없다
        rule.onNodeWithText(CookedMenuUsage.BUTTON_LABEL).assertDoesNotExist()

        rule.onNode(hasClickLabel("펼치기")).assertIsDisplayed().assertInsideScreenWidth().performClick()
        assertEquals(1, toggles)
    }

    @Test
    fun menuCard_expandedIngredientsOrderAndButtons() {
        setMenuCard(expanded = true)

        // Phase 115: 펼치면 이유 줄 전체
        rule.onNodeWithText(menu.reasonLine!!, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        // Phase 143: 임박 재료 먼저(두부 D-1 → 애호박 D-2 → 양파)
        // Phase 269: 평가 버튼이 재료 위로 올라와 카드가 길어졌다 — 하나씩 내리며 재면 모두 화면 아래 끝에 맞춰져
        // 위치가 같게 나오므로, 먼저 다 보이게 내린 뒤 한 번에 잰다
        listOf("두부", "애호박", "양파").forEach { name ->
            rule.onNodeWithText(name, useUnmergedTree = true).performScrollTo().assertIsDisplayed().assertTextFits()
        }
        val order = listOf("두부", "애호박", "양파").map { name ->
            rule.onNodeWithText(name, useUnmergedTree = true).assertIsDisplayed().bounds()
        }
        order.zipWithNext().forEach { (a, b) ->
            assertTrue("재료 순서: $a → $b", b.top > a.top + 0.5.dp || (b.top >= a.top - 0.5.dp && b.left > a.left))
        }
        // Phase 151: 양 부족 가능 — 두부 칩 안에 보이고 잘리지 않음
        rule.onNodeWithText(InsufficientIngredientLabel.LABEL, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            .assertTextFits().assertInsideScreenWidth()
        rule.assertTextsFit("보유 1모", "D-1", "D-2")
        // Phase 161 수정: 큰 글씨면 보유량·D-day·`양 부족 가능`이 이름 아래 줄(이름이 한 글자 폭으로 눌리지 않게)
        val tofu = rule.onNodeWithText("두부", useUnmergedTree = true).bounds()
        val held = rule.onNodeWithText("보유 1모", useUnmergedTree = true).bounds()
        if (stacked) {
            assertTrue("보유량이 이름 아래 줄이어야 함: $tofu / $held", held.top >= tofu.bottom)
        } else {
            assertTrue("보유량이 이름 오른쪽이어야 함: $tofu / $held", held.left >= tofu.right && held.top < tofu.bottom)
        }

        // 장보기 버튼(부족 재료 1개 선택됨)
        val shopping = "부족 재료 1개 장보기에 추가"
        rule.onNode(hasText(shopping) and hasClickAction()).performScrollTo().assertIsDisplayed().assertInsideScreenWidth()
            .assertIsEnabled().performClick()
        assertEquals(listOf(listOf("대파")), shoppingAdds)
        // 담은 재료는 선택이 풀려 버튼이 꺼진다
        rule.onNode(hasText("부족 재료 0개 장보기에 추가") and hasClickAction()).assertIsNotEnabled()

        // Phase 144: `이 메뉴로 요리했어요` → 사용 처리 시트
        rule.onNode(hasText(CookedMenuUsage.BUTTON_LABEL) and hasClickAction()).performScrollTo().assertIsDisplayed()
            .assertInsideScreenWidth().assertIsEnabled()
        rule.assertTextsFit(CookedMenuUsage.BUTTON_LABEL, shopping.replace("1개", "0개"))
        rule.onNode(hasText(CookedMenuUsage.BUTTON_LABEL) and hasClickAction()).performClick()
        rule.onNodeWithText(CookedMenuUsage.title("두부 된장찌개")).assertIsDisplayed()
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 158: 냉장고만 안내 카드 — 큰 글씨면 버튼 위아래
    // ---------------------------------------------------------------------------------------------

    @Test
    fun fridgeOnlyFallbackCard_buttonsVisibleAndStacked() {
        var reselect = 0
        var shopping = 0
        var dismissed = 0
        rule.setScaledContent(fontScale) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                FridgeOnlyFallbackGuideCard(
                    message = "두부·애호박만으로는 메뉴가 없어요.",
                    actionsEnabled = true,
                    onReselectIngredients = { reselect++ },
                    onSwitchToShoppingMode = { shopping++ },
                    onDismiss = { dismissed++ },
                )
            }
        }

        val first = rule.onNode(hasText("식재료 다시 선택") and hasClickAction()).performScrollTo().assertIsDisplayed()
            .assertInsideScreenWidth()
        val second = rule.onNode(hasText("장보기 포함 추천") and hasClickAction()).performScrollTo().assertIsDisplayed()
            .assertInsideScreenWidth()
        val a = first.bounds()
        val b = second.bounds()
        if (stacked) {
            assertTrue("버튼이 위아래여야 함: $a / $b", b.top >= a.bottom)
        } else {
            assertTrue("버튼이 나란히여야 함: $a / $b", b.left >= a.right && b.top < a.bottom)
        }
        rule.assertTextsFit(
            "식재료 다시 선택",
            "장보기 포함 추천",
            "선택한 냉장고 재료만으로는 만들 수 있는 요리를 찾지 못했어요",
            "이번 시도는 오늘의 추천 횟수에서 차감되지 않았어요.",
        )
        first.performClick()
        second.performClick()
        rule.onNodeWithContentDescription("닫기").assertIsDisplayed().assertInsideScreenWidth().performClick()
        assertEquals(listOf(1, 1, 1), listOf(reselect, shopping, dismissed))
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 158: 활동 기록 줄
    // ---------------------------------------------------------------------------------------------

    private fun log(id: Long, action: String, name: String, createdAt: String) = ActivityLogItem(
        id = id,
        actorNickname = "엄마",
        entityType = "ITEM",
        actionType = action,
        summaryName = name,
        createdAt = createdAt,
        householdId = 1,
        entityId = id,
    )

    @Test
    fun activityRows_koreanLabelsUndoAndDateLine() {
        val undone = mutableListOf<Long>()
        val logs = listOf(
            log(1, "RESTORED", "우유", "2026-12-18T01:00:00Z"),
            log(2, "DISCARDED", "두부", "2026-12-17T01:00:00Z"),
            log(3, "DELETED", "양파", "2026-12-16T01:00:00Z"),
            log(4, "SOMETHING_NEW", "대파", "2026-12-15T01:00:00Z"),
            log(5, "CONSUMED", "계란", "2026-12-14T01:00:00Z"),
        )
        rule.setScaledContent(fontScale) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                logs.forEach { item ->
                    ActivityCompactRow(log = item, showUndo = item.id == 5L, onUndo = { undone += item.id })
                }
            }
        }

        // 서버 코드 대신 한국어 라벨
        listOf("되돌림", "폐기", "삭제", "변경", "소비").forEach { label ->
            rule.onNodeWithText(label, useUnmergedTree = true).performScrollTo().assertIsDisplayed().assertTextFits()
        }
        rule.onNodeWithText("SOMETHING_NEW", substring = true).assertDoesNotExist()

        // 큰 글씨면 날짜가 다음 줄, 기본이면 같은 줄 오른쪽
        logs.forEach { item ->
            val text = rule.onNodeWithText("엄마 · ${item.summaryName}", useUnmergedTree = true).performScrollTo()
                .assertIsDisplayed().assertTextFits().bounds()
            val date = rule.onNodeWithText(
                // Phase 221: 줄에는 시각이 들어간 문구가 보인다
                com.fridge.manager.ui.main.ActivityLogDate.labelWithTime(item.createdAt),
                useUnmergedTree = true,
            ).assertIsDisplayed()
                .assertTextFits().assertInsideScreenWidth().bounds()
            if (stacked) {
                assertTrue("날짜가 다음 줄이어야 함: $text / $date", date.top >= text.bottom)
            } else {
                assertTrue("날짜가 같은 줄이어야 함: $text / $date", date.left >= text.right && date.top < text.bottom)
            }
        }

        // 되돌릴 수 있는 줄(계란)에만 `되돌리기`, 48dp 이상
        val undo = rule.onNode(hasText(ActivityUndoEligibility.ACTION_LABEL) and hasClickAction())
        undo.performScrollTo().assertIsDisplayed().assertInsideScreenWidth().assertTouchHeightIsAtLeast48()
        rule.assertTextsFit(ActivityUndoEligibility.ACTION_LABEL)
        undo.performClick()
        assertEquals(listOf(5L), undone)
    }

    private fun SemanticsNodeInteraction.assertTouchHeightIsAtLeast48(): SemanticsNodeInteraction {
        val h = bounds().let { it.bottom - it.top }
        assertTrue("누름 높이 $h < 48dp", h >= 47.5.dp)
        return this
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 158: 보관 장소·분류 관리 시트 — 위/아래 48dp, `⋮` 메뉴
    // ---------------------------------------------------------------------------------------------

    @Test
    fun storageLocationSheet_reorderButtonsAndMoreMenu() {
        val swaps = mutableListOf<Pair<String, String>>()
        val locations = listOf(
            StorageLocationNode(1, 1, null, "냉장고", "FRIDGE", null, 0, 0, "냉장고"),
            StorageLocationNode(2, 1, 1, "냉장실", "FRIDGE", null, 0, 1, "냉장고 > 냉장실"),
            StorageLocationNode(3, 1, null, "냉동고", "FREEZER", null, 1, 0, "냉동고"),
        )
        rule.setScaledContent(fontScale) {
            StorageLocationManagementBottomSheet(
                flatLocations = locations,
                activeItems = emptyList(),
                onDismiss = {},
                onCreateLocation = { _, _, _, _ -> },
                onUpdateLocation = { _, _, _, _, _, _ -> },
                onSwapLocationOrder = { a, b -> swaps += a.name to b.name },
                onDeleteLocation = { _, _, _, _ -> },
            )
        }

        rule.onNodeWithText("보관 장소 설정").assertIsDisplayed()
        rule.assertTextsFit("냉장고", "냉장실", "냉동고")
        val up = rule.onNodeWithContentDescription(RowActionLabels.moveUp("냉장고"))
        val down = rule.onNodeWithContentDescription(RowActionLabels.moveDown("냉장고"))
        listOf(up, down).forEach {
            it.assertIsDisplayed().assertInsideScreenWidth().assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp)
        }
        up.assertIsNotEnabled()
        down.assertIsEnabled().performClick()
        assertEquals(listOf("냉장고" to "냉동고"), swaps)

        val more = rule.onNodeWithContentDescription(RowIconButtonSize.moreLabel("냉장실"))
        more.assertIsDisplayed().assertInsideScreenWidth().assertTouchWidthIsEqualTo(48.dp).assertHasClickAction()
            .performClick()
        listOf(
            RowActionLabels.addChild("냉장실"),
            RowActionLabels.edit("냉장실"),
            RowActionLabels.deleteLocation("냉장실", canDelete = true),
        ).forEach { description ->
            rule.onNode(hasContentDescription(description) and hasClickAction()).assertIsDisplayed()
                .assertInsideScreenWidth().assertIsEnabled()
        }
        rule.assertTextsFit(RowIconButtonSize.MENU_ADD_CHILD, RowIconButtonSize.MENU_EDIT, RowIconButtonSize.MENU_DELETE)
    }

    @Test
    fun categorySheet_reorderButtonsAndMoreMenu() {
        val swaps = mutableListOf<Pair<String, String>>()
        val categories = listOf(
            HouseholdCategory(1, 1, "VEG", "채소", null, null, 0, isDefault = true),
            HouseholdCategory(2, 1, "SNACK_HOME", "우리집 간식", null, null, 1, isDefault = false),
        )
        rule.setScaledContent(fontScale) {
            CategoryManagementBottomSheet(
                categories = categories,
                onDismiss = {},
                onCreateCategory = { _, _, _ -> },
                onUpdateCategory = { _, _, _, _ -> },
                onSwapOrder = { a, b -> swaps += a.name to b.name },
                onDeleteCategory = { _, _ -> },
            )
        }

        rule.onNodeWithText("카테고리 관리").assertIsDisplayed()
        rule.assertTextsFit("채소", "우리집 간식", "기본 카테고리", "사용자 추가")
        val up = rule.onNodeWithContentDescription(RowActionLabels.moveUp("우리집 간식"))
        val down = rule.onNodeWithContentDescription(RowActionLabels.moveDown("우리집 간식"))
        listOf(up, down).forEach {
            it.assertIsDisplayed().assertInsideScreenWidth().assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp)
        }
        down.assertIsNotEnabled()
        up.assertIsEnabled().performClick()
        assertEquals(listOf("우리집 간식" to "채소"), swaps)

        rule.onNodeWithContentDescription(RowIconButtonSize.moreLabel("우리집 간식")).assertIsDisplayed()
            .assertInsideScreenWidth().assertTouchWidthIsEqualTo(48.dp).performClick()
        listOf(RowActionLabels.edit("우리집 간식"), RowActionLabels.delete("우리집 간식")).forEach { description ->
            rule.onNode(hasContentDescription(description) and hasClickAction()).assertIsDisplayed()
                .assertInsideScreenWidth().assertIsEnabled()
        }
        rule.assertTextsFit(RowIconButtonSize.MENU_EDIT, RowIconButtonSize.MENU_DELETE)
    }
}
