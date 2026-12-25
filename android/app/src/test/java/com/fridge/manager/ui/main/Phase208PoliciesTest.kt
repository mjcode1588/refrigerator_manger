package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.ShoppingItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Phase208PoliciesTest {
    private fun shopping(name: String, quantity: Double = 1.0, unit: String = "개", memo: String? = null, purchased: Boolean = false) =
        ShoppingItem(
            id = name.hashCode().toLong(), householdId = 1, name = name, category = "기타", quantity = quantity,
            unit = unit, memo = memo, isPurchased = purchased, purchasedBy = null, purchasedByNickname = null,
            purchasedAt = null, createdBy = 1, createdAt = "", updatedAt = "",
        )

    @Test
    fun `share text lists only what is still to buy`() {
        val text = ShoppingShareText.build(
            listOf(
                shopping("우유", 2.0, "팩"),
                shopping("달걀", 1.0, "판", memo = " 왕란 "),
                shopping("두부", purchased = true),
            ),
        )
        assertEquals("장보기 (2개)\n- 우유 2팩\n- 달걀 1판 (왕란)", text)
        assertNull(ShoppingShareText.build(listOf(shopping("두부", purchased = true))))
        assertNull(ShoppingShareText.build(emptyList()))
    }

    @Test
    fun `already-have hint prefers the list and matches exact names only`() {
        val stock = listOf("우유" to "냉장실 > 문쪽 · 2개", "우유" to "김치냉장고 · 1개", "두유" to "실온 · 3개")
        assertEquals(ShoppingAlreadyHave.ON_LIST, ShoppingAlreadyHave.hint(" 우유 ", listOf("우유"), stock))
        assertEquals("냉장고에 있어요 · 냉장실 > 문쪽 · 2개 외 1곳", ShoppingAlreadyHave.hint("우유", emptyList(), stock))
        assertEquals("냉장고에 있어요 · 실온 · 3개", ShoppingAlreadyHave.hint("두유", emptyList(), stock))
        assertNull(ShoppingAlreadyHave.hint("우", emptyList(), stock))
        assertNull(ShoppingAlreadyHave.hint("", listOf(""), stock))
        assertNull(ShoppingAlreadyHave.hint("치즈", listOf("우유"), stock))
    }
}
