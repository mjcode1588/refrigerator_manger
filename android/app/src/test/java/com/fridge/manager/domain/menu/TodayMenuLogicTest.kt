package com.fridge.manager.domain.menu

import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.PriceOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayMenuLogicTest {

    private fun item(
        id: Long,
        name: String,
        dDay: Int?,
        category: String = "VEGETABLE",
        status: String = "ACTIVE",
    ) = FoodItem(
        id = id,
        householdId = 1,
        locationId = 1,
        locationPath = "냉장고 > 냉장실",
        name = name,
        category = category,
        quantity = 1.0,
        unit = "개",
        expiryDate = null,
        expiryType = "USE_BY",
        dDay = dDay,
        expiryState = ExpiryState.SAFE,
        status = status,
        memo = null,
    )

    private fun category(id: Long, code: String, name: String, sortOrder: Int) = HouseholdCategory(
        id = id,
        householdId = 1,
        code = code,
        name = name,
        icon = null,
        colorHex = null,
        sortOrder = sortOrder,
        isDefault = true,
    )

    // --- selected_item_ids -------------------------------------------------

    @Test
    fun `sanitize keeps order, removes duplicates, non-positive and non-active ids`() {
        val active = listOf(item(1, "양파", 3), item(2, "삼겹살", 1), item(3, "우유", 5, status = "CONSUMED"))
        val result = TodayMenuLogic.sanitizeSelectedItemIds(listOf(2, 1, 2, 0, -5, 3, 99), active)
        assertEquals(listOf(2L, 1L), result)
    }

    @Test
    fun `sanitize caps selection at 30 items`() {
        val active = (1L..40L).map { item(it, "재료$it", it.toInt()) }
        val result = TodayMenuLogic.sanitizeSelectedItemIds((1L..40L).toList(), active)
        assertEquals(TodayMenuLogic.MAX_SELECTED_ITEMS, result.size)
        assertEquals((1L..30L).toList(), result)
    }

    @Test
    fun `toggle selection adds, removes and respects max`() {
        assertEquals(listOf(5L), TodayMenuLogic.toggleSelection(emptyList(), 5))
        assertEquals(emptyList<Long>(), TodayMenuLogic.toggleSelection(listOf(5L), 5))
        val full = (1L..30L).toList()
        assertEquals(full, TodayMenuLogic.toggleSelection(full, 31))
        assertEquals(full - 3L, TodayMenuLogic.toggleSelection(full, 3))
    }

    @Test
    fun `picker items are filtered by name and category and sorted by D-Day urgency`() {
        val active = listOf(
            item(1, "대파", 7),
            item(2, "삼겹살", 1, category = "MEAT"),
            item(3, "양파", 0),
            item(4, "파프리카", null),
            item(5, "쪽파", -1),
            item(6, "파스타면", 2, status = "DISCARDED"),
        )
        val all = TodayMenuLogic.filterPickerItems(active, "")
        assertEquals(listOf(5L, 3L, 2L, 1L, 4L), all.map { it.id })

        // "파" 포함: 쪽파(D+1), 양파(D-Day), 대파(D-7), 파프리카(기한 없음) / 폐기된 파스타면 제외
        val searched = TodayMenuLogic.filterPickerItems(active, " 파 ")
        assertEquals(listOf(5L, 3L, 1L, 4L), searched.map { it.id })

        val noMatch = TodayMenuLogic.filterPickerItems(active, "소고기")
        assertTrue(noMatch.isEmpty())

        val meat = TodayMenuLogic.filterPickerItems(active, "", "meat")
        assertEquals(listOf(2L), meat.map { it.id })
    }

    @Test
    fun `picker categories include only categories with active items in household order`() {
        val active = listOf(
            item(1, "삼겹살", 1, category = "MEAT"),
            item(2, "양파", 3, category = "VEGETABLE"),
            item(3, "대파", 3, category = "VEGETABLE"),
            item(4, "미지정", 3, category = "CUSTOM_X"),
        )
        val categories = listOf(
            category(10, "VEGETABLE", "채소", 2),
            category(11, "MEAT", "육류", 1),
            category(12, "DAIRY", "유제품", 3),
        )
        val chips = TodayMenuLogic.pickerCategories(active, categories)
        assertEquals(
            listOf(
                TodayMenuLogic.PickerCategory("MEAT", "육류", 1),
                TodayMenuLogic.PickerCategory("VEGETABLE", "채소", 2),
                TodayMenuLogic.PickerCategory("CUSTOM_X", "CUSTOM_X", 1),
            ),
            chips,
        )
    }

    @Test
    fun `resolve selected items keeps selection order and drops missing ids`() {
        val active = listOf(item(1, "양파", 3), item(2, "삼겹살", 1))
        val resolved = TodayMenuLogic.resolveSelectedItems(listOf(2, 9, 1), active)
        assertEquals(listOf("삼겹살", "양파"), resolved.map { it.name })
    }

    // --- YouTube ----------------------------------------------------------

    @Test
    fun `extracts video id from supported youtube url formats`() {
        val id = "dQw4w9WgXcQ"
        assertEquals(id, TodayMenuLogic.extractYoutubeVideoId("https://www.youtube.com/watch?v=$id"))
        assertEquals(id, TodayMenuLogic.extractYoutubeVideoId("https://m.youtube.com/watch?feature=share&v=$id&t=10"))
        assertEquals(id, TodayMenuLogic.extractYoutubeVideoId("https://youtu.be/$id?si=abc"))
        assertEquals(id, TodayMenuLogic.extractYoutubeVideoId("https://youtube.com/shorts/$id"))
        assertEquals(id, TodayMenuLogic.extractYoutubeVideoId("https://www.youtube.com/embed/$id"))
    }

    @Test
    fun `rejects non-allowlisted hosts, bad schemes and malformed ids`() {
        assertNull(TodayMenuLogic.extractYoutubeVideoId("https://evil.example.com/watch?v=dQw4w9WgXcQ"))
        assertNull(TodayMenuLogic.extractYoutubeVideoId("https://youtube.com.evil.com/watch?v=dQw4w9WgXcQ"))
        assertNull(TodayMenuLogic.extractYoutubeVideoId("javascript://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertNull(TodayMenuLogic.extractYoutubeVideoId("https://www.youtube.com/watch?v=short"))
        assertNull(TodayMenuLogic.extractYoutubeVideoId(null))
        assertFalse(TodayMenuLogic.isValidYoutubeVideoId("dQw4w9WgXc<"))
        assertTrue(TodayMenuLogic.isValidYoutubeVideoId("a-b_c123456"))
    }

    @Test
    fun `resolve video id prefers valid server id and falls back to url`() {
        assertEquals("AAAAAAAAAAA", TodayMenuLogic.resolveYoutubeVideoId("AAAAAAAAAAA", "https://youtu.be/BBBBBBBBBBB"))
        assertEquals("BBBBBBBBBBB", TodayMenuLogic.resolveYoutubeVideoId("bad", "https://youtu.be/BBBBBBBBBBB"))
        assertNull(TodayMenuLogic.resolveYoutubeVideoId(null, null))
    }

    @Test
    fun `builds thumbnail, nocookie embed and watch urls`() {
        val id = "dQw4w9WgXcQ"
        assertEquals("https://img.youtube.com/vi/$id/hqdefault.jpg", TodayMenuLogic.youtubeThumbnailUrl(id))
        assertEquals(
            "https://www.youtube-nocookie.com/embed/$id?autoplay=1&rel=0&playsinline=1",
            TodayMenuLogic.youtubeEmbedUrl(id),
        )
        assertEquals("https://www.youtube.com/watch?v=$id", TodayMenuLogic.youtubeWatchUrl(id))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `embed url refuses invalid video id`() {
        TodayMenuLogic.youtubeEmbedUrl("../../evil")
    }

    @Test
    fun `player allowlist accepts youtube domains and blocks others`() {
        assertTrue(TodayMenuLogic.isAllowedPlayerUrl("https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ"))
        assertTrue(TodayMenuLogic.isAllowedPlayerUrl("https://rr1---sn-abc.googlevideo.com/videoplayback"))
        assertTrue(TodayMenuLogic.isAllowedPlayerUrl("https://i.ytimg.com/vi/x/hqdefault.jpg"))
        assertFalse(TodayMenuLogic.isAllowedPlayerUrl("http://www.youtube.com/embed/x"))
        assertFalse(TodayMenuLogic.isAllowedPlayerUrl("https://evil.com/"))
        assertFalse(TodayMenuLogic.isAllowedPlayerUrl("https://notyoutube.com/"))
        assertFalse(TodayMenuLogic.isAllowedPlayerUrl("https://youtube.com.evil.com/"))
        assertFalse(TodayMenuLogic.isAllowedPlayerUrl("intent://scan/#Intent;end"))
    }

    // --- 진행 상태 / 오류 --------------------------------------------------

    @Test
    fun `detects NO_FRIDGE_ONLY_MENU_FOUND error code`() {
        assertTrue(TodayMenuLogic.isNoFridgeOnlyMenuFound("NO_FRIDGE_ONLY_MENU_FOUND"))
        assertFalse(TodayMenuLogic.isNoFridgeOnlyMenuFound("AI_TIMEOUT"))
        assertFalse(TodayMenuLogic.isNoFridgeOnlyMenuFound(null))
    }

    @Test
    fun `formats elapsed seconds`() {
        assertEquals("0초 경과", TodayMenuLogic.formatElapsed(-3))
        assertEquals("8초 경과", TodayMenuLogic.formatElapsed(8))
        assertEquals("1분 5초 경과", TodayMenuLogic.formatElapsed(65))
    }

    private fun mall(store: String, product: String, price: Int?) = PriceOption(
        channel = "ONLINE_SHOPPING",
        storeName = store,
        productName = product,
        priceKrw = price,
        priceDisplay = price?.let { "${it}원" } ?: "검색 결과에서 확인",
        distanceOrDelivery = null,
        url = null,
        note = null,
    )

    @Test
    fun `쇼핑몰별 가격 비교 - 같은 품목이면 공통 품목명을 쓴다`() {
        val same = listOf(
            mall("쿠팡", "국산콩 찌개두부 300g", 1980),
            mall("컬리", " 국산콩  찌개두부 300G ", 2690),
        )
        assertEquals("국산콩 찌개두부 300g", TodayMenuLogic.commonProductName(same))
        val different = listOf(
            mall("쿠팡", "두부 300g", 1980),
            mall("컬리", "연두부 250g", 2190),
        )
        assertNull(TodayMenuLogic.commonProductName(different))
        assertNull(TodayMenuLogic.commonProductName(emptyList()))
    }

    @Test
    fun `쇼핑몰별 가격 비교 - 가격 확인된 곳이 2곳 이상일 때만 최저가`() {
        assertEquals(
            1980,
            TodayMenuLogic.lowestPrice(
                listOf(mall("SSG.COM", "두부", 2480), mall("쿠팡", "두부", 1980), mall("네이버쇼핑", "두부", null)),
            ),
        )
        assertNull(TodayMenuLogic.lowestPrice(listOf(mall("쿠팡", "두부", 1980), mall("컬리", "두부", null))))
        assertNull(TodayMenuLogic.lowestPrice(emptyList()))
    }

    @Test
    fun `쇼핑몰별 가격 비교 - 가격 출처 안내`() {
        val naver = mall("쿠팡", "두부", 1980).copy(note = TodayMenuLogic.NAVER_SHOPPING_NOTE)
        assertEquals("네이버 쇼핑 검색 기준 · 배송비 별도", TodayMenuLogic.priceSourceLabel(listOf(naver)))
        assertTrue(TodayMenuLogic.priceSourceLabel(listOf(naver, mall("컬리", "두부", 2690))).startsWith("AI가 조사한"))
    }
}
