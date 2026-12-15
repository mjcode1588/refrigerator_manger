package com.fridge.manager.domain.menu

import org.junit.Assert.assertEquals
import org.junit.Test

class MissingShoppingMessageTest {
    @Test
    fun allAdded() {
        assertEquals("부족한 재료 2개를 장보기 리스트에 추가했습니다.", MissingShoppingMessage.format(2, emptyList()))
    }

    @Test
    fun someSkipped() {
        assertEquals(
            "부족한 재료 1개를 장보기 리스트에 추가했습니다. (이미 있는 2개는 건너뜀)",
            MissingShoppingMessage.format(1, listOf("두부", "대파")),
        )
    }

    @Test
    fun allSkipped() {
        assertEquals("선택한 재료는 이미 장보기 리스트에 있어요.", MissingShoppingMessage.format(0, listOf("두부")))
    }
}
