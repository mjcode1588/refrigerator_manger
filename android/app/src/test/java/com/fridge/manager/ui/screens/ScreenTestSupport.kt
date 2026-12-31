package com.fridge.manager.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.fridge.manager.ui.theme.FridgeTheme
import androidx.compose.ui.test.onAllNodesWithText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * Phase 160: 화면 테스트 도우미 — 앱 테마([FridgeTheme])로 감싸고 글꼴 배율([fontScale])만 바꿔 그린다.
 * 화면 밀도는 그대로 두고 `LocalDensity` 의 `fontScale` 만 바꾸므로 기기 설정 → 글꼴 크기와 같은 효과다.
 */
fun ComposeContentTestRule.setScaledContent(fontScale: Float, content: @Composable () -> Unit) {
    setContent {
        val base = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = fontScale)) {
            FridgeTheme(content)
        }
    }
}

/** 글꼴 배율 1.0(기본)·2.0(큰 글씨) — `ParameterizedRobolectricTestRunner` 파라미터. */
object FontScales {
    val ALL: List<Array<Any>> = listOf(arrayOf(1.0f), arrayOf(2.0f))
}

/**
 * 글자 노드(병합하지 않은 트리, `useUnmergedTree = true` 로 찾은 노드)가 잘리거나 말줄임(…) 없이 다 그려졌는지.
 * 줄바꿈은 허용한다. `@GraphicsMode(NATIVE)` 에서만 실제 글자 폭으로 잰다.
 */
fun SemanticsNodeInteraction.assertTextFits(): SemanticsNodeInteraction {
    val results = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
    val layout = results.single()
    val text = layout.layoutInput.text.text
    // `didOverflowWidth` 는 문단 폭(최대 폭) 기준이라 글자 칸보다 넓게 나올 수 있어, 줄마다 실제 글자 폭을 잰다
    assertFalse("'$text' 글자가 칸 높이를 넘침", layout.didOverflowHeight)
    for (line in 0 until layout.lineCount) {
        val width = layout.getLineRight(line) - layout.getLineLeft(line)
        assertFalse("'$text' ${line + 1}번째 줄 폭 $width > 칸 ${layout.size.width}", width > layout.size.width + 0.5f)
        assertFalse("'$text' ${line + 1}번째 줄이 말줄임됨", layout.isLineEllipsized(line))
    }
    return this
}

/** Phase 161: 같은 글자 노드가 모두 잘림·말줄임 없이 그려졌는지(줄바꿈은 허용). */
fun ComposeContentTestRule.assertTextsFit(vararg texts: String) {
    texts.forEach { text ->
        val nodes = onAllNodesWithText(text, useUnmergedTree = true)
        val count = nodes.fetchSemanticsNodes().size
        assertTrue("'$text' 글자가 없음", count > 0)
        repeat(count) { nodes[it].assertTextFits() }
    }
}

/**
 * Phase 161: 한 줄 말줄임(`maxLines = 1` + `TextOverflow.Ellipsis`)으로 정한 글자 — 한 줄에 다 들어가거나,
 * 넘치면 반드시 말줄임(…)으로 끝나야 한다(말줄임 없이 잘리면 버그). 말줄임했으면 `true`.
 */
fun SemanticsNodeInteraction.assertSingleLineFitsOrEllipsized(): Boolean {
    val results = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
    val layout = results.single()
    val text = layout.layoutInput.text.text
    assertEquals("'$text' 한 줄이어야 함", 1, layout.lineCount)
    val ellipsized = layout.isLineEllipsized(0)
    if (!ellipsized) {
        val width = layout.getLineRight(0) - layout.getLineLeft(0)
        assertFalse("'$text' 말줄임 없이 잘림: 폭 $width > 칸 ${layout.size.width}", width > layout.size.width + 0.5f)
    }
    return ellipsized
}

/**
 * Phase 254: 재고 화면의 세로 목록. 장소 칩 줄(가로 목록)이 목록 밖 위쪽에 고정돼 `첫 스크롤 노드`가 칩 줄이
 * 됐으므로, 세로로 움직이는 목록을 짚어 찾는다.
 */
fun ComposeContentTestRule.inventoryList(): SemanticsNodeInteraction = onNode(
    androidx.compose.ui.test.hasScrollToNodeAction() and
        androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(
            androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange,
        ),
)

/** Phase 254: 재고 화면 위쪽에 고정된 장소 칩 줄(가로 목록). */
fun ComposeContentTestRule.inventoryZoneRow(): SemanticsNodeInteraction = onNode(
    androidx.compose.ui.test.hasScrollToNodeAction() and
        androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(
            androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange,
        ),
)
