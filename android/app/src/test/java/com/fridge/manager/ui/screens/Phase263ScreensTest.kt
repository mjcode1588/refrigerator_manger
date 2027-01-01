package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.fridge.manager.core.network.MenuRecommendationDto
import com.fridge.manager.data.repository.toMenuRecommendationDomain
import com.fridge.manager.domain.model.MenuRecommendation
import com.fridge.manager.domain.model.MissingIngredient
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phase 263: 메뉴 추천에서 가격 정보를 없앴다. 옛 서버처럼 가격 목록·예상 금액이 든 응답이 와도 카드에
 * 가격·매장 글자가 하나도 없고, 그 키가 없는(또는 null·빈 목록인) 새 응답과 똑같이 읽히고 그려지는지
 * 글꼴 1.0·2.0 에서 확인한다.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase263ScreensTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL
    }

    @get:Rule
    val rule = createComposeRule()

    // 앱(AppModule)과 같은 설정
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val priceOption = """
        {"channel": "NEARBY", "store_name": "이마트", "product_name": "대파 1단", "price_krw": 3980,
         "price_display": "3,980원", "distance_or_delivery": "도보 5분", "url": "https://emart.example/1", "note": "행사"}
    """.trimIndent()

    private val onlineOption = """
        {"channel": "ONLINE", "store_name": "쿠팡", "product_name": "대파 500g", "price_krw": 2500,
         "price_display": "2,500원", "distance_or_delivery": "내일 도착", "url": "https://coupang.example/2", "note": null}
    """.trimIndent()

    /** [missingExtra] 는 부족 재료 안, [menuExtra] 는 메뉴 안에 덧붙일 JSON 조각(앞에 쉼표 포함). */
    private fun sample(missingExtra: String, menuExtra: String) = """
        {
          "id": 42,
          "household_id": 1,
          "requested_by_nickname": "엄마",
          "model_name": "gpt-6-luna",
          "status": "SUCCEEDED",
          "progress_stage": "완료",
          "fridge_only": false,
          "menus": [
            {
              "title": "두부 된장찌개",
              "summary": "두부와 애호박으로 끓이는 찌개예요.",
              "cook_minutes": 20,
              "difficulty": "쉬움",
              "recipe_url": "https://www.10000recipe.com/recipe/6873683",
              "recipe_source": "만개의레시피",
              "available_ingredients": [
                {"name": "두부", "required_amount": "1모", "matched_item_id": 105, "days_until_expiry": 2}
              ],
              "missing_ingredients": [
                {"name": "대파", "required_amount": "1대", "category": "VEGETABLE"$missingExtra},
                {"name": "애호박", "required_amount": "1/2개", "category": "VEGETABLE"$missingExtra}
              ]$menuExtra
            }
          ],
          "created_at": "2026-12-08T11:00:00Z"
        }
    """.trimIndent()

    /** 옛 서버: 가격 목록·예상 금액이 들어 있다. */
    private val withPrices = sample(
        missingExtra = """, "nearby_mart_options": [$priceOption], "online_shopping_options": [$onlineOption]""",
        menuExtra = """, "estimated_missing_cost_nearby_krw": 6200, "estimated_missing_cost_online_krw": 5480""",
    )

    /** 새 서버(키는 남기고 비움): 빈 목록·null. */
    private val withEmptyPrices = sample(
        missingExtra = """, "nearby_mart_options": [], "online_shopping_options": null""",
        menuExtra = """, "estimated_missing_cost_nearby_krw": null, "estimated_missing_cost_online_krw": null""",
    )

    /** 새 서버(키 자체가 없음). */
    private val withoutPriceKeys = sample(missingExtra = "", menuExtra = "")

    private fun parse(raw: String): MenuRecommendation =
        json.decodeFromString(MenuRecommendationDto.serializer(), raw).toMenuRecommendationDomain()

    private val added = mutableListOf<List<MissingIngredient>>()
    private val opened = mutableListOf<String>()

    private fun setCard(rec: MenuRecommendation) {
        rule.setScaledContent(fontScale) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RecommendedMenuCard(
                    recommendationId = rec.id,
                    serverMenuIndex = 0,
                    menu = rec.menus.single(),
                    fridgeOnly = rec.fridgeOnly,
                    requestMaxCookMinutes = null,
                    expanded = true,
                    onToggleExpanded = {},
                    onOpenUrl = { opened += it },
                    onPlayVideo = { _, _ -> },
                    onAddMissingToShopping = { _, _, selected, _ -> added += selected },
                    isAddingMissing = false,
                    activeItems = emptyList(),
                    onApplyCookedUsage = { _, _ -> true },
                    isApplyingCookedUsage = false,
                    onRecordCookedOnly = { true },
                )
            }
        }
    }

    /** 글자·읽어 주는 설명·누름 설명 어디든 [predicate] 에 걸리는 노드. */
    private fun anyLabel(description: String, predicate: (String) -> Boolean) = SemanticsMatcher(description) { node ->
        val config = node.config
        val labels = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            listOfNotNull(config.getOrNull(SemanticsActions.OnClick)?.label)
        labels.any(predicate)
    }

    private val priceAmount = Regex("""\d\s*원""")

    private fun assertNoPriceText() {
        // 찾는 방법이 실제로 글자·설명을 읽는지 먼저 확인한다
        rule.onAllNodes(anyLabel("'대파 장보기 선택' 포함") { it.contains("대파 장보기 선택") }, useUnmergedTree = true)
            .assertCountEquals(1)
        rule.onAllNodes(anyLabel("'대파 · 1대' 포함") { it.contains("대파 · 1대") }, useUnmergedTree = true)
            .assertCountEquals(1)
        rule.onAllNodes(anyLabel("금액(숫자+원)") { priceAmount.containsMatchIn(it) }, useUnmergedTree = true)
            .assertCountEquals(0)
        for (word in listOf("마트", "편의점", "인터넷 쇼핑", "최저가", "가격", "예상 약", "쿠팡", "도보 5분", "내일 도착")) {
            rule.onAllNodes(anyLabel("'$word' 포함") { it.contains(word) }, useUnmergedTree = true)
                .assertCountEquals(0)
        }
    }

    /** 부족 재료 이름·필요량과 장보기 담기는 그대로다. */
    private fun assertMissingIngredientsUsable() {
        rule.onNodeWithText("부족한 재료", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("대파 · 1대", useUnmergedTree = true).performScrollTo().assertTextFits()
        rule.onNodeWithText("애호박 · 1/2개", useUnmergedTree = true).performScrollTo().assertTextFits()
        rule.onNodeWithContentDescription("대파 장보기 선택").assertExists()
        rule.onNodeWithText("부족 재료 2개 장보기에 추가").performScrollTo().assertIsEnabled().performClick()
        assertEquals(listOf(listOf("대파", "애호박")), added.map { list -> list.map { it.name } })
    }

    @Test
    fun allThreeResponseShapes_parseToTheSameRecommendation() {
        val plain = parse(withoutPriceKeys)
        assertEquals(plain, parse(withPrices))
        assertEquals(plain, parse(withEmptyPrices))
        assertEquals(
            listOf(MissingIngredient("대파", "1대", "VEGETABLE"), MissingIngredient("애호박", "1/2개", "VEGETABLE")),
            plain.menus.single().missingIngredients,
        )
    }

    @Test
    fun responseWithPrices_showsNoPriceOrStoreText() {
        setCard(parse(withPrices))
        assertNoPriceText()
        assertMissingIngredientsUsable()
        // 가격 링크가 없으니 부족 재료 행을 눌러도 아무 주소도 열리지 않는다
        rule.onNodeWithText("대파 · 1대", useUnmergedTree = true).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(emptyList<String>(), opened)
        assertNoPriceText()
    }

    @Test
    fun responseWithoutPriceKeys_rendersTheSame() {
        setCard(parse(withoutPriceKeys))
        assertNoPriceText()
        assertMissingIngredientsUsable()
    }

    @Test
    fun responseWithEmptyPrices_rendersTheSame() {
        setCard(parse(withEmptyPrices))
        assertNoPriceText()
        assertMissingIngredientsUsable()
    }
}
