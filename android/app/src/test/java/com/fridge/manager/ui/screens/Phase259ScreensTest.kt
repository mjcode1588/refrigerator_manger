package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.components.ItemEditBottomSheet
import com.fridge.manager.ui.main.AddItemDraftState
import com.fridge.manager.ui.main.AiDataNotice
import com.fridge.manager.ui.main.MenuGenerateGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phase 259: `현재 GPS` 칩이 없는 추천 조건 창과, AI 에 무엇이 전달되는지 알리는 한 줄(메모 칸 아래·조건 창)을
 * 글꼴 1.0·2.0 에서 실제로 그려 확인한다.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase259ScreensTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL
    }

    @get:Rule
    val rule = createComposeRule()

    private val fridge = loc(1, null, "주방 냉장고")
    private val cold = loc(2, 1, "냉장실")
    private val milk = item(7, 2, "우유")

    /** 추천 요청 횟수(위도·경도·동네 인자는 없다). */
    private var generatedCount = 0

    private fun setTodayMenu() {
        rule.setScaledContent(fontScale) {
            TodayMenuScreen(
                household = HouseholdInfo(id = 1, name = "우리집", role = "OWNER"),
                activeItemCount = 1,
                recommendations = emptyList(),
                isGenerating = false,
                aiMenuStatus = AiMenuStatus(
                    aiMenuMode = "live", pipelineMode = "single", openaiModel = "m", fallbackModels = emptyList(),
                    apiKeyConfigured = true, dailyLimit = 3, usedToday = 1, remainingToday = 2,
                ),
                activeItems = listOf(milk),
                onGenerate = { _, _, _, _, _, _, _, _ -> generatedCount++ },
                onAddMissingToShopping = { _, _, _, _ -> },
            )
        }
        rule.onNode(hasText("조건 변경") and hasClickAction()).performClick()
        rule.onNodeWithText("추천 조건 설정", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun conditionSheet_hasNoGpsChipOrRegionField() {
        setTodayMenu()
        // Phase 265: `고급 설정` 접기는 없다 — AI 엔진 선택이 조건 창에 바로 있다
        assertEquals(0, rule.onAllNodesWithText("고급 설정", useUnmergedTree = true).fetchSemanticsNodes().size)

        // 위치를 읽던 칩은 어느 상태 이름으로도 없다
        assertEquals(0, rule.onAllNodesWithText("현재 GPS", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithText("GPS 사용 중", useUnmergedTree = true).fetchSemanticsNodes().size)
        // Phase 261: 동네 칸도 없앴다
        assertEquals(0, rule.onAllNodesWithText("동네", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
        // Phase 269: AI 엔진 선택은 설정(`AI 추천 방식`)으로 옮겼다 — 마지막 조건(`이번만 뺄 재료`) 아래에 AI 안내 한 줄만 있다
        assertEquals(0, rule.onAllNodesWithText("AI 엔진", useUnmergedTree = true).fetchSemanticsNodes().size)
        val lastCondition = rule.onNodeWithText(com.fridge.manager.ui.main.ExcludeOnceIngredients.TITLE, useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        val notice = rule.onNodeWithText(AiDataNotice.MENU_INPUTS, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        assertTrue(notice.getUnclippedBoundsInRoot().top >= lastCondition.getUnclippedBoundsInRoot().bottom)
        assertEquals(1, rule.onAllNodesWithText(AiDataNotice.MENU_INPUTS, useUnmergedTree = true).fetchSemanticsNodes().size)

        rule.onNode(hasText(MenuGenerateGate.applyButtonLabel(3, 2)) and hasClickAction()).performClick()
        assertEquals(1, generatedCount)
    }

    @Test
    fun conditionSheet_aiDataNoticeFitsAboveThePinnedButton() {
        setTodayMenu()
        val notice = rule.onNodeWithText(AiDataNotice.MENU_INPUTS, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        notice.assertTextFits()
        val apply = rule.onNode(hasText(MenuGenerateGate.applyButtonLabel(3, 2)) and hasClickAction())
        apply.assertIsDisplayed()
        assertTrue(notice.getUnclippedBoundsInRoot().bottom <= apply.getUnclippedBoundsInRoot().top)
    }

    @Test
    fun addItem_memoHelperFits() {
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
        val memoHint = rule.onNodeWithText("메모 (선택, 예: 소분 밀폐 포장)", useUnmergedTree = true).performScrollTo()
        val helper = rule.onNodeWithText(AiDataNotice.MEMO_HELPER, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        helper.assertTextFits()
        // 메모 칸 바로 아래에 있다
        assertTrue(helper.getUnclippedBoundsInRoot().top >= memoHint.getUnclippedBoundsInRoot().bottom)
    }

    @Test
    fun itemEditSheet_memoHelperFits() {
        rule.setScaledContent(fontScale) {
            ItemEditBottomSheet(
                item = milk,
                categories = emptyList(),
                flatLocations = listOf(fridge, cold),
                onDismiss = {},
                onSave = { _, _ -> },
                onDelete = {},
            )
        }
        val memo = rule.onNodeWithText("메모 (선택)").performScrollTo().assertIsDisplayed()
        val helper = rule.onNodeWithText(AiDataNotice.MEMO_HELPER, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        helper.assertTextFits()
        // 저장 버튼(아래 고정)에 가리지 않는다
        val save = rule.onNode(hasText("수정 내용 저장") and hasClickAction())
        save.assertIsDisplayed()
        assertTrue(helper.getUnclippedBoundsInRoot().bottom <= save.getUnclippedBoundsInRoot().top)
        memo.assertIsDisplayed()
    }

    private fun loc(id: Long, parentId: Long?, name: String) = StorageLocationNode(
        id = id, householdId = 1, parentId = parentId, name = name, storageType = "FRIDGE",
        icon = null, sortOrder = 0, depth = if (parentId == null) 0 else 1, fullPath = name,
    )

    private fun item(id: Long, locationId: Long, name: String) = FoodItem(
        id = id, householdId = 1, locationId = locationId, locationPath = "", name = name, category = "ETC",
        quantity = 1.0, unit = "개", expiryDate = null, expiryType = "USE_BY", dDay = null,
        expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null,
    )
}
