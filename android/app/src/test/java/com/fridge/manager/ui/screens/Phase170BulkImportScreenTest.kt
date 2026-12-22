package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.fridge.manager.domain.item.ResolvedItemImport
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.components.AiItemImportSection
import com.fridge.manager.ui.main.AddItemDraftState
import com.fridge.manager.ui.main.BulkImportRow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Phase 170: 여러 품목 한 번에 등록 창 — 고르기·의심 품목·진행·닫힘(글꼴 1.0·2.0). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase170BulkImportScreenTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL
    }

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun registersCheckedItemsAndClosesWhenDone() {
        val draft = AddItemDraftState()
        draft.loadImports(listOf(import("깐 양파"), import("우유"), import("두부", expiry = "2020-01-01")))
        val sent = mutableListOf<Pair<List<BulkImportRow>, Set<Int>>>()
        rule.setScaledContent(fontScale) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AiItemImportSection(
                    draft = draft,
                    categories = emptyList(),
                    locations = listOf(
                        StorageLocationNode(2, 1, null, "냉장실", "FRIDGE", null, 0, 0, "냉장실"),
                    ),
                    defaultLocationId = 2,
                    onRegisterTogether = { rows, selected -> sent += rows to selected },
                )
            }
        }
        rule.onNodeWithText("3개 한 번에 등록하기").performScrollTo().performClick()
        rule.onNodeWithText("AI가 찾은 3개 한 번에 등록").assertIsDisplayed()
        // 지난 날짜 품목은 고를 수 없다
        rule.onNode(isToggleable().and(hasText("두부"))).performScrollTo().assertIsOff().assertIsNotEnabled()
        rule.onNodeWithText("2개 등록하기").assertIsDisplayed().assertIsEnabled()

        rule.onNode(isToggleable().and(hasText("우유"))).performScrollTo().performClick()
        rule.onNodeWithText("1개 등록하기").assertIsDisplayed().performClick()
        assertEquals(setOf(0), sent.single().second)
        assertEquals(3, sent.single().first.size)

        rule.runOnIdle { draft.bulkProgress = 0 to 1 }
        rule.onNodeWithText("등록 중 0/1").assertIsDisplayed().assertIsNotEnabled()
        rule.runOnIdle { draft.finishBulkImport(listOf(import("우유"), import("두부", expiry = "2020-01-01"))) }
        rule.waitForIdle()
        rule.onNodeWithText("AI가 찾은 2개 한 번에 등록").assertDoesNotExist()
        rule.onNodeWithText("2개 한 번에 등록하기").assertExists()
    }

    private fun import(name: String, expiry: String? = null) = ResolvedItemImport(
        name = name, categoryCode = null, locationId = 2, quantity = 1.0, unit = "개",
        expiryType = if (expiry == null) "NONE" else "USE_BY", expiryDate = expiry, memo = null,
    )
}
