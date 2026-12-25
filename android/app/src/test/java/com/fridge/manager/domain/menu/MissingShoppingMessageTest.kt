package com.fridge.manager.domain.menu

import org.junit.Assert.assertEquals
import org.junit.Test

class MissingShoppingMessageTest {
    @Test
    fun allAdded() {
        assertEquals("부족한 재료 2개를 장보기 목록에 추가했어요.", MissingShoppingMessage.format(2, emptyList()))
    }

    @Test
    fun someSkipped() {
        assertEquals(
            "부족한 재료 1개를 장보기 목록에 추가했어요. (이미 있는 2개는 건너뜀)",
            MissingShoppingMessage.format(1, listOf("두부", "대파")),
        )
    }

    @Test
    fun allSkipped() {
        assertEquals("선택한 재료는 이미 장보기 목록에 있어요.", MissingShoppingMessage.format(0, listOf("두부")))
    }
}
