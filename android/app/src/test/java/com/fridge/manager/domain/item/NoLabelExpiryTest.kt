package com.fridge.manager.domain.item

import com.fridge.manager.ui.main.AiAnswerClipboard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Phase 169: 기한 표시가 없는 식재료의 프롬프트와 기한 계산. */
class NoLabelExpiryTest {
    private val today = LocalDate.of(2026, 12, 22)

    private fun prompt(mode: NoLabelExpiryMode, purchase: LocalDate = today, days: Int = 5) =
        AiItemImport.buildPrompt(emptyList(), emptyList(), today, NoLabelExpiry(mode, purchase, days))

    private fun parseOne(body: String) = AiItemImport.parse("""{"items":[{"name":"깐 양파",$body}]}""", today).single()

    @Test
    fun fixedDaysPromptCarriesDaysAndPurchaseDate() {
        val text = prompt(NoLabelExpiryMode.DAYS, LocalDate.of(2026, 12, 20), days = 5)
        assertTrue(text.contains("산 날짜부터 5일까지"))
        assertTrue(text.contains("shelf_life_days는 5, purchase_date는 \"2026-12-20\""))
        assertFalse(text.contains("웹에서 검색"))
        assertFalse(text.lines().any { it.startsWith("|") || it.startsWith("   ") })
    }

    @Test
    fun searchPromptAsksForWebLookupAndSource() {
        val text = prompt(NoLabelExpiryMode.AI_SEARCH)
        assertTrue(text.contains("웹에서 검색"))
        assertTrue(text.contains("웹 검색을 할 수 없으면"))
        // `지어내지 말고 null` 규칙과 부딪히지 않게 예외를 적는다
        assertTrue(text.contains("null로 둡니다. 단, shelf_life_days와 purchase_date"))
        assertTrue(text.contains("\"shelf_life_days\": null, \"purchase_date\": null"))
        // 공유 뒤 클립보드에 남은 프롬프트를 AI 답으로 착각하지 않는다
        assertNull(AiAnswerClipboard.detect(text))
    }

    @Test
    fun leaveEmptyKeepsThePreviousPrompt() {
        val text = prompt(NoLabelExpiryMode.NONE)
        assertFalse(text.contains("shelf_life_days"))
        assertEquals(AiItemImport.buildPrompt(emptyList(), emptyList(), today), text)
    }

    /** Phase 187: 답에 산 날짜가 없으면 화면에서 고른 산 날짜로 계산한다(오늘 기준으로 늦어지지 않게) */
    @Test
    fun missingPurchaseDateFallsBackToTheChosenDate() {
        val json = """[{"name":"깐 양파","expiry_type":"NONE","expiry_date":null,"shelf_life_days":7,"purchase_date":null}]"""
        val today = LocalDate.parse("2026-12-24")
        val chosen = AiItemImport.parse(json, today, purchaseDate = LocalDate.parse("2026-12-20")).single()
        assertEquals("2026-12-27", chosen.expiryDate)
        // 고른 날짜가 없거나 미래면 오늘 기준
        assertEquals("2026-12-31", AiItemImport.parse(json, today).single().expiryDate)
        assertEquals(
            "2026-12-31",
            AiItemImport.parse(json, today, purchaseDate = LocalDate.parse("2026-12-30")).single().expiryDate,
        )
        // 답에 산 날짜가 있으면 그 날짜가 우선
        val stated = json.replace("\"purchase_date\":null", "\"purchase_date\":\"2026-12-22\"")
        assertEquals(
            "2026-12-29",
            AiItemImport.parse(stated, today, purchaseDate = LocalDate.parse("2026-12-20")).single().expiryDate,
        )
    }

    @Test
    fun appAddsDaysToPurchaseDate() {
        val item = parseOne(
            """"expiry_type":"NONE","expiry_date":null,"shelf_life_days":7,"purchase_date":"2026-12-27","memo":"x"""",
        )
        // 산 날짜가 미래면 오늘로 본다
        assertEquals("2026-12-29", item.expiryDate)
        val past = parseOne(
            """"expiry_type":"NONE","expiry_date":null,"shelf_life_days":14,"purchase_date":"2026-12-20","memo":"깐 양파 냉장 14일"""",
        )
        assertEquals("2027-01-03", past.expiryDate)
        assertEquals(AiItemImport.EXPIRY_USE_BY, past.expiryType)
        assertEquals("깐 양파 냉장 14일 / 2026-12-20 구매 · 14일 기준", past.memo)
    }

    @Test
    fun missingPurchaseDateMeansTodayAndRangeUsesShorterSide() {
        assertEquals("2026-12-29", parseOne(""""shelf_life_days":"7~10일"""").expiryDate)
    }

    @Test
    fun labelDateWinsButMiscalculatedDateIsRedone() {
        val label = parseOne(""""expiry_type":"BEST_BEFORE","expiry_date":"2027-02-01","shelf_life_days":7""")
        assertEquals("2027-02-01", label.expiryDate)
        assertEquals(AiItemImport.EXPIRY_BEST_BEFORE, label.expiryType)
        assertNull(label.memo)
        val wrongMath = parseOne(""""expiry_type":"NONE","expiry_date":"2026-12-31","shelf_life_days":7""")
        assertEquals("2026-12-29", wrongMath.expiryDate)
    }

    @Test
    fun unusableDaysLeaveExpiryEmpty() {
        listOf("0", "null", "731", "\"모름\"").forEach { days ->
            val item = parseOne(""""expiry_type":"NONE","expiry_date":null,"shelf_life_days":$days""")
            assertNull(days, item.expiryDate)
            assertEquals(AiItemImport.EXPIRY_NONE, item.expiryType)
        }
        assertNull(NoLabelExpiry.parseDays(""))
        assertNull(NoLabelExpiry.parseDays("0"))
        assertEquals(10, NoLabelExpiry.parseDays(" 10 "))
    }
}
