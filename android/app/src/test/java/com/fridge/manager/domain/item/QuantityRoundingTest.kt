package com.fridge.manager.domain.item

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 79: 큰 수량·NaN, 쉼표 소수 입력. */
class QuantityRoundingTest {
    @Test
    fun `round2 keeps quantities above Int range`() {
        assertEquals(30_000_000.0, ConsumePresets.round2(30_000_000.0), 0.0)
        assertEquals(99_999_999.99, ConsumePresets.round2(99_999_999.99), 0.0)
        assertEquals(12_345_678.91, ConsumePresets.round2(12_345_678.906), 0.0)
    }

    @Test
    fun `round2 uses half-even like server q2`() {
        assertEquals(0.12, ConsumePresets.round2(0.125), 0.0)
        assertEquals(0.14, ConsumePresets.round2(0.135), 0.0)
        assertEquals(2.5, ConsumePresets.round2(2.5), 0.0)
        assertEquals(1.0, ConsumePresets.round2(0.999), 0.0)
    }

    @Test
    fun `round2 does not crash on non finite values`() {
        assertTrue(ConsumePresets.round2(Double.NaN).isNaN())
        assertEquals(Double.POSITIVE_INFINITY, ConsumePresets.round2(Double.POSITIVE_INFINITY), 0.0)
    }

    @Test
    fun `formatQuantity avoids exponent notation and Int overflow`() {
        assertEquals("99999999.99", ConsumePresets.formatQuantity(99_999_999.99))
        assertEquals("30000000", ConsumePresets.formatQuantity(30_000_000.0))
        assertEquals("100", ConsumePresets.formatQuantity(100.0))
        assertEquals("2.5", ConsumePresets.formatQuantity(2.5))
        assertEquals("0", ConsumePresets.formatQuantity(0.0))
        assertEquals("0.33", ConsumePresets.formatQuantity(1.0 / 3.0))
    }

    @Test
    fun `parseQuantity accepts plain and comma decimals`() {
        assertEquals(1.5, ConsumePresets.parseQuantity("1.5")!!, 0.0)
        assertEquals(1.5, ConsumePresets.parseQuantity(" 1,5 ")!!, 0.0)
        assertEquals(0.25, ConsumePresets.parseQuantity("0,25")!!, 0.0)
        assertEquals(3.0, ConsumePresets.parseQuantity("3")!!, 0.0)
        assertEquals(-1.0, ConsumePresets.parseQuantity("-1")!!, 0.0)
        assertEquals(0.5, ConsumePresets.parseQuantity(".5")!!, 0.0)
    }

    @Test
    fun `parseQuantity rejects non finite and ambiguous input`() {
        for (text in listOf("NaN", "Infinity", "-Infinity", "1e3", "1,000", "1,2,3", "1.5,0", "", "abc", "0x10", "1d", "1f")) {
            assertNull(text, ConsumePresets.parseQuantity(text))
        }
    }

    @Test
    fun `lot input rejects NaN instead of crashing`() {
        val result = ItemLots.buildAddLotInput("NaN", "", "", "USE_BY")
        assertTrue(result is LotInputResult.Invalid)
        val ok = ItemLots.buildAddLotInput("1,5", "", "", "USE_BY") as LotInputResult.Ok
        assertEquals(1.5, ok.value.quantity, 0.0)
    }
}
