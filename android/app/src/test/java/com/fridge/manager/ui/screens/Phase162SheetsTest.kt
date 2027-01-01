package com.fridge.manager.ui.screens

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.fridge.manager.core.network.MoveShoppingItemEntryDto
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.ShoppingItem
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.components.AiItemImportSection
import com.fridge.manager.ui.main.AddItemDraftState
import com.fridge.manager.ui.main.AiAnswerClipboard
import com.fridge.manager.ui.main.AvoidIngredientsConditionLine
import com.fridge.manager.ui.main.ExpiringStrip
import com.fridge.manager.ui.main.ExpiryDatePicker
import com.fridge.manager.ui.main.MenuConditionDefaults
import com.fridge.manager.ui.main.MenuStyleChips
import com.fridge.manager.ui.main.MenuGenerateGate
import com.fridge.manager.ui.main.PurchasedMoveSheet
import com.fridge.manager.ui.main.SavedMenuConditions
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phase 162: 나머지 화면 ② — 장보기 → 냉장고 시트(품목별 장소·유통기한·`N개 냉장고에 넣기`), 오늘 메뉴 추천 조건 창
 * (저장 조건·`고급 설정` 접기·못 먹는 재료 줄·임박 재료 띠·`이 조건으로 추천받기 (오늘 N회 남음)`),
 * AI로 등록(`AI 답을 찾았어요` 카드·붙여넣기 안내)을 글꼴 1.0·2.0에서 그려 확인한다(3.78절 방식).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase162SheetsTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL

        private val SCREEN_WIDTH = 360.dp
    }

    @get:Rule
    val rule = createComposeRule()

    private fun SemanticsNodeInteraction.assertInsideScreenWidth(): SemanticsNodeInteraction {
        val b = getUnclippedBoundsInRoot()
        assertTrue("화면 밖: $b", b.left >= 0.dp && b.right <= SCREEN_WIDTH + 0.5.dp)
        return this
    }

    private fun button(label: String) = rule.onNode(hasText(label) and hasClickAction())

    private val today: String get() = LocalDate.now(CalculateDDayUseCase.KST_ZONE).toString()

    // ---------------------------------------------------------------------------------------------
    // 장보기 → 냉장고 시트 (Phase 144·155)
    // ---------------------------------------------------------------------------------------------

    private val moveLocations = listOf(
        StorageLocationNode(2, 1, 1, "냉장실", "FRIDGE", null, 0, 1, "냉장고 > 냉장실"),
        StorageLocationNode(3, 1, 1, "냉동실", "FREEZER", null, 1, 1, "냉장고 > 냉동실"),
    )

    @Test
    fun moveSheet_perItemLocationExpiryAndConfirmPayload() {
        val sent = mutableListOf<List<MoveShoppingItemEntryDto>>()
        rule.setScaledContent(fontScale) {
            MovePurchasedToInventoryBottomSheet(
                purchasedItems = listOf(shopping(1, "우유"), shopping(2, "계란")),
                flatLocations = moveLocations,
                activeItems = emptyList(),
                isMoving = false,
                registrationRecords = emptyList(),
                onDismiss = {},
                onConfirm = { entries, _ -> sent += entries },
            )
        }

        rule.onNodeWithText(PurchasedMoveSheet.title(2), useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        rule.assertTextsFit(PurchasedMoveSheet.CAPTION)
        rule.onNodeWithText("우유 · 1개", useUnmergedTree = true).assertSingleLineFitsOrEllipsized()

        // 품목별 장소 버튼(기본은 첫 장소) → 드롭다운에서 냉동실
        val milkLocation = rule.onNodeWithContentDescription("우유 보관 장소 냉장실")
        milkLocation.assertIsDisplayed().assertInsideScreenWidth()
        rule.onNodeWithContentDescription("계란 보관 장소 냉장실").assertIsDisplayed().assertInsideScreenWidth()
        milkLocation.performClick()
        rule.onNode(hasText("냉장고 > 냉동실") and hasClickAction()).assertIsDisplayed().assertInsideScreenWidth()
            .performClick()
        rule.onNodeWithContentDescription("우유 보관 장소 냉동실").assertIsDisplayed().assertInsideScreenWidth()
        rule.onNodeWithText("냉동실", useUnmergedTree = true).assertSingleLineFitsOrEllipsized()

        // 유통기한 버튼(품목마다) → 달력 `확인` → 날짜 표시·지우기 버튼
        val expiryButtons = rule.onAllNodes(hasText(PurchasedMoveSheet.EXPIRY_PLACEHOLDER) and hasClickAction())
        assertEquals(2, expiryButtons.fetchSemanticsNodes().size)
        expiryButtons[0].assertIsDisplayed().assertInsideScreenWidth().performClick()
        button(ExpiryDatePicker.CONFIRM_LABEL).performClick()
        rule.onNodeWithText(today, useUnmergedTree = true).assertIsDisplayed().assertTextFits().assertInsideScreenWidth()
        val clear = rule.onNodeWithContentDescription("우유 유통기한 지우기")
        clear.assertIsDisplayed().assertInsideScreenWidth()
            .assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp)

        // 지운 뒤 다시 선택
        clear.performClick()
        rule.onNodeWithText(today).assertDoesNotExist()
        assertEquals(2, rule.onAllNodes(hasText(PurchasedMoveSheet.EXPIRY_PLACEHOLDER) and hasClickAction()).fetchSemanticsNodes().size)
        rule.onAllNodes(hasText(PurchasedMoveSheet.EXPIRY_PLACEHOLDER) and hasClickAction())[0].performClick()
        button(ExpiryDatePicker.CONFIRM_LABEL).performClick()
        rule.onNodeWithText(today, useUnmergedTree = true).assertIsDisplayed()

        // `2개 냉장고에 넣기` → 품목별 장소·유통기한
        val confirm = button(PurchasedMoveSheet.buttonLabel(2))
        confirm.performScrollTo().assertIsDisplayed().assertIsEnabled().assertInsideScreenWidth()
        rule.onNodeWithText(PurchasedMoveSheet.buttonLabel(2), useUnmergedTree = true).assertTextFits()
        confirm.performClick()
        assertEquals(1, sent.size)
        val byId = sent.single().associateBy { it.shoppingItemId }
        assertEquals(3L, byId.getValue(1).locationId)
        assertEquals(today, byId.getValue(1).expiryDate)
        assertEquals(2L, byId.getValue(2).locationId)
        assertEquals(null, byId.getValue(2).expiryDate)
    }

    // ---------------------------------------------------------------------------------------------
    // 오늘 메뉴 추천 조건 창 (Phase 143·149)
    // ---------------------------------------------------------------------------------------------

    private data class GenerateCall(val servings: Int, val cook: Int?, val expiringFirst: Boolean, val fridgeOnly: Boolean)

    private val menuItems = listOf(
        food(1, "두부", dDay = 1),
        food(2, "우유", dDay = 2),
        food(3, "감자", dDay = 10),
    )

    private fun setTodayMenu(
        onGenerate: (GenerateCall) -> Unit,
        onOpenAvoid: () -> Unit,
        // Phase 235: 저장된 스타일과 추천 요청에 실린 스타일
        savedStyle: String = "",
        onStyle: (String?) -> Unit = {},
    ) {
        rule.setScaledContent(fontScale) {
            TodayMenuScreen(
                household = HouseholdInfo(id = 1, name = "우리집", role = "OWNER"),
                activeItemCount = menuItems.size,
                recommendations = emptyList(),
                isGenerating = false,
                aiMenuStatus = AiMenuStatus(
                    aiMenuMode = "live",
                    pipelineMode = "single",
                    openaiModel = "m",
                    fallbackModels = emptyList(),
                    apiKeyConfigured = true,
                    daisoMcpEnabled = false,
                    dailyLimit = 3,
                    usedToday = 1,
                    remainingToday = 2,
                ),
                activeItems = menuItems,
                // Phase 226: 마지막 인자(이번만 뺄 재료) 추가 · Phase 259: 위도·경도 인자 제거로 9개
                onGenerate = { servings, cook, style, expiring, _, fridgeOnly, _, _ ->
                    onStyle(style)
                    onGenerate(GenerateCall(servings, cook, expiring, fridgeOnly))
                },
                onAddMissingToShopping = { _, _, _, _ -> },
                savedConditions = SavedMenuConditions(
                    householdId = 1,
                    defaults = MenuConditionDefaults(
                        servings = 3, maxCookMinutes = 15, prioritizeExpiring = false, fridgeOnly = true, style = savedStyle,
                    ),
                ),
                avoidIngredientCount = 2,
                onOpenAvoidIngredients = onOpenAvoid,
            )
        }
    }

    @Test
    fun conditionSheet_savedValuesAdvancedFoldAndApplyButton() {
        val calls = mutableListOf<GenerateCall>()
        var avoidOpened = 0
        setTodayMenu(onGenerate = { calls += it }, onOpenAvoid = { avoidOpened++ })

        // 임박 재료 띠(D-3 이내, 임박 순)가 보이고 누를 수 있다
        val stripText = ExpiringStrip.text(ExpiringStrip.select(menuItems))!!
        assertTrue(stripText.contains("두부") && !stripText.contains("감자"))
        rule.onNodeWithText(stripText, useUnmergedTree = true).assertIsDisplayed().assertInsideScreenWidth()
        rule.onNode(hasText(stripText) and hasClickAction()).assertIsDisplayed()

        // 조건 창 열기 — 저장한 조건(3인·15분·임박 우선 끔·냉장고 재료만)
        button("조건 변경").assertIsDisplayed().assertInsideScreenWidth().performClick()
        rule.onNodeWithText("추천 조건 설정", useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        rule.onNode(hasText("3인") and hasClickAction()).assertIsSelected()
        rule.onNode(hasText("15분") and hasClickAction()).assertIsSelected()
        rule.onNode(isToggleable() and hasText("냉장고에 있는 재료로만 추천")).performScrollTo().assertIsOn()
        rule.onNode(isToggleable() and hasText("임박 재료 우선 활용")).performScrollTo().assertIsOff()
        rule.assertTextsFit("냉장고에 있는 재료로만 추천", "임박 재료 우선 활용")

        // 못 먹는 재료 줄
        val avoidLine = AvoidIngredientsConditionLine.text(2)
        assertEquals("못 먹는 재료 2개 적용 중", avoidLine)
        rule.onNode(hasText(avoidLine) and hasClickAction()).performScrollTo().assertIsDisplayed()
            .assertInsideScreenWidth()
        rule.onNodeWithText(avoidLine, useUnmergedTree = true).assertTextFits()

        // 고급 설정: 접혀 있다가 펼치면 AI 엔진 선택, 다시 접힘 (Phase 261: 동네 칸은 없앴다)
        val advanced = rule.onNode(hasText("고급 설정") and hasClickAction())
        advanced.performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("AI 엔진 선택").assertDoesNotExist()
        advanced.performClick()
        rule.onNodeWithText("AI 엔진 선택", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        advanced.performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("AI 엔진 선택").assertDoesNotExist()

        // `이 조건으로 추천받기 (오늘 2회 남음)` → 저장 조건 그대로 추천 시작
        val applyLabel = MenuGenerateGate.applyButtonLabel(3, 2)
        assertEquals("이 조건으로 추천받기 (오늘 2회 남음)", applyLabel)
        val apply = button(applyLabel)
        // Phase 254: 추천받기 버튼은 창 아래에 고정돼 내리지 않아도 보인다(스크롤 안에 있지 않아 `performScrollTo` 를 뺌)
        apply.assertIsDisplayed().assertIsEnabled().assertInsideScreenWidth()
        rule.onNodeWithText(applyLabel, useUnmergedTree = true).assertTextFits()
        apply.performClick()
        assertEquals(listOf(GenerateCall(servings = 3, cook = 15, expiringFirst = false, fridgeOnly = true)), calls)
        rule.onNodeWithText("추천 조건 설정").assertDoesNotExist()

        // 다시 열어 못 먹는 재료 줄 → 창을 닫고 설정 하위 화면 바로가기
        button("조건 변경").performClick()
        rule.onNode(hasText(avoidLine) and hasClickAction()).performScrollTo().performClick()
        assertEquals(1, avoidOpened)
        rule.onNodeWithText("추천 조건 설정").assertDoesNotExist()
    }

    /** Phase 235: 스타일 빠른 칩 — 저장된 스타일이 되살아나고, 칩이 화면 안에서 줄바꿈되며 눌러서 붙이고 뺀다. */
    @Test
    fun conditionSheet_styleChipsToggleAndRestoreSavedStyle() {
        val styles = mutableListOf<String?>()
        setTodayMenu(onGenerate = {}, onOpenAvoid = {}, savedStyle = "얼큰하게, 매콤하게", onStyle = { styles += it })

        button("조건 변경").performClick()
        MenuStyleChips.CHIPS.forEach { chip ->
            val node = rule.onNode(hasText(chip) and isSelectable())
            node.performScrollTo().assertIsDisplayed().assertInsideScreenWidth()
            assertTrue("$chip 높이", node.getUnclippedBoundsInRoot().let { it.bottom - it.top } >= 48.dp)
            rule.onNodeWithText(chip, useUnmergedTree = true).assertTextFits()
        }
        // 저장된 스타일에 든 칩만 선택돼 있다
        rule.onNode(hasText("매콤하게") and isSelectable()).assertIsSelected()
        rule.onNode(hasText("국물 요리") and isSelectable()).assertIsNotSelected()

        // 누르면 붙고, 다시 누르면 빠진다
        rule.onNode(hasText("국물 요리") and isSelectable()).performScrollTo().performClick()
        rule.onNode(hasText("국물 요리") and isSelectable()).assertIsSelected()
        rule.onNode(hasText("매콤하게") and isSelectable()).performScrollTo().performClick()
        rule.onNode(hasText("매콤하게") and isSelectable()).assertIsNotSelected()

        // Phase 254: 고정된 버튼이라 내리지 않고 누른다
        button(MenuGenerateGate.applyButtonLabel(3, 2)).assertIsDisplayed().performClick()
        assertEquals(listOf<String?>("얼큰하게, 국물 요리"), styles)
    }

    // ---------------------------------------------------------------------------------------------
    // AI로 등록 (Phase 143)
    // ---------------------------------------------------------------------------------------------

    private fun setClipboard(text: String) {
        val clipboard = RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("ai", text))
    }

    private fun setAiSection(draft: AddItemDraftState) {
        rule.setScaledContent(fontScale) {
            // 등록 화면처럼 세로 스크롤 안에 둔다(글꼴 2.0이면 화면보다 길다)
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AiItemImportSection(
                    draft = draft,
                    categories = emptyList(),
                    locations = moveLocations,
                )
            }
        }
    }

    @Test
    fun aiImport_foundAnswerCardFillsDraft() {
        setClipboard("""[{"name":"우유"},{"name":"계란"},{"name":"두부"}]""")
        val draft = AddItemDraftState().apply { awaitingAiAnswer = true }
        setAiSection(draft)
        rule.waitForIdle()

        val label = "AI 답을 찾았어요 · 우유 외 2개"
        rule.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed().assertTextFits().assertInsideScreenWidth()
        val fill = button(AiAnswerClipboard.FILL_LABEL)
        fill.assertIsDisplayed().assertIsEnabled().assertInsideScreenWidth()
        rule.onNodeWithText(AiAnswerClipboard.FILL_LABEL, useUnmergedTree = true).assertTextFits()

        fill.performClick()
        assertEquals("우유", draft.name)
        assertEquals(listOf("계란", "두부"), draft.importQueue.map { it.name })
        rule.onNodeWithText(label).assertDoesNotExist()
    }

    @Test
    fun aiImport_noAnswerExpandsPasteAreaWithHint() {
        setClipboard("오늘 장보기 메모")
        val draft = AddItemDraftState().apply { awaitingAiAnswer = true }
        setAiSection(draft)
        rule.waitForIdle()

        rule.onNodeWithText(AiAnswerClipboard.PASTE_HINT, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            .assertTextFits().assertInsideScreenWidth()
        rule.onNode(hasText("프롬프트 복사") and hasClickAction()).performScrollTo().assertIsDisplayed()
            .assertInsideScreenWidth()
        rule.onNode(hasText("붙여넣기") and hasClickAction()).performScrollTo().assertIsDisplayed()
            .assertInsideScreenWidth()
        rule.assertTextsFit("프롬프트 복사", "붙여넣기")
        rule.onNodeWithText("AI 답변", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        rule.onNode(hasContentDescription("접기")).performScrollTo().assertIsDisplayed()
    }

    private fun shopping(id: Long, name: String) = ShoppingItem(
        id = id,
        householdId = 1,
        name = name,
        category = "ETC",
        quantity = 1.0,
        unit = "개",
        memo = null,
        isPurchased = true,
        purchasedBy = 1,
        purchasedByNickname = "엄마",
        purchasedAt = "2026-12-18T01:00:00Z",
        createdBy = 1,
        createdAt = "2026-12-17T01:00:00Z",
        updatedAt = "2026-12-17T01:00:00Z",
    )

    private fun food(id: Long, name: String, dDay: Int) = FoodItem(
        id = id,
        householdId = 1,
        locationId = 2,
        locationPath = "냉장고 > 냉장실",
        name = name,
        category = "ETC",
        quantity = 1.0,
        unit = "개",
        expiryDate = "2026-12-21",
        expiryType = "BEST_BEFORE",
        dDay = dDay,
        expiryState = if (dDay <= 3) ExpiryState.EXPIRING_SOON else ExpiryState.SAFE,
        status = "ACTIVE",
        memo = null,
    )
}
