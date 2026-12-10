package com.fridge.manager.domain.item

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsumePresetsTest {
    @Test
    fun `김 3개 - 1개 중 반을 먹으면 2_5개 남음`() {
        val groups = ConsumePresets.build(3.0, "개")
        val half = groups.perUnit.single { it.key == "unit_half" }
        assertEquals(0.5, half.consumed, 0.0)
        assertEquals("2.5개 남음", half.subtitle)
        assertEquals(listOf("1/4", "반", "1개 다"), groups.perUnit.map { it.title })
    }

    @Test
    fun `1개 단위 줄이 보이면 전체 기준 이름을 구분한다`() {
        val groups = ConsumePresets.build(3.0, "봉")
        assertEquals(listOf("전체 1/4", "전체 절반", "전체 3/4", "전부 먹음"), groups.whole.map { it.title })
        assertEquals(1.5, groups.whole.single { it.key == "whole_half" }.consumed, 0.0)
        assertEquals("1봉 다", groups.perUnit.last().title)
    }

    @Test
    fun `수량이 1 이하이면 1개 단위 줄 없이 기존 이름 유지`() {
        for (qty in listOf(1.0, 0.5)) {
            val groups = ConsumePresets.build(qty, "개")
            assertTrue(groups.perUnit.isEmpty())
            assertEquals(listOf("1/4 먹음", "절반 먹음", "3/4 먹음", "전부 먹음"), groups.whole.map { it.title })
        }
    }

    @Test
    fun `무게 부피 단위는 1개 단위 줄을 보여주지 않는다`() {
        for (unit in listOf("g", " KG ", "ml", "mL", "L", "cc", "그램", "리터")) {
            assertTrue(unit, ConsumePresets.build(500.0, unit).perUnit.isEmpty())
        }
        assertFalse(ConsumePresets.isCountableUnit("g"))
        assertTrue(ConsumePresets.isCountableUnit("팩"))
    }

    @Test
    fun `1개 단위 프리셋은 현재 수량 이하이면 모두 보이고 남는 양을 표시한다`() {
        // 명세: 먹은 양이 현재 수량을 "넘는" 프리셋만 숨긴다. 1.2개면 1/4·반·1개 다 모두 유효.
        val groups = ConsumePresets.build(1.2, "개")
        assertEquals(listOf("unit_quarter", "unit_half", "unit_whole"), groups.perUnit.map { it.key })
        assertEquals("0.7개 남음", groups.perUnit[1].subtitle)
        assertEquals("0.2개 남음", groups.perUnit[2].subtitle)
    }

    @Test
    fun `단위가 비어 있으면 개로 표시`() {
        val groups = ConsumePresets.build(2.0, "  ")
        assertEquals("개", groups.unitLabel)
        assertEquals("1개 다", groups.perUnit.last().title)
        assertEquals("1개 남음", groups.perUnit.last().subtitle)
    }
}
