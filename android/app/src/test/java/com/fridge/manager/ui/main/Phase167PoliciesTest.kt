package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.StorageLocationNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 167: `전체` 재고 목록을 장소별로 나누는 규칙. */
class Phase167PoliciesTest {

    // 기본 구조: 주방 냉장고(1) > 냉장실(2)·냉동실(3), 팬트리(4)
    private val locations = listOf(
        loc(4, null, "팬트리", 1),
        loc(3, 1, "냉동실", 1),
        loc(1, null, "주방 냉장고", 0),
        loc(2, 1, "냉장실", 0),
    )

    @Test
    fun fridgeAndFreezerAreSeparateInManagedOrder() {
        val sections = InventorySections.group(
            listOf(item(10, 4), item(11, 3), item(12, 2), item(13, 2)),
            locations,
        )
        assertEquals(listOf("냉장실", "냉동실", "팬트리"), sections.map { it.title })
        assertEquals(listOf(listOf(12L, 13L), listOf(11L), listOf(10L)), sections.map { s -> s.items.map { it.id } })
        assertEquals("냉장실, 품목 2개", sections.first().speech)
    }

    @Test
    fun parentLocationComesBeforeItsChildren() {
        val sections = InventorySections.group(listOf(item(1, 2), item(2, 1)), locations)
        assertEquals(listOf("주방 냉장고", "냉장실"), sections.map { it.title })
    }

    @Test
    fun itemsWithoutKnownLocationGoLast() {
        val sections = InventorySections.group(listOf(item(1, 99), item(2, 4)), locations)
        assertEquals(listOf("팬트리", InventorySection.UNKNOWN_TITLE), sections.map { it.title })
        assertNull(sections.last().location)
    }

    @Test
    fun sameNameShowsParentToTellApart() {
        val two = locations + loc(5, null, "김치냉장고", 2) + loc(6, 5, "냉장실", 0)
        val sections = InventorySections.group(listOf(item(1, 2), item(2, 6), item(3, 3)), two)
        assertEquals(listOf("주방 냉장고", null, "김치냉장고"), sections.map { it.parentPath })
        assertEquals("김치냉장고 냉장실, 품목 1개", sections.last().speech)
    }

    @Test
    fun everyItemAppearsOnceEvenWithBrokenParents() {
        val cyclic = listOf(loc(1, 2, "가", 0), loc(2, 1, "나", 0), loc(3, 77, "다", 0))
        val items = listOf(item(1, 1), item(2, 2), item(3, 3), item(4, 8))
        val sections = InventorySections.group(items, cyclic)
        assertEquals(setOf(1L, 2L, 3L, 4L), sections.flatMap { it.items }.map { it.id }.toSet())
        assertEquals(4, sections.sumOf { it.items.size })
        assertEquals(sections.size, sections.map { it.key }.toSet().size)
    }

    @Test
    fun urgentItemsAreCountedInHeader() {
        val soon = item(1, 2).copy(expiryState = ExpiryState.EXPIRING_SOON)
        val expired = item(2, 2).copy(expiryState = ExpiryState.EXPIRED)
        val section = InventorySections.group(listOf(soon, expired, item(3, 2)), locations).single()
        assertEquals(2, section.urgentCount)
        assertEquals("냉장실, 품목 3개, 임박·만료 2개", section.speech)
    }

    @Test
    fun foldingIsIgnoredWhileFiltering() {
        val section = InventorySections.group(listOf(item(1, 2)), locations).single()
        val folded = InventorySectionFolding.toggle(emptyList(), section.key)
        assertTrue(InventorySectionFolding.isCollapsed(section, folded, filtering = false))
        assertEquals(false, InventorySectionFolding.isCollapsed(section, folded, filtering = true))
        assertTrue(InventorySectionFolding.toggle(folded, section.key).isEmpty())
    }

    @Test
    fun noItemsMeansNoSections() {
        assertTrue(InventorySections.group(emptyList(), locations).isEmpty())
    }

    private fun loc(id: Long, parentId: Long?, name: String, sortOrder: Int) = StorageLocationNode(
        id = id, householdId = 1, parentId = parentId, name = name, storageType = "FRIDGE",
        icon = null, sortOrder = sortOrder, depth = if (parentId == null) 0 else 1, fullPath = name,
    )

    private fun item(id: Long, locationId: Long) = FoodItem(
        id = id, householdId = 1, locationId = locationId, locationPath = "", name = "품목$id", category = "ETC",
        quantity = 1.0, unit = "개", expiryDate = null, expiryType = "USE_BY", dDay = null,
        expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null,
    )
}
