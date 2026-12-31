package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.SnackbarData
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.MenuPreferences
import com.fridge.manager.domain.model.MonthlyItemStats
import com.fridge.manager.domain.model.RecommendedMenu
import com.fridge.manager.domain.model.ShoppingItem
import com.fridge.manager.ui.components.AppSnackbar
import com.fridge.manager.ui.components.PasswordChangeBottomSheet
import com.fridge.manager.ui.components.TwoActionSnackbarVisuals
import com.fridge.manager.ui.main.AvoidIngredients
import com.fridge.manager.ui.main.AvoidIngredientsState
import com.fridge.manager.ui.main.CookedMenuUsage
import com.fridge.manager.ui.main.CookedRecordOnly
import com.fridge.manager.ui.main.CookedUsageAction
import com.fridge.manager.ui.main.HouseholdMember
import com.fridge.manager.ui.main.HouseholdMemberRules
import com.fridge.manager.ui.main.HouseholdMembersState
import com.fridge.manager.ui.main.MemberActionMessages
import com.fridge.manager.ui.main.MemberConfirmTexts
import com.fridge.manager.ui.main.PasswordChangeRules
import com.fridge.manager.ui.main.PasswordChangeState
import com.fridge.manager.ui.main.PastMonthStatsState
import com.fridge.manager.ui.main.StatsMonthNavigation
import com.fridge.manager.ui.main.UndoFinishPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phase 160: 최근 화면(Phase 144~159)을 JVM(Robolectric)에서 실제로 그려 글꼴 배율 1.0·2.0 모두에서
 * 주요 글자·버튼이 보이고 누를 수 있는지, 버튼이 콜백을 부르는지 확인한다.
 * 화면은 뷰모델·Hilt 없이 상태와 콜백만 넘겨 그린다. 화면 크기는 작은 휴대폰(360×740dp).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase160RecentScreensTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL
    }

    @get:Rule
    val rule = createComposeRule()

    /** 노드가 화면 폭 밖으로 밀려나지 않았는지(창이 하나뿐일 때만 — 시트·메뉴가 열리기 전). */
    private fun SemanticsNodeInteraction.assertInsideScreenWidth(): SemanticsNodeInteraction {
        val rootRight = rule.onRoot().getUnclippedBoundsInRoot().right
        val bounds = getUnclippedBoundsInRoot()
        assertTrue("화면 밖: $bounds (화면 폭 $rootRight)", bounds.left >= 0.dp && bounds.right <= rootRight + 0.5.dp)
        return this
    }

    /** 같은 글자 노드가 모두 잘림·말줄임 없이 그려졌는지(줄바꿈은 허용). */
    private fun assertFits(vararg texts: String) {
        texts.forEach { text ->
            val nodes = rule.onAllNodesWithText(text, useUnmergedTree = true)
            val count = nodes.fetchSemanticsNodes().size
            assertTrue("'$text' 글자가 없음", count > 0)
            repeat(count) { nodes[it].assertTextFits() }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 154·158: 되돌리기 알림(두 버튼)
    // ---------------------------------------------------------------------------------------------

    @Test
    fun undoSnackbar_bothButtonsVisibleAndFire() {
        var secondary = 0
        var performed = 0
        var dismissed = 0
        val data = object : SnackbarData {
            override val visuals = TwoActionSnackbarVisuals(
                message = "우유를 다 먹었어요",
                actionLabel = UndoFinishPolicy.ACTION_LABEL,
                secondaryLabel = UndoFinishPolicy.SHOPPING_LABEL,
                onSecondary = { secondary++ },
            )
            override fun performAction() { performed++ }
            override fun dismiss() { dismissed++ }
        }
        rule.setScaledContent(fontScale) { AppSnackbar(data) }

        rule.onNodeWithText("우유를 다 먹었어요").assertIsDisplayed()
        rule.onNodeWithText(UndoFinishPolicy.SHOPPING_LABEL).assertIsDisplayed().assertInsideScreenWidth().assertHasClickAction().performClick()
        assertEquals(1, secondary)
        assertEquals(1, dismissed)
        rule.onNodeWithText(UndoFinishPolicy.ACTION_LABEL).assertIsDisplayed().assertInsideScreenWidth().assertHasClickAction().performClick()
        assertEquals(1, performed)
        assertFits(UndoFinishPolicy.SHOPPING_LABEL, UndoFinishPolicy.ACTION_LABEL)
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 144·151·153: 요리했어요 시트
    // ---------------------------------------------------------------------------------------------

    @Test
    fun cookedMenuUsageSheet_rowsModesAndButtons() {
        var applied: List<CookedUsageAction>? = null
        var recordOnly = 0
        rule.setScaledContent(fontScale) {
            CookedMenuUsageSheet(
                menu = menu(listOf(ing("계란", 1), ing("양파", 2), ing("소금", null))),
                activeItems = listOf(
                    food(1, "계란", dDay = 1, quantity = 6.0),
                    food(2, "양파", dDay = 5, quantity = 1.0),
                ),
                isApplying = false,
                onDismiss = {},
                onApply = { applied = it },
                canRecordOnly = true,
                onRecordOnly = { recordOnly++ },
            )
        }

        rule.onNodeWithText(CookedMenuUsage.title("된장찌개")).assertIsDisplayed()
        rule.onNodeWithText("계란").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("양파").performScrollTo().assertIsDisplayed()
        // 기본 양념(소금)은 줄이 없다
        assertEquals(0, rule.onAllNodesWithText("소금").fetchSemanticsNodes().size)
        // 줄마다 `다 씀 | 일부 씀`, 수량이 여러 개인 계란은 `일부 씀` + 남은 양
        assertEquals(2, rule.onAllNodesWithText(CookedMenuUsage.ALL_LABEL).fetchSemanticsNodes().size)
        assertEquals(2, rule.onAllNodesWithText(CookedMenuUsage.PARTIAL_LABEL).fetchSemanticsNodes().size)
        rule.onNodeWithText(CookedMenuUsage.REMAINING_LABEL).performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("남은 양 늘리기").assertHasClickAction()

        rule.onNodeWithText(CookedMenuUsage.applyLabel(2)).performScrollTo().assertIsDisplayed()
            .assertIsEnabled().performClick()
        assertEquals(2, applied?.size)
        assertTrue(applied!!.any { it is CookedUsageAction.Remain && it.itemId == 1L })
        assertTrue(applied!!.any { it is CookedUsageAction.Finish && it.itemId == 2L })

        rule.onNodeWithText(CookedRecordOnly.BUTTON_LABEL).performScrollTo().assertIsDisplayed()
            .assertIsEnabled().performClick()
        assertEquals(1, recordOnly)
        assertFits(CookedMenuUsage.ALL_LABEL, CookedMenuUsage.PARTIAL_LABEL, CookedMenuUsage.applyLabel(2), CookedRecordOnly.BUTTON_LABEL)
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 149: 못 먹는 재료 화면
    // ---------------------------------------------------------------------------------------------

    @Test
    fun avoidIngredientsScreen_addChipUpdatesCounterAndEnablesSave() {
        var saved: List<String>? = null
        rule.setScaledContent(fontScale) {
            AvoidIngredientsScreen(
                householdId = 1,
                state = AvoidIngredientsState(householdId = 1, saved = MenuPreferences(listOf("새우"), null)),
                onLoad = {},
                onSave = { saved = it },
                onClearError = {},
                onClose = {},
            )
        }

        rule.onNodeWithText(AvoidIngredients.TITLE).assertIsDisplayed()
        rule.onNodeWithText("1 / 20개").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("저장").assertIsDisplayed().assertIsNotEnabled()

        rule.onNode(hasSetTextAction()).performScrollTo().performTextInput("오이")
        rule.onNode(hasText("추가") and hasClickAction()).assertIsDisplayed().assertIsEnabled().performClick()

        rule.onNodeWithContentDescription("오이 지우기", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("2 / 20개").performScrollTo().assertIsDisplayed()
        // 예시 칩도 눌러서 추가된다
        rule.onNode(hasText("땅콩") and hasClickAction()).performScrollTo().performClick()
        rule.onNodeWithText("3 / 20개").performScrollTo().assertIsDisplayed()

        rule.onNodeWithText("저장").assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(listOf("새우", "오이", "땅콩"), saved)
        assertFits("저장", "추가", "오이", "3 / 20개")
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 156: 가족 구성원 화면
    // ---------------------------------------------------------------------------------------------

    private val members = listOf(
        HouseholdMember(userId = 1, nickname = "엄마", role = "OWNER"),
        HouseholdMember(userId = 2, nickname = "아빠", role = "MEMBER"),
    )

    @Test
    fun householdMembers_ownerSeesMenuOnOthersAndCanRemove() {
        var removed: Long? = null
        rule.setScaledContent(fontScale) {
            HouseholdMembersScreen(
                householdId = 1,
                householdName = "우리집",
                state = HouseholdMembersState(householdId = 1, members = members, myUserId = 1),
                onLoad = {},
                onTransferOwner = {},
                onRemove = { removed = it },
                onLeave = {},
                onClearError = {},
                onOpenInvite = {},
                onClose = {},
            )
        }

        rule.onNodeWithText(HouseholdMemberRules.headerText("우리집", 2)).assertIsDisplayed()
        rule.onNodeWithText("엄마 (나)").assertIsDisplayed()
        rule.onNodeWithText("아빠").assertIsDisplayed()
        rule.onNodeWithContentDescription("엄마 관리").assertDoesNotExist()
        rule.onNodeWithText(HouseholdMemberRules.INVITE_BUTTON).performScrollTo().assertIsDisplayed().assertHasClickAction()

        rule.onNodeWithContentDescription("아빠 관리").assertIsDisplayed().assertInsideScreenWidth().assertHasClickAction().performClick()
        rule.onNodeWithText(HouseholdMemberRules.MENU_TRANSFER).assertIsDisplayed()
        rule.onNodeWithText(HouseholdMemberRules.MENU_REMOVE).assertIsDisplayed().performClick()
        rule.onNodeWithText(MemberConfirmTexts.remove("아빠")).assertIsDisplayed()
        rule.onNodeWithText(MemberConfirmTexts.confirmLabel(com.fridge.manager.ui.main.MemberAction.REMOVE))
            .assertIsDisplayed().performClick()
        assertEquals(2L, removed)
        assertFits(HouseholdMemberRules.INVITE_BUTTON, HouseholdMemberRules.LEAVE_BUTTON, "엄마 (나)", "아빠")
    }

    @Test
    fun householdMembers_ownerLeaveShowsLastOwnerNotice() {
        var left = 0
        rule.setScaledContent(fontScale) {
            HouseholdMembersScreen(
                householdId = 1,
                householdName = "우리집",
                state = HouseholdMembersState(householdId = 1, members = members, myUserId = 1),
                onLoad = {},
                onTransferOwner = {},
                onRemove = {},
                onLeave = { left++ },
                onClearError = {},
                onOpenInvite = {},
                onClose = {},
            )
        }
        rule.onNodeWithText(HouseholdMemberRules.LEAVE_BUTTON).performScrollTo().assertIsDisplayed().performClick()
        rule.onNodeWithText(MemberActionMessages.LAST_OWNER_CANNOT_LEAVE).assertIsDisplayed()
        assertEquals(0, left)
    }

    @Test
    fun householdMembers_memberSeesNoMenuAndCanLeave() {
        var left = 0
        rule.setScaledContent(fontScale) {
            HouseholdMembersScreen(
                householdId = 1,
                householdName = "우리집",
                state = HouseholdMembersState(householdId = 1, members = members, myUserId = 2),
                onLoad = {},
                onTransferOwner = {},
                onRemove = {},
                onLeave = { left++ },
                onClearError = {},
                onOpenInvite = {},
                onClose = {},
            )
        }

        rule.onNodeWithText("아빠 (나)").assertIsDisplayed()
        rule.onNode(hasContentDescription("엄마 관리")).assertDoesNotExist()
        rule.onNode(hasContentDescription("아빠 관리")).assertDoesNotExist()
        rule.onNodeWithText(HouseholdMemberRules.INVITE_BUTTON).assertDoesNotExist()

        rule.onNodeWithText(HouseholdMemberRules.LEAVE_BUTTON).performScrollTo().assertIsDisplayed()
            .assertHasClickAction().performClick()
        rule.onNodeWithText(MemberConfirmTexts.LEAVE).assertIsDisplayed()
        rule.onNodeWithText(MemberConfirmTexts.confirmLabel(com.fridge.manager.ui.main.MemberAction.LEAVE))
            .assertIsDisplayed().performClick()
        assertEquals(1, left)
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 156: 비밀번호 바꾸기 시트
    // ---------------------------------------------------------------------------------------------

    @Test
    fun passwordChangeSheet_fieldsAndButtons() {
        val changes = mutableListOf<Triple<String?, String?, String?>>()
        var submitted = 0
        var dismissed = 0
        rule.setScaledContent(fontScale) {
            PasswordChangeBottomSheet(
                state = PasswordChangeState(isOpen = true, current = "oldpass1", newPassword = "newpass12", confirm = "newpass12"),
                onChange = { c, n, f -> changes += Triple(c, n, f) },
                onSubmit = { submitted++ },
                onDismiss = { dismissed++ },
            )
        }

        rule.onNodeWithText(PasswordChangeRules.CURRENT_LABEL).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(PasswordChangeRules.NEW_LABEL).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(PasswordChangeRules.NEW_HELPER, useUnmergedTree = true).assertExists()
        rule.onNodeWithText(PasswordChangeRules.CONFIRM_LABEL).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(PasswordChangeRules.CAPTION).performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("${PasswordChangeRules.CURRENT_LABEL} 보기").assertHasClickAction()

        rule.onNodeWithText(PasswordChangeRules.CURRENT_LABEL).performTextInput("x")
        assertTrue(changes.isNotEmpty() && changes.last().first != null && changes.last().second == null)

        rule.onNode(hasText(PasswordChangeRules.TITLE) and hasClickAction()).performScrollTo().assertIsDisplayed()
            .assertIsEnabled().performClick()
        assertEquals(1, submitted)
        rule.onNode(hasText("취소") and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, dismissed)
        assertFits(PasswordChangeRules.TITLE, PasswordChangeRules.CAPTION)
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 158: 먹은 양 빠른 선택 칩
    // ---------------------------------------------------------------------------------------------

    @Test
    fun consumePresetChips_visibleAndApply() {
        var recorded: Double? = null
        rule.setScaledContent(fontScale) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PartialConsumeInlineCard(
                    stateKey = 1L,
                    totalQuantity = 3.0,
                    unit = "개",
                    onRecordRemaining = { remaining, _ -> recorded = remaining },
                )
            }
        }

        listOf("1/4", "반", "1개 다", "전체 1/4", "전체 절반", "전체 3/4", "전부 먹음").forEach { title ->
            rule.onNode(hasText(title) and hasClickAction()).performScrollTo().assertIsDisplayed()
        }
        rule.onNode(hasText("반") and hasClickAction()).performScrollTo().performClick()
        rule.onNodeWithText("남은 양 기록").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(2.5, recorded!!, 0.0001)
        // Phase 158: 칩 제목·부제는 두 줄까지 — 말줄임 없이 다 보여야 한다
        assertFits("1/4", "반", "1개 다", "2.5개 남음", "전체 3/4", "25% 남음", "전부 먹음", "다 먹음", "남은 양 기록")
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 155: 월간 리포트 달 이동
    // ---------------------------------------------------------------------------------------------

    @Test
    fun monthlyReportCard_nextDisabledAtCurrentMonthAndNavigates() {
        val current = MonthlyItemStats("2026-12", consumedCount = 7, discardedCount = 1, consumptionRatePercent = 88, topDiscardedCategory = null)
        val past = MonthlyItemStats("2026-11", consumedCount = 3, discardedCount = 2, consumptionRatePercent = 60, topDiscardedCategory = null)
        val selections = mutableListOf<String?>()
        var selected by mutableStateOf<String?>(null)
        rule.setScaledContent(fontScale) {
            MonthlyReportCard(
                currentStats = current,
                selectedMonthText = selected,
                onSelectMonth = {
                    selections += it
                    selected = it
                },
                householdId = 1,
                pastMonthStats = PastMonthStatsState.Loaded(1, "2026-11", past),
                onLoadPastMonthStats = { _, _ -> },
            )
        }

        rule.onNodeWithText(StatsMonthNavigation.title("2026-12")).assertIsDisplayed()
        rule.onNodeWithText("7건").assertIsDisplayed()
        rule.onNodeWithContentDescription(StatsMonthNavigation.NEXT_DESCRIPTION).assertIsDisplayed().assertInsideScreenWidth()
            .assertIsNotEnabled()
        rule.onNodeWithContentDescription(StatsMonthNavigation.PREV_DESCRIPTION).assertIsDisplayed().assertInsideScreenWidth()
            .assertIsEnabled()
            .performClick()
        assertEquals(listOf<String?>("2026-11"), selections)

        rule.onNodeWithText(StatsMonthNavigation.title("2026-11")).assertIsDisplayed()
        rule.onNodeWithText("3건").assertIsDisplayed()
        rule.onNodeWithContentDescription(StatsMonthNavigation.NEXT_DESCRIPTION).assertIsEnabled().performClick()
        assertEquals(listOf("2026-11", null), selections)
        rule.onNodeWithContentDescription(StatsMonthNavigation.NEXT_DESCRIPTION).assertIsNotEnabled()
        assertFits(StatsMonthNavigation.PREV_LABEL, StatsMonthNavigation.NEXT_LABEL, StatsMonthNavigation.title("2026-12"))
    }


    // ---------------------------------------------------------------------------------------------
    // Phase 159: 장보기 목록 행
    // ---------------------------------------------------------------------------------------------

    @Test
    fun shoppingList_rowsIndividuallyPresentAndTappable() {
        val items = listOf(
            shopping(1, "우유", purchased = false),
            shopping(2, "두부", purchased = false),
            shopping(3, "대파", purchased = false),
            shopping(4, "계란", purchased = true),
            shopping(5, "사과", purchased = true),
        )
        val toggled = mutableListOf<Long>()
        rule.setScaledContent(fontScale) {
            ShoppingListScreen(
                householdName = "우리집",
                items = items,
                categories = emptyList(),
                onRefresh = {},
                onTogglePurchased = { toggled += it.id },
                onCreateItem = { _, _, _, _, _, _ -> },
                onUpdateItem = { _, _, _ -> },
                onDeleteItem = {},
                onClearPurchased = {},
            )
        }

        val list = rule.onNode(hasScrollToNodeAction())
        val isCheckbox = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)
        items.forEach { item ->
            val row = hasText(item.name) and isCheckbox
            list.performScrollToNode(row)
            // 행마다 따로 한 칸: 체크(행 전체)·수정·삭제가 각각 보이고 누를 수 있다
            rule.onNode(row).assertIsDisplayed().assertHasClickAction()
            rule.onNodeWithContentDescription("${item.name} 수정").assertIsDisplayed().assertInsideScreenWidth().assertHasClickAction()
            rule.onNodeWithContentDescription("${item.name} 삭제").assertIsDisplayed().assertInsideScreenWidth().assertHasClickAction()
        }
        list.performScrollToNode(hasText("우유") and isCheckbox)
        rule.onNode(hasText("우유") and isCheckbox).performClick()
        assertEquals(listOf(1L), toggled)

        list.performScrollToNode(hasText("냉장고에 넣기"))
        rule.onNodeWithText("구매 완료 2").assertIsDisplayed()
        rule.onNode(hasText("냉장고에 넣기") and hasClickAction()).assertIsDisplayed()
        assertFits("냉장고에 넣기", "구매 완료 2")
        // Phase 248: 제목과 바로 추가 칸이 목록 밖에 고정돼 목록이 보이는 높이가 줄었다 — 큰 글씨에서는 아래 행을
        // 화면에 올린 뒤 확인한다(지연 목록은 보이는 행만 만든다)
        listOf("계란", "사과").forEach { name ->
            list.performScrollToNode(hasText(name) and isCheckbox)
            assertFits(name)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 가짜 데이터
    // ---------------------------------------------------------------------------------------------

    private fun ing(name: String, matchedId: Long?) = AvailableIngredient(
        name = name,
        requiredAmount = "1개",
        matchedItemId = matchedId,
        fridgeQuantity = null,
        fridgeUnit = null,
        daysUntilExpiry = null,
    )

    private fun menu(available: List<AvailableIngredient>) = RecommendedMenu(
        title = "된장찌개",
        summary = "",
        cookMinutes = 20,
        difficulty = "쉬움",
        recipeUrl = null,
        recipeSource = "웹 레시피",
        usedExpiringItems = emptyList(),
        availableIngredients = available,
        missingIngredients = emptyList(),
        estimatedMissingCostNearbyKrw = null,
        estimatedMissingCostOnlineKrw = null,
    )

    private fun food(id: Long, name: String, dDay: Int?, quantity: Double) = FoodItem(
        id = id,
        householdId = 1,
        locationId = 1,
        locationPath = "냉장고 > 냉장실",
        name = name,
        category = "ETC",
        quantity = quantity,
        unit = "개",
        expiryDate = null,
        expiryType = "NONE",
        dDay = dDay,
        expiryState = ExpiryState.NONE,
        status = "ACTIVE",
        memo = null,
    )

    private fun shopping(id: Long, name: String, purchased: Boolean) = ShoppingItem(
        id = id,
        householdId = 1,
        name = name,
        category = "ETC",
        quantity = 1.0,
        unit = "개",
        memo = null,
        isPurchased = purchased,
        purchasedBy = if (purchased) 1 else null,
        purchasedByNickname = if (purchased) "엄마" else null,
        purchasedAt = if (purchased) "2026-12-18T01:00:00Z" else null,
        createdBy = 1,
        createdAt = "2026-12-17T01:00:00Z",
        updatedAt = "2026-12-17T01:00:00Z",
    )
}
