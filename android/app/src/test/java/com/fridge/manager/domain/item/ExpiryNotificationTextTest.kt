package com.fridge.manager.domain.item

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Phase 36: 알림 문구에 묶음 수량을 덧붙인다 (`06-item-lots.md` 5절). */
class ExpiryNotificationTextTest {
    @Test
    fun `알림 대상이 없으면 null`() {
        assertNull(ExpiryNotificationText.build(emptyList()))
    }

    @Test
    fun `묶음이 1개인 품목은 기존 문구 그대로`() {
        val content = ExpiryNotificationText.build(
            listOf(ExpiryAlertEntry("우유", "개", "냉장고 > 문칸", "2026-12-11", 1)),
        )!!
        assertEquals("⏰ 유통기한 임박: 우유", content.title)
        assertEquals("냉장고 > 문칸 · 기한 2026-12-11", content.body)
    }

    /** Phase 184 */
    @Test
    fun `이미 지난 품목 하나는 임박이라고 하지 않는다`() {
        val content = ExpiryNotificationText.build(
            listOf(ExpiryAlertEntry("우유", "개", "냉장고 > 문칸", "2026-12-08", -2)),
        )!!
        assertEquals("⏰ 유통기한 지남: 우유", content.title)
        val today = ExpiryNotificationText.build(
            listOf(ExpiryAlertEntry("우유", "개", "냉장고 > 문칸", "2026-12-10", 0)),
        )!!
        assertEquals("⏰ 유통기한 임박: 우유", today.title)
    }

    @Test
    fun `묶음 2개 이상이면 가장 빠른 묶음 수량을 붙인다`() {
        val content = ExpiryNotificationText.build(
            listOf(ExpiryAlertEntry("김", "봉", "냉장고 > 위칸", "2026-12-11", 1, earliestLotQuantity = 1.0)),
        )!!
        assertEquals("⏰ 유통기한 임박: 김 1봉", content.title)
        assertEquals("김 1봉이 내일까지예요 · 냉장고 > 위칸", content.body)
    }

    @Test
    fun `여러 품목이면 첫 품목 이름에 묶음 수량`() {
        val content = ExpiryNotificationText.build(
            listOf(
                ExpiryAlertEntry("김", "봉", "냉장고 > 위칸", "2026-12-10", 0, earliestLotQuantity = 0.5),
                ExpiryAlertEntry("우유", "개", "냉장고 > 문칸", "2026-12-11", 1),
            ),
        )!!
        assertEquals("⏰ 유통기한 확인 필요 (2건)", content.title)
        assertEquals("김 0.5봉 외 1개 품목의 기한을 확인하세요.", content.body)
    }
}
