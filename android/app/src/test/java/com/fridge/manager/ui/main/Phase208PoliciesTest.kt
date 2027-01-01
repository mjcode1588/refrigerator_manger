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

    /** Phase 209 */
    @Test
    fun `activity history keeps older pages across a refresh of the latest twenty`() {
        val id: (Pair<Long, String>) -> Long = { it.first }
        val latest = listOf(30L to "c", 29L to "b")
        val older = listOf(28L to "a", 27L to "z")
        val seen = ActivityHistory.merge(older, latest, id)
        assertEquals(listOf(30L, 29L, 28L, 27L), seen.map(id))
        assertEquals(27L, ActivityHistory.cursor(seen, id))
        // 새 기록이 생겨 최근 목록이 밀려도 사이의 기록이 빠지지 않고, 같은 id 는 새로 받은 쪽을 쓴다
        val refreshed = ActivityHistory.merge(listOf(31L to "d", 30L to "c2"), seen, id)
        assertEquals(listOf(31L to "d", 30L to "c2", 29L to "b", 28L to "a", 27L to "z"), refreshed)
        assertNull(ActivityHistory.cursor(emptyList<Pair<Long, String>>(), id))
    }

    @Test
    fun `load more is offered until the server says there is nothing older`() {
        assertEquals(true, ActivityHistory.canLoadMore(seenCount = 20, serverHasMore = null))
        assertEquals(false, ActivityHistory.canLoadMore(seenCount = 7, serverHasMore = null))
        assertEquals(true, ActivityHistory.canLoadMore(seenCount = 50, serverHasMore = true))
        assertEquals(false, ActivityHistory.canLoadMore(seenCount = 50, serverHasMore = false))
    }

    /** Phase 210 */
    @Test
    fun `a full latest page that does not reach what was seen means a gap`() {
        val id: (Long) -> Long = { it }
        val seen = (181L..200L).toList()
        assertEquals(true, ActivityHistory.hasGap((241L..260L).toList(), seen, id))
        // 겹치거나 바로 이어지면 구멍이 아니다
        assertEquals(false, ActivityHistory.hasGap((195L..214L).toList(), seen, id))
        // 최근 목록이 꽉 차지 않았으면 그게 전부다
        assertEquals(false, ActivityHistory.hasGap((250L..260L).toList(), seen, id))
        assertEquals(false, ActivityHistory.hasGap((241L..260L).toList(), emptyList(), id))
    }

    /** Phase 211 */
    @Test
    fun `buy again shows recent finished names that are neither in stock nor on the list`() {
        val consumed = listOf(
            BuyAgainEntry("우유", "유제품", "팩"),
            BuyAgainEntry("달걀", "기타", "판"),
            BuyAgainEntry(" 우유 ", "유제품", "개"),
            BuyAgainEntry("두부", "기타", "개"),
            BuyAgainEntry("대파", "채소", "단"),
        )
        val picked = BuyAgainChips.pick(consumed, inStockNames = listOf("달걀"), unpurchasedNames = listOf("대파 "))
        // 같은 이름은 가장 최근 것 하나, 냉장고·장보기에 있는 이름은 뺀다
        assertEquals(listOf(BuyAgainEntry("우유", "유제품", "팩"), BuyAgainEntry("두부", "기타", "개")), picked)
        val many = (1..20).map { BuyAgainEntry("품목$it", "기타", "개") }
        assertEquals(BuyAgainChips.MAX, BuyAgainChips.pick(many, emptyList(), emptyList()).size)
        assertEquals(emptyList<BuyAgainEntry>(), BuyAgainChips.pick(listOf(BuyAgainEntry(" ", "기타", "개")), emptyList(), emptyList()))
    }

    /** Phase 212 */
    @Test
    fun `discarded names are grouped and the remainder is counted`() {
        assertEquals(listOf("두부 ×2", "우유"), DiscardedNamesSummary.lines(listOf("두부", "우유", " 두부 "), 3))
        assertEquals(listOf("두부", "외 4건"), DiscardedNamesSummary.lines(listOf("두부"), 5))
        assertEquals(emptyList<String>(), DiscardedNamesSummary.lines(emptyList(), 3))
        assertEquals(false, DiscardedNamesSummary.canShow(listOf(" ")))
        assertEquals(true, DiscardedNamesSummary.canShow(listOf("두부")))
    }

    /** Phase 213 */
    @Test
    fun `recently consumed is reloaded for another household or after five minutes`() {
        assertEquals("recent", BuyAgainChips.SERVER_SORT)
        assertEquals(true, BuyAgainChips.shouldReload(null, 0L, 7L, 1_000L))
        // Phase 234: 기기를 켠 직후(경과 시간이 5분 미만)에도 "다시 받아야 함"은 다시 받는다
        assertEquals(true, BuyAgainChips.shouldReload(7L, null, 7L, 1_000L))
        assertEquals(false, BuyAgainChips.shouldReload(7L, 0L, 7L, 1_000L))
        assertEquals(false, BuyAgainChips.shouldReload(7L, 1_000L, 7L, 60_000L))
        assertEquals(true, BuyAgainChips.shouldReload(8L, 1_000L, 7L, 60_000L))
        assertEquals(true, BuyAgainChips.shouldReload(7L, 1_000L, 7L, 1_000L + BuyAgainChips.RELOAD_AFTER_MS))
        // 기기를 다시 켜 시계가 처음부터 시작했으면 다시 받는다
        assertEquals(true, BuyAgainChips.shouldReload(7L, 900_000L, 7L, 10L))
    }

    /** Phase 214 */
    @Test
    fun `chosung query matches the leading consonants of the name`() {
        assertEquals("ㅇㅇ", Chosung.of("우유"))
        assertEquals("ㄸㄱ 2ㅍ", Chosung.of("딸기 2팩"))
        assertEquals(true, InventorySearch.matches("ㅇㅇ", "서울우유", null))
        assertEquals(true, InventorySearch.matches(" ㄷㅂ ", "두부", null))
        assertEquals(false, InventorySearch.matches("ㅇㅇ", "두부", "우유랑 같이"))
        // Phase 216: 띄어쓰기 무시, 메모에 그 글자가 그대로 있으면 찾는다
        assertEquals(true, InventorySearch.matches("ㅅㅇㅇㅇ", "서울 우유", null))
        assertEquals(true, InventorySearch.matches("ㅅㅇ ㅇㅇ", "서울우유", null))
        assertEquals(true, InventorySearch.matches("ㅋㅋ", "두부", "맛있음 ㅋㅋ"))
        // 초성이 아닌 검색은 예전과 같다(이름·메모)
        assertEquals(true, InventorySearch.matches("우유", "두부", "우유랑 같이"))
        assertEquals(false, Chosung.isChosungOnly("우ㅇ"))
        assertEquals(false, Chosung.isChosungOnly(""))
    }

    @Test
    fun `menu share text has the title missing items and link`() {
        assertEquals(
            "오늘 메뉴: 두부조림 (약 20분)\n사야 할 것: 대파, 양파\nhttps://example.com/r",
            MenuShareText.build(" 두부조림 ", 20, listOf("대파", " 양파 ", "대파", ""), "https://example.com/r"),
        )
        assertEquals("오늘 메뉴: 달걀말이", MenuShareText.build("달걀말이", null, emptyList(), null))
    }

    @Test
    fun `expanded notification lists the soonest items first and counts the rest`() {
        fun entry(name: String, dDay: Int?) = com.fridge.manager.domain.item.ExpiryAlertEntry(
            name = name, unit = "개", locationPath = "냉장실", expiryDate = "2026-12-30", dDay = dDay,
        )
        val alerts = listOf(entry("우유", 2), entry("두부", -1), entry("달걀", 0), entry("김치", null), entry("요거트", 1), entry("상추", 3), entry("버섯", 3))
        val content = com.fridge.manager.domain.item.ExpiryNotificationText.build(alerts)!!
        assertEquals(
            listOf("두부 · 1일 지남", "달걀 · 오늘까지", "요거트 · 내일까지", "우유 · 2일 남음", "상추 · 3일 남음", "외 2개"),
            content.lines,
        )
        // 하나뿐이면 펼칠 줄이 없다
        assertEquals(emptyList<String>(), com.fridge.manager.domain.item.ExpiryNotificationText.build(listOf(entry("우유", 2)))!!.lines)
    }

    /** Phase 215 */
    @Test
    fun `keep adding stays on the register tab and keeps place and category only`() {
        assertEquals(true, AfterRegisterNavigation.shouldGoToFridge(queueRemaining = 0, keepAdding = false))
        assertEquals(false, AfterRegisterNavigation.shouldGoToFridge(queueRemaining = 0, keepAdding = true))
        assertEquals(false, AfterRegisterNavigation.shouldGoToFridge(queueRemaining = 2, keepAdding = false))

        val draft = AddItemDraftState()
        draft.name = "우유"
        draft.locationId = 7L
        draft.category = "DAIRY"
        draft.memo = "서울"
        draft.keepAdding = true
        assertEquals(false, draft.onSubmitSucceeded())
        assertEquals("", draft.name)
        assertEquals("", draft.memo)
        assertEquals(7L, draft.locationId)
        assertEquals("DAIRY", draft.category)
        assertEquals(true, draft.keepAdding)
        assertEquals(1, draft.keepAddingClearedCount)

        draft.name = "두부"
        draft.keepAdding = false
        draft.onSubmitSucceeded()
        assertNull(draft.locationId)
        assertNull(draft.category)
    }

    /** Phase 217 */
    @Test
    fun `item history keeps only that item's records`() {
        fun log(id: Long, type: String, entity: Long?) = com.fridge.manager.domain.model.ActivityLogItem(
            id = id, actorNickname = "엄마", entityType = type, actionType = "CREATED", summaryName = "우유",
            createdAt = "2026-12-25T00:00:00Z", entityId = entity,
        )
        val logs = listOf(log(5, "ITEM", 7), log(4, "SHOPPING_ITEM", 7), log(3, "item", 7), log(2, "ITEM", 8), log(1, "ITEM", null))
        assertEquals(listOf(5L, 3L), ItemHistory.onlyFor(logs, 7).map { it.id })
        assertEquals(emptyList<Long>(), ItemHistory.onlyFor(logs, 99).map { it.id })
    }

    /** Phase 218 */
    @Test
    fun `liked menus keep the most recent of each title and point at their recommendation`() {
        val recs = listOf(
            9L to listOf("두부조림" to true, "계란말이" to false),
            7L to listOf("김치찌개" to true, " 두부조림 " to true),
            3L to listOf("" to true),
        )
        assertEquals(
            listOf(LikedMenuEntry(9L, 0, "두부조림"), LikedMenuEntry(7L, 0, "김치찌개")),
            LikedMenus.pick(recs),
        )
        val many = listOf(1L to (1..20).map { "메뉴$it" to true })
        assertEquals(LikedMenus.MAX, LikedMenus.pick(many).size)
        assertEquals(emptyList<LikedMenuEntry>(), LikedMenus.pick(emptyList()))
    }

    /** Phase 221 */
    @Test
    fun `quick expiry counts days from today and servings go up to six`() {
        val today = java.time.LocalDate.of(2026, 12, 29)
        assertEquals("2027-01-01", MoveQuickExpiry.dateAfter(3, today))
        assertEquals("2027-01-28", MoveQuickExpiry.dateAfter(30, today))
        assertEquals(listOf("3일 뒤", "1주 뒤", "1개월 뒤"), MoveQuickExpiry.OPTIONS.map { it.second })
        assertEquals(listOf(1, 2, 3, 4, 5, 6), MenuServingsOptions.COUNTS)
    }
}
