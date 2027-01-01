package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.fridge.manager.core.datastore.NotificationSettings
import com.fridge.manager.core.network.MenuRecommendationDto
import com.fridge.manager.data.repository.toMenuRecommendationDomain
import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.MenuRecommendation
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phase 261: 동네 기능 삭제 — 설정 화면·추천 조건 창에 `동네` 글이 없고, 서버가 지역(`resolved_region`)을 보내도
 * 추천 결과 위 한 줄에 지역이 보이지 않는지 글꼴 1.0·2.0 에서 실제로 그려 확인한다.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase261ScreensTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL

        private const val REGION = "서울 강남구 역삼동"
    }

    @get:Rule
    val rule = createComposeRule()

    private val json = Json { ignoreUnknownKeys = true }

    private fun countNodes(text: String): Int =
        rule.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun assertNoRegionWords() {
        for (word in listOf("동네", "단골 마트", "선호 마트", "주변 마트", REGION, "역삼동")) {
            assertEquals("'$word' 글이 남아 있음", 0, countNodes(word))
        }
    }

    @Test
    fun settings_hasNoRegionRowAnywhere() {
        rule.setScaledContent(fontScale) {
            FamilyAndSettingsScreen(
                nickname = "엄마",
                householdName = "행복한 우리집",
                householdRole = "OWNER",
                memberCount = 3,
                inviteCode = null,
                activities = emptyList(),
                categories = emptyList(),
                flatLocations = emptyList(),
                activeItems = emptyList(),
                diagnosticLogs = emptyList(),
                notificationSettings = NotificationSettings(enabled = true, alertDays = 3, hour = 9, minute = 0),
                onGenerateInvite = {},
                onUpdateNotificationSettings = {},
                onUpdateProfile = { _, _, _ -> },
                onCreateCategory = { _, _, _ -> },
                onUpdateCategory = { _, _, _, _ -> },
                onSwapCategoryOrder = { _, _ -> },
                onDeleteCategory = { _, _ -> },
                onCreateLocation = { _, _, _, _ -> },
                onUpdateLocation = { _, _, _, _, _, _ -> },
                onSwapLocationOrder = { _, _ -> },
                onDeleteLocation = { _, _, _, _ -> },
                onClearDiagnosticLogs = {},
                onCopiedMessage = {},
                onLogout = {},
            )
        }
        val list = rule.onNode(hasScrollToNodeAction())
        // 목록을 처음부터 끝까지 한 칸씩 내리며 본다(보이는 칸만 그려지므로)
        var seenCategoryRow = false
        for (index in 0 until 40) {
            if (runCatching { list.performScrollToIndex(index) }.isFailure) break
            rule.waitForIdle()
            assertNoRegionWords()
            if (countNodes("카테고리 관리") > 0) seenCategoryRow = true
        }
        assertTrue("설정 줄 묶음을 지나가지 않음", seenCategoryRow)
        // 동네 줄이 있던 묶음: `보관 장소 설정`·`카테고리 관리` 두 줄은 그대로 누를 수 있다
        list.performScrollToNode(hasText("카테고리 관리"))
        rule.onNode(hasText("보관 장소 설정") and hasClickAction()).assertIsDisplayed()
        rule.onNode(hasText("카테고리 관리") and hasClickAction()).assertIsDisplayed()
        rule.onNodeWithText("카테고리 관리", useUnmergedTree = true).assertTextFits()
    }

    @Test
    fun conditionSheet_hasNoRegionFieldEvenWhenAdvancedIsOpen() {
        setTodayMenu(recommendations = emptyList())
        rule.onNode(hasText("조건 변경") and hasClickAction()).performClick()
        rule.onNodeWithText("추천 조건 설정", useUnmergedTree = true).assertIsDisplayed()
        assertNoRegionWords()

        // 고급 설정은 남아 있고(AI 엔진 선택), 펼쳐도 동네 칸은 없다
        val advanced = rule.onNode(hasText("고급 설정") and hasClickAction())
        advanced.performScrollTo().assertIsDisplayed().performClick()
        rule.waitForIdle()
        val engine = rule.onNodeWithText("AI 엔진 선택", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        engine.assertTextFits()
        assertNoRegionWords()
        assertEquals(0, countNodes("예: 서울"))
    }

    @Test
    fun recommendationHeader_showsRequesterWithoutRegion() {
        val rec = recommendationFromServer(nickname = "엄마")
        setTodayMenu(recommendations = listOf(rec))
        rule.onNodeWithText("두부김치", useUnmergedTree = true).assertIsDisplayed()

        val header = rule.onNodeWithText("엄마님이 받은 추천", useUnmergedTree = true)
        header.assertIsDisplayed()
        header.assertSingleLineFitsOrEllipsized()
        val bounds = header.getUnclippedBoundsInRoot()
        assertTrue("화면 밖: $bounds", bounds.left >= 0.dp && bounds.right <= 360.5.dp)
        assertNoRegionWords()
    }

    @Test
    fun recommendationHeader_isHiddenWhenOnlyRegionWouldHaveShown() {
        // 요청한 사람을 모르는 예전 추천: 예전에는 지역만 보였다 — 이제는 줄 자체가 없다
        val rec = recommendationFromServer(nickname = null)
        setTodayMenu(recommendations = listOf(rec))
        rule.onNodeWithText("두부김치", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, countNodes("님이 받은 추천"))
        assertNoRegionWords()
    }

    // ---------------------------------------------------------------------------------------------
    // 가짜 데이터
    // ---------------------------------------------------------------------------------------------

    /** 서버 응답 그대로(지역이 실려 있다) 읽어 화면 값으로 바꾼다. */
    private fun recommendationFromServer(nickname: String?): MenuRecommendation {
        val requester = nickname?.let { "\"requested_by_nickname\":\"$it\"," }.orEmpty()
        val body = """
            {"id":5,"household_id":1,$requester"model_name":"m","status":"SUCCEEDED",
             "resolved_region":"$REGION",
             "menus":[{"title":"두부김치","summary":"매콤한 두부김치","cook_minutes":15,"difficulty":"보통"}],
             "created_at":"2026-12-31T03:00:00Z"}
        """.trimIndent()
        return json.decodeFromString(MenuRecommendationDto.serializer(), body).toMenuRecommendationDomain()
    }

    private fun setTodayMenu(recommendations: List<MenuRecommendation>) {
        rule.setScaledContent(fontScale) {
            TodayMenuScreen(
                household = HouseholdInfo(id = 1, name = "우리집", role = "OWNER"),
                activeItemCount = 1,
                recommendations = recommendations,
                isGenerating = false,
                aiMenuStatus = AiMenuStatus(
                    aiMenuMode = "live", pipelineMode = "single", openaiModel = "m", fallbackModels = emptyList(),
                    apiKeyConfigured = true, daisoMcpEnabled = false, dailyLimit = 3, usedToday = 1, remainingToday = 2,
                ),
                activeItems = listOf(item(7, 2, "우유")),
                latestCompletedRecommendationId = recommendations.firstOrNull()?.id,
                onGenerate = { _, _, _, _, _, _, _, _ -> },
                onAddMissingToShopping = { _, _, _, _ -> },
            )
        }
        rule.waitForIdle()
    }

    private fun item(id: Long, locationId: Long, name: String) = FoodItem(
        id = id, householdId = 1, locationId = locationId, locationPath = "", name = name, category = "ETC",
        quantity = 1.0, unit = "개", expiryDate = null, expiryType = "USE_BY", dDay = null,
        expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null,
    )
}
