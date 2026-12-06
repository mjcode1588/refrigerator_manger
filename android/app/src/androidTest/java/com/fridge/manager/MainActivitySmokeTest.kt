package com.fridge.manager

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 실제 MainActivity 부팅 후 크래시 없이 온보딩(로그인/가족 등록) 또는
 * 메인(냉장고) 화면이 제한 시간 내 정상 렌더링되는지 검증하는 계측 스모크 테스트.
 */
@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun appLaunchesAndRendersEntryScreenWithoutCrash() {
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            val hasLogin = composeRule
                .onAllNodesWithText("로그인", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
            val hasFridgeTab = composeRule
                .onAllNodesWithText("냉장고", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
            hasLogin || hasFridgeTab
        }

        val renderedNodes = composeRule.onAllNodesWithText("로그인", substring = true).fetchSemanticsNodes().size +
            composeRule.onAllNodesWithText("냉장고", substring = true).fetchSemanticsNodes().size
        assertTrue("앱 진입 화면(로그인 또는 냉장고 탭)이 정상 렌더링되어야 합니다.", renderedNodes > 0)
    }
}
