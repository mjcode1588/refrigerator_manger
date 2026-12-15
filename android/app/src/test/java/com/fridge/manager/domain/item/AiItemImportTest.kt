package com.fridge.manager.domain.item

import com.fridge.manager.ui.main.AddItemDraftState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AiItemImportTest {
    private val categories = listOf(
        ImportCategory("VEG", "채소"),
        ImportCategory("DAIRY", "유제품"),
        ImportCategory("ETC", "기타"),
    )
    private val locations = listOf(
        ImportLocation(1, "냉장실", "우리집 냉장고 > 냉장실"),
        ImportLocation(2, "냉동실", "우리집 냉장고 > 냉동실"),
    )
    private val today = LocalDate.of(2026, 12, 9)

    @Test
    fun `prompt lists today, categories, locations and the output format`() {
        val prompt = AiItemImport.buildPrompt(categories, locations, today)
        assertTrue(prompt.contains("오늘 날짜: 2026-12-09"))
        assertTrue(prompt.contains("- DAIRY: 유제품"))
        // Phase 88: 이름이 같은 장소를 구분하도록 전체 경로를 보여 준다
        assertTrue(prompt.contains("\"우리집 냉장고 > 냉장실\", \"우리집 냉장고 > 냉동실\""))
        assertTrue(prompt.contains("{\"items\": ["))
        assertTrue(prompt.contains("\"expiry_date\": \"YYYY-MM-DD\""))
        // Phase 133: 제조일자 구분 규칙
        assertTrue(prompt.contains("제조일자·제조일·생산일·포장일·LOT/로트 번호는 유통기한·소비기한이 아닙니다"))
        assertTrue(prompt.contains("제조일로부터 N개월까지"))
        assertTrue(prompt.contains("memo에 \"제조일 YYYY-MM-DD\""))
        // 여백 접두사가 남지 않았는지 (JSON 예시 줄의 들여쓰기 2칸은 의도된 것)
        assertTrue(prompt.startsWith("첨부한 사진"))
        assertFalse(prompt.lines().any { it.startsWith("|") || it.startsWith("   ") })
    }

    @Test
    fun `parses the documented format`() {
        val items = AiItemImport.parse(
            """{"items": [{"name": "우유", "category": "DAIRY", "location": "냉장실", "quantity": 1,
               "unit": "팩", "expiry_type": "BEST_BEFORE", "expiry_date": "2026-12-20", "memo": null}]}""",
        )
        assertEquals(
            listOf(
                AiImportedItem("우유", "DAIRY", "냉장실", 1.0, "팩", "BEST_BEFORE", "2026-12-20", null),
            ),
            items,
        )
    }

    @Test
    fun `tolerates code fences, surrounding prose, camelCase and string numbers`() {
        val items = AiItemImport.parse(
            "네, 정리해 드릴게요!\n```json\n" +
                """{"items":[{"name":" 대파 ","category":"채소","quantity":"2단","expiryType":"use_by","expiryDate":"2026.12.15"}]}""" +
                "\n```\n도움이 되었길 바랍니다.",
        )
        val item = items.single()
        assertEquals("대파", item.name)
        assertEquals(2.0, item.quantity!!, 0.0)
        assertEquals("USE_BY", item.expiryType)
        assertEquals("2026-12-15", item.expiryDate)
    }

    @Test
    fun `accepts a bare array and a single object`() {
        assertEquals(2, AiItemImport.parse("""[{"name":"두부"},{"name":"계란"}]""").size)
        assertEquals("두부", AiItemImport.parse("""{"name":"두부"}""").single().name)
    }

    @Test
    fun `expiry type follows the date`() {
        fun parseOne(body: String) = AiItemImport.parse("""{"name":"x",$body}""").single()
        // 날짜가 없으면 기한 없음
        assertEquals("NONE", parseOne(""""expiry_type":"USE_BY","expiry_date":null""").expiryType)
        // 유형이 없거나 잘못됐고 날짜가 있으면 유통기한
        assertEquals("BEST_BEFORE", parseOne(""""expiry_date":"2026/12/31"""").expiryType)
        assertEquals("BEST_BEFORE", parseOne(""""expiry_type":"??","expiry_date":"20261231"""").expiryType)
        // NONE 이면 날짜를 버린다
        val none = parseOne(""""expiry_type":"NONE","expiry_date":"2026-12-31"""")
        assertEquals("NONE", none.expiryType)
        assertNull(none.expiryDate)
        // 해석할 수 없는 날짜
        assertNull(parseOne(""""expiry_date":"다음 주"""").expiryDate)
        assertNull(parseOne(""""expiry_date":"2026-13-45"""").expiryDate)
    }

    @Test
    fun `skips nameless entries, caps the list and ignores bad quantities`() {
        val many = (1..40).joinToString(",") { """{"name":"품목$it"}""" }
        assertEquals(AiItemImport.MAX_ITEMS, AiItemImport.parse("[$many]").size)
        val items = AiItemImport.parse("""[{"category":"VEG"},{"name":"null"},{"name":"당근","quantity":-3}]""")
        assertEquals("당근", items.single().name)
        assertNull(items.single().quantity)
    }

    @Test
    fun `reports unusable input`() {
        assertThrows(AiItemImportException::class.java) { AiItemImport.parse("") }
        assertThrows(AiItemImportException::class.java) { AiItemImport.parse("죄송하지만 사진을 볼 수 없어요.") }
        assertThrows(AiItemImportException::class.java) { AiItemImport.parse("""{"items": []}""") }
        assertThrows(AiItemImportException::class.java) { AiItemImport.parse("""{"items": [{"memo":"x"}]}""") }
    }

    @Test
    fun `resolve matches category by code or name and location by name or path`() {
        fun resolve(category: String?, location: String?) = AiItemImport.resolve(
            AiImportedItem("x", category = category, location = location),
            categories,
            locations,
        )
        assertEquals("DAIRY", resolve("dairy", null).categoryCode)
        assertEquals("VEG", resolve("채소", null).categoryCode)
        assertNull(resolve("해산물", null).categoryCode)
        assertEquals(2L, resolve(null, "냉동실").locationId)
        assertEquals(1L, resolve(null, "우리집 냉장고 > 냉장실").locationId)
        assertNull(resolve(null, "베란다").locationId)
    }

    @Test
    fun `draft fills the first item and queues the rest`() {
        val draft = AddItemDraftState(today = { today })
        val resolved = AiItemImport.parse(
            """[{"name":"우유","category":"DAIRY","location":"냉장실","quantity":2,"unit":"팩",
                "expiry_type":"USE_BY","expiry_date":"2026-12-20","memo":"저지방"},
               {"name":"대파"}]""",
        ).map { AiItemImport.resolve(it, categories, locations) }
        draft.importText = "원문"
        draft.loadImports(resolved)

        assertEquals("우유", draft.name)
        assertEquals("DAIRY", draft.category)
        assertEquals(1L, draft.locationId)
        assertEquals(2.0, draft.quantity, 0.0)
        assertEquals("팩", draft.unit)
        assertEquals("USE_BY", draft.expiryType)
        assertEquals("2026-12-20", draft.expiryDate)
        assertEquals("저지방", draft.memo)
        assertEquals("", draft.importText)
        assertEquals(listOf("대파"), draft.importQueue.map { it.name })

        // 등록 성공 → 다음 품목이 채워짐
        draft.isSubmitting = true
        draft.onSubmitSucceeded()
        assertFalse(draft.isSubmitting)
        assertEquals("대파", draft.name)
        assertNull(draft.category)
        assertNull(draft.locationId)
        assertEquals("NONE", draft.expiryType)
        assertEquals("2026-12-16", draft.expiryDate)
        assertEquals("", draft.memo)
        assertTrue(draft.importQueue.isEmpty())

        // 마지막 품목 등록 성공 → 전부 비움
        draft.onSubmitSucceeded()
        assertFalse(draft.hasContent)
    }

    @Test
    fun `skipping and clearing the queue`() {
        val draft = AddItemDraftState(today = { today })
        draft.loadImports(
            AiItemImport.parse("""[{"name":"a"},{"name":"b"},{"name":"c"}]""")
                .map { AiItemImport.resolve(it, categories, locations) },
        )
        assertTrue(draft.advanceImportQueue())
        assertEquals("b", draft.name)
        draft.clearFields()
        assertTrue(draft.importQueue.isEmpty())
        assertFalse(draft.advanceImportQueue())
        assertFalse(draft.hasContent)
    }
}
