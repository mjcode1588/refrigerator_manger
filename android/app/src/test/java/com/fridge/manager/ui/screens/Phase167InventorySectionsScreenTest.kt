package com.fridge.manager.ui.screens

import android.app.Application
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.StorageLocationNode
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Phase 167: 재고 화면 `전체`는 장소 머리글로 나뉘고, 장소를 고르면 머리글이 없다(글꼴 1.0·2.0). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase167InventorySectionsScreenTest(private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "fontScale={0}")
        fun params(): List<Array<Any>> = FontScales.ALL
    }

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun allTabIsSplitByLocationAndSingleLocationIsNot() {
        val fridge = loc(1, null, "주방 냉장고", 0)
        val cold = loc(2, 1, "냉장실", 0)
        val freezer = loc(3, 1, "냉동실", 1)
        val pantry = loc(4, null, "팬트리", 1)
        rule.setScaledContent(fontScale) {
            InventoryScreen(
                households = listOf(HouseholdInfo(1, "우리집 냉장고", "OWNER")),
                currentHouseholdId = 1,
                categories = emptyList(),
                locationsTree = listOf(fridge.copy(children = listOf(cold, freezer)), pantry),
                flatLocations = listOf(fridge, cold, freezer, pantry),
                items = listOf(item(1, 4, "라면"), item(2, 3, "만두"), item(3, 2, "우유"), item(4, 2, "두부")),
                expiringOnlyInitial = false,
                onSwitchHousehold = {},
                onUpdateHouseholdName = {},
                onCreateLocation = { _, _, _, _ -> },
                onUpdateLocation = { _, _, _, _, _, _ -> },
                onSwapLocationOrder = { _, _ -> },
                onDeleteLocation = { _, _, _, _ -> },
                onOpenAddItem = {},
                onUpdateItem = { _, _, _, _ -> },
                onAdjustQuantity = { _, _ -> },
                onMoveItem = { _, _ -> },
                onConsumeItem = { _, _, _, _ -> },
                onDiscardItem = {},
            )
        }

        val coldHeader = rule.onNode(isHeading().and(hasContentDescription("냉장실, 품목 2개"))).assertIsDisplayed()
        assertTrue(coldHeader.getUnclippedBoundsInRoot().bottom <= top("우유"))
        // Phase 172: 머리글을 누르면 그 장소만 접히고, 다시 누르면 펼쳐진다
        coldHeader.assertHeightIsAtLeast(48.dp).performClick()
        rule.onNodeWithText("우유", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("만두", useUnmergedTree = true).assertExists()
        coldHeader.assert(hasStateDescription("접힘")).performClick()
        rule.onNodeWithText("우유", useUnmergedTree = true).assertExists()

        // Phase 254: 장소 칩 줄이 목록 밖(위쪽 고정)으로 나와, 첫 스크롤 노드가 칩 줄이다 — 세로 목록을 짚어 찾는다
        val list = rule.inventoryList()
        list.performScrollToNode(hasText("만두"))
        assertTrue(headerTop("냉동실, 품목 1개") < top("만두"))
        list.performScrollToNode(hasText("라면"))
        rule.onNodeWithContentDescription("팬트리, 품목 1개").assertIsDisplayed()
        // 머리글에 장소가 있으니 줄에는 수량만
        rule.onNodeWithText("팬트리 · 1개", useUnmergedTree = true).assertDoesNotExist()

        // 장소 하나를 고르면 머리글 없이 줄에 장소 이름
        // Phase 254: 칩은 고정된 가로 줄에 있다(세로 목록을 올릴 필요 없음)
        rule.inventoryZoneRow().performScrollToNode(hasText("팬트리"))
        rule.onNodeWithText("팬트리").assertIsDisplayed().performClick()
        rule.onNodeWithContentDescription("팬트리, 품목 1개").assertDoesNotExist()
        rule.onNodeWithText("팬트리 · 1개", useUnmergedTree = true).assertExists()
    }

    private fun top(text: String) = rule.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot().top

    private fun headerTop(description: String) =
        rule.onNodeWithContentDescription(description).getUnclippedBoundsInRoot().top

    private fun loc(id: Long, parentId: Long?, name: String, sortOrder: Int) = StorageLocationNode(
        id = id, householdId = 1, parentId = parentId, name = name, storageType = "FRIDGE",
        icon = null, sortOrder = sortOrder, depth = if (parentId == null) 0 else 1, fullPath = name,
    )

    private fun item(id: Long, locationId: Long, name: String) = FoodItem(
        id = id, householdId = 1, locationId = locationId, locationPath = "", name = name, category = "ETC",
        quantity = 1.0, unit = "개", expiryDate = null, expiryType = "USE_BY", dDay = null,
        expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null,
    )
}
