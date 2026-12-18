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
import org.junit.Assert.assertFalse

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
