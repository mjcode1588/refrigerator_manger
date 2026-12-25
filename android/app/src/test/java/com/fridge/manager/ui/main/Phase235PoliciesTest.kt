package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.ActivityLogItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 235 — 활동 기록의 바뀐 내용 문구, 스타일 빠른 칩, 스타일 저장 형식(예전 형식과 함께 읽기). */
class Phase235PoliciesTest {

    private fun detail(json: String): Map<String, JsonElement> = Json.parseToJsonElement(json).jsonObject

    private fun text(action: String, json: String, entityType: String? = "ITEM"): String? =
        ActivityDetailText.of(action, detail(json), entityType)

    // ---- 활동 기록: 바뀐 내용 ----

    @Test
    fun `lot added shows amount and expiry`() {
        assertEquals(
            "2개 추가 · 유통기한 12/30",
            text("LOT_ADDED", """{"name":"우유","lot_id":7,"quantity":2.0,"expiry_date":"2026-12-30","unit":"개","reactivated":false}"""),
        )
        assertEquals("1.5팩 추가", text("LOT_ADDED", """{"quantity":1.5,"expiry_date":null,"unit":"팩"}"""))
        assertEquals("유통기한 1/5", text("LOT_ADDED", """{"expiry_date":"2027-01-05"}"""))
        // 단위가 없으면 `개`
        assertEquals("3개 추가", text("lot_added", """{"quantity":3}"""))
        assertNull(text("LOT_ADDED", """{"name":"우유"}"""))
    }

    @Test
    fun `lot updated lists only changed fields`() {
        assertEquals(
            "3개 → 1개",
            text("LOT_UPDATED", """{"name":"우유","lot_id":1,"before":{"quantity":3.0},"after":{"quantity":1.0},"unit":"개"}"""),
        )
        assertEquals(
            "유통기한 12/30",
            text("LOT_UPDATED", """{"before":{"expiry_date":"2026-12-20"},"after":{"expiry_date":"2026-12-30"},"unit":"개"}"""),
        )
        assertEquals(
            "유통기한 지움",
            text("LOT_UPDATED", """{"before":{"expiry_date":"2026-12-20"},"after":{"expiry_date":null}}"""),
        )
        assertEquals(
            "2봉 → 0.5봉 · 유통기한 1/2 · 개봉 12/24 · 메모 수정",
            text(
                "LOT_UPDATED",
                """{"before":{"quantity":2,"expiry_date":null,"opened_at":null,"memo":null},
                    "after":{"quantity":0.5,"expiry_date":"2027-01-02","opened_at":"2026-12-24T09:00:00Z","memo":"반 남음"},
                    "unit":"봉"}""",
            ),
        )
        assertEquals(
            "개봉 취소 · 메모 지움",
            text("LOT_UPDATED", """{"before":{"opened_at":"2026-12-24","memo":"x"},"after":{"opened_at":null,"memo":null}}"""),
        )
        // before 가 없으면 바뀐 뒤 값만
        assertEquals("수량 4개", text("LOT_UPDATED", """{"after":{"quantity":4}}"""))
        assertNull(text("LOT_UPDATED", """{"before":{},"after":{},"unit":"개"}"""))
        assertNull(text("LOT_UPDATED", """{"name":"우유"}"""))
    }

    @Test
    fun `open discard restore and create`() {
        assertEquals(
            "1개 개봉",
            text("LOT_OPENED", """{"name":"우유","lot_id":1,"new_lot_id":2,"quantity":1.0,"opened_at":"2026-12-24","expiry_date":"2026-12-30","unit":"개"}"""),
        )
        assertEquals("개봉", text("LOT_OPENED", """{"name":"우유"}"""))
        assertEquals(
            "1개 버림",
            text("LOT_DISCARDED", """{"name":"우유","lot_id":1,"quantity":1.0,"unit":"개","item_discarded":false}"""),
        )
        assertNull(text("LOT_DISCARDED", """{"name":"우유","item_discarded":true}"""))
        assertEquals(
            "3개 버림",
            text("DISCARDED", """{"name":"우유","quantity":3.0,"unit":"개","lots":[{"lot_id":1,"quantity":1.0},{"lot_id":2,"quantity":2.0}]}"""),
        )
        // 품목 수량이 없으면 버린 묶음을 더한다
        assertEquals("2.5개 버림", text("DISCARDED", """{"lots":[{"lot_id":1,"quantity":1.0},{"quantity":1.5},"x",{"quantity":"bad"}]}"""))
        assertNull(text("DISCARDED", """{"name":"우유"}"""))
        assertEquals(
            "2개로 되돌림",
            text("RESTORED", """{"name":"우유","restored_from":"CONSUMED","activity_id":9,"quantity":2.0,"unit":"개","lots":[]}"""),
        )
        assertEquals("2개 등록", text("CREATED", """{"name":"우유","quantity":2.0,"unit":"개"}"""))
        assertEquals("6개 등록 · 묶음 3개", text("CREATED", """{"name":"우유","quantity":6.0,"unit":"개","lot_count":3}"""))
        assertEquals(
            "장보기 목록에서 넣음",
            text("CREATED", """{"source":"shopping_list","moved_count":2,"name":"우유 외 1건"}"""),
        )
    }

    @Test
    fun `update consume and actions without useful detail`() {
        // 수량을 줄여 묶음에서 차감한 수정만 내용을 안다
        assertEquals(
            "1개로 줄임",
            text("UPDATED", """{"name":"우유","quantity":1.0,"unit":"개","lots":[{"lot_id":1,"consumed":2.0,"remaining":1.0}]}"""),
        )
        assertNull(text("UPDATED", """{"name":"우유","quantity":1.0,"unit":"개"}"""))
        assertNull(text("MOVED", """{"name":"우유","quantity":1.0,"unit":"개"}"""))
        assertNull(text("DELETED", """{"name":"우유"}"""))
        assertEquals(
            "2개 소비 (남음: 1개)",
            text("CONSUMED", """{"name":"우유","consumed":2.0,"remaining":1.0,"unit":"개","lots":[]}"""),
        )
        assertEquals(
            "2개 전량 소비 · 아침",
            text("CONSUMED", """{"name":"우유","consumed":2.0,"remaining":0.0,"unit":"개","note":" 아침 "}"""),
        )
        assertNull(text("CONSUMED", """{"name":"우유"}"""))
    }

    @Test
    fun `null unknown and garbage details never throw`() {
        assertNull(ActivityDetailText.of("LOT_ADDED", null))
        assertNull(ActivityDetailText.of("LOT_ADDED", emptyMap()))
        assertNull(ActivityDetailText.of(null, detail("""{"quantity":2}""")))
        assertNull(text("SOMETHING_NEW", """{"quantity":2,"unit":"개"}"""))
        // 품목이 아닌 기록은 읽지 않는다
        assertNull(text("CREATED", """{"name":"우유","quantity":2,"unit":"개"}""", entityType = "SHOPPING_ITEM"))
        // 형식이 다른 값
        val garbage = """{"quantity":{"a":1},"unit":["개"],"expiry_date":20261230,"before":"x","after":[1,2],"lots":"none",
            "consumed":true,"remaining":null,"note":{"x":1},"lot_count":"many","source":3}"""
        listOf(
            "CREATED", "UPDATED", "MOVED", "CONSUMED", "DISCARDED", "DELETED", "RESTORED",
            "LOT_ADDED", "LOT_UPDATED", "LOT_DISCARDED",
        ).forEach { assertNull(it, text(it, garbage)) }
        assertEquals("개봉", text("LOT_OPENED", garbage))
        // 음수·무한대·날짜가 아닌 글자는 쓰지 않는다
        assertNull(text("LOT_ADDED", """{"quantity":-2,"expiry_date":"곧"}"""))
        assertNull(text("LOT_DISCARDED", """{"quantity":1e999}"""))
        assertNull(text("LOT_UPDATED", """{"after":{"quantity":"abc","expiry_date":"2026-13-45","opened_at":7}}"""))
        // 숫자가 글자로 와도 읽는다, 단위는 글자일 때만
        assertEquals("2개 추가", text("LOT_ADDED", """{"quantity":"2","unit":5}"""))
        // 큰 수량도 지수 표기 없이
        assertEquals("12345678g 추가", text("LOT_ADDED", """{"quantity":12345678,"unit":"g"}"""))
    }

    private fun log(action: String = "LOT_ADDED", name: String? = "우유", detailText: String? = null) = ActivityLogItem(
        id = 1, actorNickname = "엄마", entityType = "ITEM", actionType = action, summaryName = name,
        createdAt = "2026-12-24T00:00:00Z", detailText = detailText,
    )

    @Test
    fun `row text appends detail in the general list and replaces the name in item history`() {
        assertEquals("엄마 · 우유 · 2개 추가", ActivityRowText.general(log(detailText = "2개 추가")))
        assertEquals("엄마 · 2개 추가", ActivityRowText.itemHistory(log(detailText = "2개 추가")))
        // 내용이 없으면 지금 문구 그대로
        assertEquals("엄마 · 우유", ActivityRowText.general(log()))
        assertEquals("엄마 · 우유", ActivityRowText.itemHistory(log(detailText = "  ")))
        assertEquals("엄마 · 품목", ActivityRowText.itemHistory(log(name = null)))
        assertFalse(ActivityRowText.hasDetail(log()))
        assertTrue(ActivityRowText.hasDetail(log(detailText = "개봉")))
        // 소비는 전체 기록에서 예전 문구 그대로, 품목 기록 창에서는 이름을 뺀다
        val consumed = log(action = "CONSUMED", name = "우유 2개 소비 (남음: 1개)", detailText = "2개 소비 (남음: 1개)")
        assertEquals("엄마 · 우유 2개 소비 (남음: 1개)", ActivityRowText.general(consumed))
        assertEquals("엄마 · 2개 소비 (남음: 1개)", ActivityRowText.itemHistory(consumed))
    }

    // ---- 스타일 빠른 칩 ----

    @Test
    fun `chips are the five quick styles`() {
        assertEquals(listOf("국물 요리", "아이 반찬", "간단하게", "매콤하게", "담백하게"), MenuStyleChips.CHIPS)
    }

    @Test
    fun `toggle appends when absent and removes when present`() {
        assertEquals("국물 요리", MenuStyleChips.toggle("", "국물 요리"))
        assertEquals("국물 요리", MenuStyleChips.toggle("   ", "국물 요리"))
        assertEquals("얼큰하게, 국물 요리", MenuStyleChips.toggle("얼큰하게", "국물 요리"))
        assertEquals("얼큰하게, 국물 요리", MenuStyleChips.toggle(" 얼큰하게 , ", "국물 요리"))
        assertEquals("얼큰하게", MenuStyleChips.toggle("얼큰하게, 국물 요리", "국물 요리"))
        assertEquals("얼큰하게, 매콤하게", MenuStyleChips.toggle("얼큰하게,국물 요리 ,매콤하게", "국물 요리"))
        assertEquals("", MenuStyleChips.toggle("국물 요리", "국물 요리"))
        // 두 번 들어 있으면 둘 다 뺀다
        assertEquals("", MenuStyleChips.toggle("간단하게, 간단하게", "간단하게"))
        // 켰다 끄면 처음으로
        val on = MenuStyleChips.toggle("아이 반찬", "담백하게")
        assertEquals("아이 반찬", MenuStyleChips.toggle(on, "담백하게"))
        assertEquals("abc", MenuStyleChips.toggle("abc", "  "))
    }

    @Test
    fun `isSelected matches whole comma separated entries only`() {
        assertTrue(MenuStyleChips.isSelected("얼큰하게, 국물 요리", "국물 요리"))
        assertTrue(MenuStyleChips.isSelected("국물 요리，매콤하게", "매콤하게"))
        assertFalse(MenuStyleChips.isSelected("얼큰한 국물 요리", "국물 요리"))
        assertFalse(MenuStyleChips.isSelected("", "국물 요리"))
        assertFalse(MenuStyleChips.isSelected("국물 요리", ""))
    }

    @Test
    fun `toggle respects the 120 character limit`() {
        val nearlyFull = "가".repeat(MenuStyleChips.MAX_LENGTH - 3)
        assertEquals(nearlyFull, MenuStyleChips.toggle(nearlyFull, "간단하게"))
        assertTrue(MenuStyleChips.isRejected(nearlyFull, "간단하게"))
        assertFalse(MenuStyleChips.isRejected("얼큰하게", "간단하게"))
        assertFalse(MenuStyleChips.isRejected("간단하게", "간단하게"))
        // 딱 맞으면 붙는다(`, ` 2자 + 칩 4자)
        val fits = "가".repeat(MenuStyleChips.MAX_LENGTH - 6)
        assertEquals("$fits, 간단하게", MenuStyleChips.toggle(fits, "간단하게"))
        // 꽉 찬 상태에서도 빼기는 된다
        val full = "$fits, 간단하게"
        assertEquals(fits, MenuStyleChips.toggle(full, "간단하게"))
    }

    @Test
    fun `limit cuts at 120 code points without splitting emoji`() {
        assertEquals("abc", MenuStyleChips.limit("abc"))
        assertEquals("가".repeat(120), MenuStyleChips.limit("가".repeat(500)))
        assertEquals("🍲".repeat(120), MenuStyleChips.limit("🍲".repeat(121)))
    }

    // ---- 스타일 저장 ----

    @Test
    fun `style round trips through the stored conditions with nasty text`() {
        val nasty = listOf(
            "국물 요리, 아이 반찬",
            "a|b|style=x|v1",
            "expiring=0|fridge=1",
            "===|||===",
            "매콤 🌶️🔥 하게",
            "%2C%7C + / ? & #",
            "'\"\\ <b>",
        )
        nasty.forEach { style ->
            val value = MenuConditionDefaults(servings = 4, maxCookMinutes = null, prioritizeExpiring = false, fridgeOnly = true, style = style)
            val encoded = value.encode()
            // 칸 구분자는 원래 4개 + 스타일 1개뿐이고, 스타일 칸에는 `|`·`=` 가 더 없다
            assertEquals(style, 5, encoded.count { it == '|' })
            assertTrue(style, Regex("^style=[A-Za-z0-9_-]+$").matches(encoded.substringAfterLast('|')))
            assertEquals(value, MenuConditionDefaults.decode(encoded))
        }
    }

    @Test
    fun `stored style is trimmed single line and capped`() {
        assertEquals("국물 요리 매콤하게", MenuStyleStorage.normalize("  국물 요리\r\n\t매콤하게 \n"))
        assertEquals("", MenuStyleStorage.normalize(null))
        assertEquals("", MenuStyleStorage.normalize(" \n "))
        val decoded = MenuConditionDefaults.decode(MenuConditionDefaults(style = "한\n줄|로=").encode())!!
        assertEquals("한 줄|로=", decoded.style)
        val long = MenuConditionDefaults.decode(MenuConditionDefaults(style = "🍲".repeat(5000)).encode())!!
        assertEquals("🍲".repeat(MenuStyleChips.MAX_LENGTH), long.style)
        assertTrue(MenuConditionDefaults(style = "🍲".repeat(5000)).encode().length < 800)
    }

    @Test
    fun `old format decodes with empty style and empty style keeps the old format`() {
        val old = MenuConditionDefaults.decode("v1|servings=3|cook=none|expiring=0|fridge=1")!!
        assertEquals(MenuConditionDefaults(3, null, prioritizeExpiring = false, fridgeOnly = true, style = ""), old)
        // 스타일이 없으면 예전과 똑같은 문자열(예전 앱이 읽는 모양 그대로)
        assertEquals("v1|servings=2|cook=30|expiring=1|fridge=0", MenuConditionDefaults().encode())
        assertEquals("v1|servings=2|cook=30|expiring=1|fridge=0", MenuConditionDefaults(style = "  \n").encode())
        // 스타일이 있으면 끝에 한 칸만 더 붙는다 — 예전 앱은 `style` 을 모르는 칸으로 건너뛴다
        assertEquals(
            "v1|servings=2|cook=30|expiring=1|fridge=0|style=6rWt66y8",
            MenuConditionDefaults(style = "국물").encode(),
        )
    }

    @Test
    fun `broken style values fall back to empty without losing the other conditions`() {
        val expected = MenuConditionDefaults(servings = 3)
        listOf("style=", "style=!!!", "style=%%%", "style=a", "style", "style=" + "A".repeat(5000), "style=____").forEach { part ->
            val decoded = MenuConditionDefaults.decode("v1|servings=3|cook=30|expiring=1|fridge=0|$part")
            assertEquals(part, expected.servings, decoded!!.servings)
            assertTrue(part, decoded.style.length <= MenuStyleChips.MAX_LENGTH)
        }
        assertEquals("", MenuConditionDefaults.decode("v1|style=!!!")!!.style)
        assertEquals("", MenuStyleStorage.decode(null))
        assertNull(MenuStyleStorage.encode(""))
        assertNull(MenuConditionDefaults.decode("v2|style=6rWt66y8"))
    }

    // ---- 초대 코드 안내 ----

    @Test
    fun `invite help says it differs from the registration code`() {
        assertTrue(InviteCodeHelp.DIFFERENT_FROM_REGISTRATION.contains("등록코드와는 다른 코드예요"))
        assertTrue(InviteCodeHelp.DIFFERENT_FROM_REGISTRATION.contains("가족 초대 코드"))
    }
}
