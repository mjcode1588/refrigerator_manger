package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.model.MenuRating
import com.fridge.manager.domain.model.RecommendedMenu
import com.fridge.manager.ui.main.CookedMenuRef
import com.fridge.manager.ui.main.LargeFontRowLayout
import com.fridge.manager.ui.main.MenuFeedbackPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Phase 164: 펼친 메뉴 카드의 `👍 좋아요`·`👎 별로예요` 토글을 글꼴 1.0·2.0에서 확인한다(3.82절). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase164MenuFeedbackScreenTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL
    }

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun toggles_are_48dp_selectable_and_clear_on_second_tap() {
        val taps = mutableListOf<Pair<MenuRating?, MenuRating>>()
        rule.setScaledContent(fontScale) {
            var selected by remember { mutableStateOf<MenuRating?>(null) }
            Column {
                MenuFeedbackRow(
                    selected = selected,
                    onTap = { current, tapped ->
                        taps += current to tapped
                        selected = MenuFeedbackPolicy.next(current, tapped)
                    },
                )
            }
        }
        val like = rule.onNodeWithText(MenuFeedbackPolicy.LIKE_LABEL, useUnmergedTree = false)
        val dislike = rule.onNodeWithText(MenuFeedbackPolicy.DISLIKE_LABEL)
        like.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertIsNotSelected()
        dislike.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertIsNotSelected()
        val lb = like.getUnclippedBoundsInRoot()
        val db = dislike.getUnclippedBoundsInRoot()
        assertTrue("화면 안: $lb $db", lb.left >= 0.dp && db.right <= 360.5.dp)
        if (LargeFontRowLayout.useStackedRow(fontScale)) {
            assertTrue("세로로 쌓임", db.top >= lb.bottom)
        } else {
            assertEquals(lb.top, db.top)
        }

        like.performClick()
        like.assertIsSelected()
        dislike.assertIsNotSelected()
        dislike.performClick()
        dislike.assertIsSelected()
        like.assertIsNotSelected()
        dislike.performClick()
        dislike.assertIsNotSelected()
        assertEquals(
            listOf<Pair<MenuRating?, MenuRating>>(
                null to MenuRating.LIKE,
                MenuRating.LIKE to MenuRating.DISLIKE,
                MenuRating.DISLIKE to MenuRating.DISLIKE,
            ),
            taps,
        )
    }

    @Test
    fun expanded_card_shows_server_feedback_and_reports_ref() {
        val menu = RecommendedMenu(
            title = "김치찌개",
            summary = "요약",
            cookMinutes = 20,
            difficulty = "쉬움",
            recipeUrl = null,
            recipeSource = "웹 레시피",
            usedExpiringItems = emptyList(),
            availableIngredients = emptyList(),
            missingIngredients = emptyList(),
            feedback = MenuRating.DISLIKE,
        )
        val rated = mutableListOf<Triple<CookedMenuRef, MenuRating?, MenuRating>>()
        rule.setScaledContent(fontScale) {
            Column(androidx.compose.ui.Modifier.verticalScrollForTest()) {
                RecommendedMenuCard(
                    recommendationId = 9,
                    serverMenuIndex = 1,
                    menu = menu,
                    fridgeOnly = false,
                    requestMaxCookMinutes = null,
                    expanded = true,
                    onToggleExpanded = {},
                    onOpenUrl = {},
                    onPlayVideo = { _, _ -> },
                    onAddMissingToShopping = { _, _, _, done -> done() },
                    isAddingMissing = false,
                    activeItems = emptyList(),
                    onApplyCookedUsage = { _, _ -> true },
                    isApplyingCookedUsage = false,
                    onRecordCookedOnly = { true },
                    onRateMenu = { ref, current, tapped ->
                        rated += Triple(ref, current, tapped)
                        true
                    },
                )
            }
        }
        // Phase 269: 평가 버튼은 설명 바로 아래(재료 구역·요리했어요 버튼보다 위)에 있고, 아래에 안내 한 줄이 붙는다
        val summaryBottom = rule.onNodeWithText("요약", useUnmergedTree = true).getUnclippedBoundsInRoot().bottom
        val likeBounds = rule.onNodeWithText(MenuFeedbackPolicy.LIKE_LABEL).getUnclippedBoundsInRoot()
        val dislikeBounds = rule.onNodeWithText(MenuFeedbackPolicy.DISLIKE_LABEL).getUnclippedBoundsInRoot()
        val caption = rule.onNodeWithText(MenuFeedbackPolicy.CAPTION, useUnmergedTree = true)
        val captionBounds = caption.getUnclippedBoundsInRoot()
        val ingredientsTop = rule.onNodeWithText("냉장고에 있는 재료", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        val cookedTop = rule.onNodeWithText(com.fridge.manager.ui.main.CookedMenuUsage.BUTTON_LABEL, useUnmergedTree = true)
            .getUnclippedBoundsInRoot().top
        assertTrue("설명 아래: $summaryBottom / $likeBounds", likeBounds.top >= summaryBottom)
        assertTrue("안내는 버튼 아래: $dislikeBounds / $captionBounds", captionBounds.top >= dislikeBounds.bottom)
        assertTrue("재료 구역보다 위: $captionBounds / $ingredientsTop", captionBounds.bottom <= ingredientsTop)
        assertTrue("요리했어요 버튼보다 위", captionBounds.bottom <= cookedTop)
        caption.performScrollTo().assertIsDisplayed().assertTextFits()

        rule.onNodeWithText(MenuFeedbackPolicy.DISLIKE_LABEL).performScrollTo().assertIsSelected()
        rule.onNodeWithText(MenuFeedbackPolicy.LIKE_LABEL).performScrollTo().assertIsNotSelected().performClick()
        assertEquals(listOf(Triple(CookedMenuRef(9, 1), MenuRating.DISLIKE, MenuRating.LIKE)), rated)
    }
}

@androidx.compose.runtime.Composable
private fun androidx.compose.ui.Modifier.verticalScrollForTest(): androidx.compose.ui.Modifier =
    this.then(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()))
