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
        assertEquals(false, BuyAgainChips.shouldReload(7L, 1_000L, 7L, 60_000L))
        assertEquals(true, BuyAgainChips.shouldReload(8L, 1_000L, 7L, 60_000L))
        assertEquals(true, BuyAgainChips.shouldReload(7L, 1_000L, 7L, 1_000L + BuyAgainChips.RELOAD_AFTER_MS))
        // 기기를 다시 켜 시계가 처음부터 시작했으면 다시 받는다
        assertEquals(true, BuyAgainChips.shouldReload(7L, 900_000L, 7L, 10L))
    }
}
