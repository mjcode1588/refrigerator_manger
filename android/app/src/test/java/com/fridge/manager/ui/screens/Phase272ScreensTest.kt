package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.MenuCandidate
import com.fridge.manager.ui.main.CatalogPick
import com.fridge.manager.ui.main.CatalogPickConditions
import com.fridge.manager.ui.main.CatalogPickState
import com.fridge.manager.ui.main.MenuMainButtonLabel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Phase 272: 요리 후보 구역의 접근성(체크 상자 칩·펼침 상태·꺼진 버튼 글)과 만드는 중 AI 추천 버튼 끄기. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase272ScreensTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL
    }

    @get:Rule
    val rule = createComposeRule()

    private val candidates = listOf(
        MenuCandidate("김치찌개", "찌개", 25, listOf("김치", "돼지고기")),
        MenuCandidate("계란말이", "전", 10, listOf("계란")),
    )
    private val loaded = CatalogPickState(candidates = candidates, conditions = CatalogPickConditions(false, 30))

    private fun chip(candidate: MenuCandidate) = rule.onNode(hasText(CatalogPick.chipLabel(candidate)) and hasClickAction())
    private fun header() = rule.onNode(hasText(CatalogPick.TITLE) and hasClickAction())
    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    @Test
    fun catalogChipsAreCheckboxesAndHeaderReadsItsState() {
        var state by mutableStateOf(loaded)
        var open by mutableStateOf(true)
        rule.setScaledContent(fontScale) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                CatalogPickSection(
                    state = state,
                    expanded = open,
                    onToggleExpanded = { open = !open },
                    onToggleCandidate = { title -> state = state.copy(selected = CatalogPick.toggle(state.selected, title).selected) },
                    onCreate = {},
                    onReload = {},
                    createEnabled = CatalogPick.canCreate(state, false),
                )
            }
        }
        fun stateDescription() = header().fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
        fun toggle(c: MenuCandidate) = chip(c).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState)
        assertEquals("펼침", stateDescription())

        // 고른 것이 없으면 꺼진 버튼에 할 일을 적는다
        rule.onNode(hasText("요리를 골라 주세요") and hasClickAction()).performScrollTo().assertIsNotEnabled()

        chip(candidates[0]).assert(hasRole(Role.Checkbox)).assertIsEnabled()
        assertEquals(ToggleableState.Off, toggle(candidates[0]))
        chip(candidates[0]).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(ToggleableState.On, toggle(candidates[0]))
        assertEquals(ToggleableState.Off, toggle(candidates[1]))
        rule.onNode(hasText(CatalogPick.buttonLabel(1)) and hasClickAction()).performScrollTo().assertIsEnabled()

        // 오늘 횟수를 다 쓰면 칩을 고를 수 없다
        state = state.copy(dailyCapReached = true)
        rule.waitForIdle()
        chip(candidates[0]).assertIsNotEnabled()
        chip(candidates[1]).assertIsNotEnabled()

        header().performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("접힘", stateDescription())
    }

    private val tofu = FoodItem(
        id = 1, householdId = 1, locationId = 2, locationPath = "", name = "두부", category = "ETC",
        quantity = 1.0, unit = "개", expiryDate = null, expiryType = "USE_BY", dDay = null,
        expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null,
    )

    private val status = AiMenuStatus(
        aiMenuMode = "live", pipelineMode = "single", openaiModel = "m", fallbackModels = emptyList(),
        apiKeyConfigured = true, dailyLimit = 3, usedToday = 1, remainingToday = 2,
    )

    @Test
    fun aiGenerateButtonIsDisabledWhileCatalogCreateRuns() {
        var pick by mutableStateOf(loaded.copy(selected = listOf("김치찌개")))
        rule.setScaledContent(fontScale) {
            TodayMenuScreen(
                household = HouseholdInfo(id = 1, name = "우리집", role = "OWNER"),
                activeItemCount = 1,
                recommendations = emptyList(),
                isGenerating = false,
                aiMenuStatus = status,
                activeItems = listOf(tofu),
                onGenerate = { _, _, _, _, _, _, _, _ -> },
                onAddMissingToShopping = { _, _, _, _ -> },
                catalogPickState = pick,
            )
        }
        val label = MenuMainButtonLabel.text(hasRecommendation = false, dailyLimit = 3, remainingToday = 2)
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(label))
        rule.onNode(hasText(label) and hasClickAction()).assertIsEnabled()

        pick = pick.copy(isCreating = true)
        rule.waitForIdle()
        rule.onNode(hasText(label) and hasClickAction()).assertIsNotEnabled()

        pick = pick.copy(isCreating = false)
        rule.waitForIdle()
        rule.onNode(hasText(label) and hasClickAction()).assertIsEnabled()
    }
}
