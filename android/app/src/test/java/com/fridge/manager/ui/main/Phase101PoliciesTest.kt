package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase101PoliciesTest {

    @Test
    fun `재고 화면 이름 변경 - 방장만 열 수 있고 구성원·역할 모름은 안내와 함께 비활성`() {
        val owner = InventoryHouseholdRename.entry("OWNER")
        assertTrue(owner.enabled)
        assertNull(owner.hint)
        assertTrue(InventoryHouseholdRename.entry("owner").enabled)

        for (role in listOf("MEMBER", null, "", "UNKNOWN")) {
            val entry = InventoryHouseholdRename.entry(role)
            assertFalse(entry.enabled)
            assertEquals("방장만 변경할 수 있어요", entry.hint)
            assertFalse(InventoryHouseholdRename.canOpenDialog(role))
        }
        assertTrue(InventoryHouseholdRename.canOpenDialog("OWNER"))
    }

    @Test
    fun `순서 버튼 - 진행 중이면 위·아래 모두 비활성`() {
        assertTrue(ReorderButtons.canMoveUp(1, isReordering = false))
        assertFalse(ReorderButtons.canMoveUp(1, isReordering = true))
        assertTrue(ReorderButtons.canMoveDown(0, lastIndex = 2, isReordering = false))
        assertFalse(ReorderButtons.canMoveDown(0, lastIndex = 2, isReordering = true))
    }

    @Test
    fun `순서 버튼 - 처음은 위로, 끝은 아래로 못 감`() {
        assertFalse(ReorderButtons.canMoveUp(0, isReordering = false))
        assertFalse(ReorderButtons.canMoveDown(2, lastIndex = 2, isReordering = false))
        assertFalse(ReorderButtons.canMoveDown(-1, lastIndex = 2, isReordering = false))
        // 하나뿐이면 둘 다 막힘
        assertFalse(ReorderButtons.canMoveUp(0, isReordering = false))
        assertFalse(ReorderButtons.canMoveDown(0, lastIndex = 0, isReordering = false))
    }
}
