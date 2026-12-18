package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 159 — 장보기 행 위치(첫·가운데·끝·하나)에 따른 모서리·구분선, 구역별 지연 목록 키. */
class Phase159PoliciesTest {

    @Test
    fun single_row_rounds_all_corners_without_divider() {
        val p = ShoppingRowPosition.of(0, 1)
        assertEquals(ShoppingRowPosition.SINGLE, p)
        assertTrue(p.roundTop)
        assertTrue(p.roundBottom)
        assertFalse(p.showDividerBelow)
    }

    @Test
    fun first_row_rounds_top_only_and_has_divider() {
        val p = ShoppingRowPosition.of(0, 3)
        assertEquals(ShoppingRowPosition.FIRST, p)
        assertTrue(p.roundTop)
        assertFalse(p.roundBottom)
        assertTrue(p.showDividerBelow)
    }

    @Test
    fun middle_row_is_square_and_has_divider() {
        val p = ShoppingRowPosition.of(1, 3)
        assertEquals(ShoppingRowPosition.MIDDLE, p)
        assertFalse(p.roundTop)
        assertFalse(p.roundBottom)
        assertTrue(p.showDividerBelow)
    }

    @Test
    fun last_row_rounds_bottom_only_without_divider() {
        val p = ShoppingRowPosition.of(2, 3)
        assertEquals(ShoppingRowPosition.LAST, p)
        assertFalse(p.roundTop)
        assertTrue(p.roundBottom)
        assertFalse(p.showDividerBelow)
    }

    @Test
    fun two_rows_are_first_and_last() {
        assertEquals(ShoppingRowPosition.FIRST, ShoppingRowPosition.of(0, 2))
        assertEquals(ShoppingRowPosition.LAST, ShoppingRowPosition.of(1, 2))
    }

    @Test
    fun large_list_has_one_first_one_last_and_dividers_between() {
        val count = 500
        val positions = (0 until count).map { ShoppingRowPosition.of(it, count) }
        assertEquals(1, positions.count { it == ShoppingRowPosition.FIRST })
        assertEquals(1, positions.count { it == ShoppingRowPosition.LAST })
        assertEquals(count - 2, positions.count { it == ShoppingRowPosition.MIDDLE })
        assertEquals(count - 1, positions.count { it.showDividerBelow })
    }

    @Test
    fun out_of_range_index_clamps_to_nearest_end() {
        assertEquals(ShoppingRowPosition.FIRST, ShoppingRowPosition.of(-1, 3))
        assertEquals(ShoppingRowPosition.LAST, ShoppingRowPosition.of(9, 3))
        assertEquals(ShoppingRowPosition.SINGLE, ShoppingRowPosition.of(0, 0))
    }

    @Test
    fun section_keys_do_not_collide_for_same_id() {
        assertEquals("u-7", ShoppingListKeys.unpurchased(7L))
        assertEquals("p-7", ShoppingListKeys.purchased(7L))
        assertNotEquals(ShoppingListKeys.unpurchased(7L), ShoppingListKeys.purchased(7L))
    }
}
