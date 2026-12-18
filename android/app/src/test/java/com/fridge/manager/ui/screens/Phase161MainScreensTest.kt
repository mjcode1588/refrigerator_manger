package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.fridge.manager.core.network.CreateItemRequest
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.ItemLot
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.components.effectiveCategories
import com.fridge.manager.ui.main.AddItemDraftState
import com.fridge.manager.ui.main.ExpiryBadgeSpeech
import com.fridge.manager.ui.main.ExpiryDatePicker
import com.fridge.manager.ui.main.FrequentItem
import com.fridge.manager.ui.main.FrequentItemRanking
import com.fridge.manager.ui.main.InputFieldLabels
import com.fridge.manager.ui.main.LargeFontRowLayout
import com.fridge.manager.ui.main.QuantityDirectInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phase 161: 매일 쓰는 화면 ① — 재고 목록 줄·상세 묶음 줄, 새 품목 등록(자주 등록한 품목 칩·묶음 줄 날짜 칸·달력·
 * 수량 직접 입력·빠른 칩·점 날짜 → ISO 등록 요청)을 글꼴 1.0·2.0에서 그려 확인한다(3.78절 방식).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase161MainScreensTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL
    }

    @get:Rule
    val rule = createComposeRule()

    private val stacked get() = LargeFontRowLayout.useStackedRow(fontScale)

    private fun SemanticsNodeInteraction.assertInsideScreenWidth(): SemanticsNodeInteraction {
        val rootRight = rule.onRoot().getUnclippedBoundsInRoot().right
        val bounds = getUnclippedBoundsInRoot()
        assertTrue("화면 밖: $bounds (화면 폭 $rootRight)", bounds.left >= 0.dp && bounds.right <= rootRight + 0.5.dp)
        return this
    }

    private fun SemanticsNodeInteraction.bounds() = getUnclippedBoundsInRoot()

    /** 누르면 [label] 동작(화면 읽기 `… 하려면 두 번 탭`)이 있는 노드. */
    private fun hasClickLabel(label: String) = SemanticsMatcher("onClickLabel '$label'") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 130·158: 재고 목록 줄
    // ---------------------------------------------------------------------------------------------

    @Test
    fun inventoryRow_nameBadgeSpeechAndClickLabel() {
        val clicked = mutableListOf<Long>()
        val categories = effectiveCategories(emptyList())
        rule.setScaledContent(fontScale) {
            Column {
                InventoryItemRow(
                    item = food(1, "우유", ExpiryState.EXPIRING_SOON, dDay = 3),
                    locationLabel = "냉장실",
                    availableCategories = categories,
                    onClick = { clicked += 1L },
                )
                InventoryItemRow(
                    item = food(2, "두부", ExpiryState.EXPIRED, dDay = -2),
                    locationLabel = "냉장실",
                    availableCategories = categories,
                    onClick = { clicked += 2L },
                )
            }
        }

        // 이름: 보이고 잘리지 않음
        rule.onNodeWithText("우유", useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        rule.onNodeWithText("두부", useUnmergedTree = true).assertIsDisplayed().assertTextFits()
        rule.assertTextsFit("냉장실 · 1개")

        // Phase 158: 배지는 `D-3` 대신 `유통기한 3일 남음`·`유통기한 2일 지남`으로 읽힌다
        val soon = rule.onNodeWithContentDescription("유통기한 3일 남음", useUnmergedTree = true)
            .assertIsDisplayed().assertInsideScreenWidth()
        val expired = rule.onNodeWithContentDescription("유통기한 2일 지남", useUnmergedTree = true)
            .assertIsDisplayed().assertInsideScreenWidth()
        // 배지 글자(`D-3 유통기한`)는 화면 읽기(병합한 줄)에 읽히지 않는다
        rule.onNode(hasText("D-3 유통기한")).assertDoesNotExist()

        // Phase 130: 큰 글씨면 배지가 이름 아래 줄, 기본이면 이름 오른쪽
        val name = rule.onNodeWithText("우유", useUnmergedTree = true).bounds()
        val badge = soon.bounds()
        if (stacked) {
            assertTrue("배지가 이름 아래 줄이어야 함: 이름 $name, 배지 $badge", badge.top >= name.bottom - 0.5.dp)
        } else {
            assertTrue("배지가 이름 오른쪽이어야 함: 이름 $name, 배지 $badge", badge.left >= name.right)
        }
        assertTrue(expired.bounds().top > badge.top)

        // Phase 158: 줄은 버튼이며 누르면 `상세 보기`
        val row = rule.onNode(hasText("우유") and hasClickAction())
        row.assert(hasClickLabel(ExpiryBadgeSpeech.ROW_CLICK_LABEL)).assertIsDisplayed().assertInsideScreenWidth()
        // 병합한 줄은 이름과 배지 문구를 함께 읽는다
        row.assert(hasContentDescription("유통기한 3일 남음"))
        row.performClick()
        rule.onNode(hasText("두부") and hasClickAction()).assert(hasClickLabel(ExpiryBadgeSpeech.ROW_CLICK_LABEL)).performClick()
        assertEquals(listOf(1L, 2L), clicked)
    }

    @Test
    fun inventoryRow_longNameIsEllipsizedNotClipped() {
        val longName = "유기농 무항생제 특란 30구 한 판 대용량 묶음 상품"
        rule.setScaledContent(fontScale) {
            InventoryItemRow(
                item = food(1, longName, ExpiryState.SAFE, dDay = 12),
                locationLabel = "냉장고 문칸 위쪽 선반",
                availableCategories = effectiveCategories(emptyList()),
                onClick = {},
            )
        }
        // 이름은 한 줄 말줄임으로 정해 둔 글자 — 넘치면 `…`로 끝나야 하고 말줄임 없이 잘리면 안 된다
        val ellipsized = rule.onNodeWithText(longName, useUnmergedTree = true).assertSingleLineFitsOrEllipsized()
        assertTrue("긴 이름은 360dp 화면에서 말줄임돼야 함", ellipsized)
        rule.onNodeWithText("냉장고 문칸 위쪽 선반 · 1개", useUnmergedTree = true).assertSingleLineFitsOrEllipsized()
        rule.onNodeWithContentDescription("유통기한 12일 남음", useUnmergedTree = true).assertIsDisplayed()
            .assertInsideScreenWidth()
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 158: 상세 시트 묶음 줄 — 큰 글씨면 유통기한이 수량 아래 줄
    // ---------------------------------------------------------------------------------------------

    @Test
    fun itemLotRow_expiryOnOwnLineAtLargeFont() {
        val item = food(1, "우유", ExpiryState.SAFE, dDay = 28).copy(
            quantity = 3.0,
            lots = listOf(
                ItemLot(id = 11, quantity = 1.0, expiryDate = "2027-01-15", dDay = 28, expiryState = ExpiryState.SAFE),
                ItemLot(id = 12, quantity = 2.0, expiryDate = "2027-02-03", dDay = 47, expiryState = ExpiryState.SAFE),
            ),
        )
        rule.setScaledContent(fontScale) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ItemLotSection(
                    item = item,
                    callbacks = ItemLotCallbacks(
                        onConsumeLot = { _, _, _, _ -> },
                        onOpenLot = { _, _, _ -> },
                        onUpdateLot = { _, _, _ -> },
                        onDiscardLot = { _, _ -> },
                        onAddLot = { _, _ -> },
                    ),
                )
            }
        }

        rule.onNodeWithText("묶음 2개").assertIsDisplayed()
        listOf("1개" to "~1/15 · D-28", "2개" to "~2/3 · D-47").forEach { (qty, expiry) ->
            val q = rule.onNodeWithText(qty, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                .assertTextFits().bounds()
            val e = rule.onNodeWithText(expiry, useUnmergedTree = true).assertIsDisplayed().assertTextFits()
                .assertInsideScreenWidth().bounds()
            if (stacked) {
                assertTrue("유통기한이 수량 아래 줄이어야 함: 수량 $q, 기한 $e", e.top >= q.bottom - 0.5.dp)
                assertEquals("다음 줄은 왼쪽 정렬", q.left.value, e.left.value, 1f)
            } else {
                // 같은 줄(세로 가운데가 겹침), 기한은 오른쪽 끝
                assertTrue("기한이 수량과 같은 줄이어야 함: 수량 $q, 기한 $e", e.top < q.bottom && e.bottom > q.top)
                assertTrue(e.left > q.right)
            }
        }
        // 묶음 줄은 버튼(펼치기)
        rule.onNode(hasText("~1/15 · D-28") and hasClickAction()).assertHasClickAction()
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 144·155·157: 새 품목 등록
    // ---------------------------------------------------------------------------------------------

    private val locations = listOf(
        StorageLocationNode(1, 1, null, "냉장고", "FRIDGE", null, 0, 0, "냉장고"),
        StorageLocationNode(2, 1, 1, "냉장실", "FRIDGE", null, 0, 1, "냉장고 > 냉장실"),
    )

    private fun setAddItem(
        draft: AddItemDraftState,
        frequent: List<FrequentItem> = emptyList(),
        onSubmit: (CreateItemRequest) -> Unit = {},
    ) {
        rule.setScaledContent(fontScale) {
            AddItemScreen(
                householdName = "우리집",
                draft = draft,
                categories = emptyList(),
                flatLocations = locations,
                onSubmit = { request, _ -> onSubmit(request) },
                onGoToInventory = {},
                frequentItems = frequent,
            )
        }
    }

    /** 등록 폼(세로 스크롤)을 [matcher] 노드의 아래쪽이 보일 만큼 내린다(가로 스크롤 안 노드용). */
    private fun scrollFormTo(matcher: SemanticsMatcher) {
        val form = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        val formBottom = form.bounds().bottom
        val target = rule.onNode(matcher).bounds()
        val delta = target.bottom - formBottom + 8.dp
        if (delta > 0.dp) {
            val px = with(rule.density) { delta.toPx() }
            form.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, px) }
            rule.waitForIdle()
        }
    }

    @Test
    fun addItem_frequentChipsFillDraft() {
        val draft = AddItemDraftState()
        setAddItem(
            draft,
            frequent = listOf(
                FrequentItem("두부", "ETC", locationId = 2, unit = "모", quantity = 1.0, count = 5, lastAtMs = 2),
                FrequentItem("우유", "ETC", locationId = 2, unit = "개", quantity = 2.0, count = 3, lastAtMs = 1),
            ),
        )
        rule.onNodeWithText(FrequentItemRanking.TITLE).performScrollTo().assertIsDisplayed()
        rule.assertTextsFit(FrequentItemRanking.TITLE)
        // 칩 줄은 가로 스크롤 — `performScrollTo`는 가로만 움직이므로 세로 폼도 칩 줄까지 내린다
        scrollFormTo(hasText("우유") and hasClickAction())
        rule.onNode(hasText("우유") and hasClickAction()).performScrollTo().assertIsDisplayed()
        rule.onNode(hasText("두부") and hasClickAction()).performScrollTo().assertIsDisplayed()
            .assertInsideScreenWidth().performClick()
        rule.waitForIdle()
        assertEquals("두부", draft.name)
        assertEquals("모", draft.unit)
        assertEquals(2L, draft.locationId)
        // 칩 글자(한 줄 말줄임)는 짧은 이름이면 다 보인다
        rule.onNodeWithText("우유", useUnmergedTree = true).assertTextFits()
    }

    @Test
    fun addItem_lotRowDateFieldAndCalendarDialog() {
        val draft = AddItemDraftState()
        setAddItem(draft)
        rule.onNodeWithContentDescription(InputFieldLabels.EXPIRY_DATE).performScrollTo().assertIsDisplayed()
            .assertInsideScreenWidth()
        val calendar = rule.onNode(hasContentDescription(ExpiryDatePicker.OPEN_DESCRIPTION) and hasClickAction())
        calendar.performScrollTo().assertIsDisplayed().assertInsideScreenWidth()
        // 달력 버튼은 48dp 누름 영역
        calendar.assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp)
        calendar.performClick()
        // 달력 창: 확인·취소
        rule.onNode(hasText(ExpiryDatePicker.CONFIRM_LABEL) and hasClickAction()).assertIsDisplayed()
        rule.onNode(hasText(ExpiryDatePicker.CANCEL_LABEL) and hasClickAction()).assertIsDisplayed().performClick()
        rule.onNode(hasText(ExpiryDatePicker.CONFIRM_LABEL) and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun addItem_quantityTapToTypeAndQuickChips() {
        val draft = AddItemDraftState()
        setAddItem(draft)

        // 숫자를 눌러 직접 입력(소수)
        rule.onNode(hasClickLabel(QuantityDirectInput.EDIT_DESCRIPTION_PREFIX)).performScrollTo().assertIsDisplayed()
            .assertInsideScreenWidth().performClick()
        val field = rule.onNodeWithContentDescription(QuantityDirectInput.FIELD_DESCRIPTION)
        field.assertIsDisplayed().performTextReplacement("1.5")
        field.performImeAction()
        rule.waitForIdle()
        assertEquals(1.5, draft.quantity, 1e-9)
        rule.onNodeWithContentDescription(QuantityDirectInput.FIELD_DESCRIPTION).assertDoesNotExist()
        rule.onNodeWithText("1.5", useUnmergedTree = true).assertIsDisplayed().assertTextFits()

        // 단위 `g` 빠른 칩 100·500·1000
        rule.runOnIdle { draft.updateUnit("g") }
        listOf("100g", "500g", "1000g").forEach { label ->
            rule.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsDisplayed().assertInsideScreenWidth()
        }
        rule.assertTextsFit("100g", "500g", "1000g")
        rule.onNodeWithContentDescription(QuantityDirectInput.chipDescription(500.0, "g")).performClick()
        rule.waitForIdle()
        assertEquals(500.0, draft.quantity, 1e-9)

        // 단위 `kg` 빠른 칩 0.5·1·2
        rule.runOnIdle { draft.updateUnit("kg") }
        rule.onNode(hasText("1000g") and hasClickAction()).assertDoesNotExist()
        listOf("0.5kg", "1kg", "2kg").forEach { label ->
            rule.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsDisplayed().assertInsideScreenWidth()
        }
        rule.assertTextsFit("0.5kg", "1kg", "2kg")
        rule.onNodeWithContentDescription(QuantityDirectInput.chipDescription(2.0, "kg")).performClick()
        rule.waitForIdle()
        assertEquals(2.0, draft.quantity, 1e-9)
    }

    @Test
    fun addItem_dottedDateSubmitsIsoDate() {
        val draft = AddItemDraftState()
        val requests = mutableListOf<CreateItemRequest>()
        setAddItem(draft, onSubmit = { requests += it })
        rule.runOnIdle { draft.name = "우유" }

        // Phase 157: 칸에서 나가기 전(점 날짜 그대로) 바로 `등록하기`를 눌러도 요청은 `YYYY-MM-DD`
        rule.onNodeWithContentDescription(InputFieldLabels.EXPIRY_DATE).performScrollTo().performTextReplacement("2099.1.15")
        rule.runOnIdle { assertEquals("2099.1.15", draft.expiryDate) }
        // `등록하기`는 아래 고정 줄(스크롤 밖)
        rule.onNode(hasText("등록하기") and hasClickAction()).assertIsDisplayed().assertInsideScreenWidth()
            .performClick()
        rule.waitForIdle()

        val request = requests.single()
        assertEquals("우유", request.name)
        assertEquals("2099-01-15", request.expiryDate)
        assertNull(request.lots)
        rule.assertTextsFit("등록하기")
    }

    // ---------------------------------------------------------------------------------------------
    // 가짜 데이터
    // ---------------------------------------------------------------------------------------------

    private fun food(id: Long, name: String, state: ExpiryState, dDay: Int?) = FoodItem(
        id = id,
        householdId = 1,
        locationId = 2,
        locationPath = "냉장고 > 냉장실",
        name = name,
        category = "ETC",
        quantity = 1.0,
        unit = "개",
        expiryDate = "2026-12-21",
        expiryType = "BEST_BEFORE",
        dDay = dDay,
        expiryState = state,
        status = "ACTIVE",
        memo = null,
    )
}
