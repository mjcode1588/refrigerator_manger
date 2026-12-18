package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Phase 160: 화면 테스트 도우미 자체 확인 — 글꼴 배율이 실제로 커지고, 말줄임을 잡아내는지. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenTestSupportTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun fontScale2_makesTextTaller_andEllipsisIsCaught() {
        rule.setScaledContent(2.0f) {
            Column {
                Text("가나다")
                Text("아주 긴 장보기 품목 이름입니다", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(40.dp))
            }
        }
        // bodyLarge 16sp·줄 높이 24sp → 2배면 48dp 근처
        val height = rule.onNodeWithText("가나다", useUnmergedTree = true).getUnclippedBoundsInRoot().let { it.bottom - it.top }
        assertTrue("글꼴 2.0 높이 $height", height.value >= 40f)
        rule.onNodeWithText("가나다", useUnmergedTree = true).assertTextFits()
        assertThrows(AssertionError::class.java) {
            rule.onNodeWithText("아주 긴 장보기 품목 이름입니다", useUnmergedTree = true).assertTextFits()
        }
    }
}
