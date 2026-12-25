package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 226 — `이번만 뺄 재료` 입력 규칙(나누기·중복·한도)과 문구, 가구별 입력 보관. */
class Phase226PoliciesTest {

    @Test
    fun `parse splits on commas and newlines, trims and drops empties`() {
        assertEquals(listOf("두부", "버섯", "양파"), ExcludeOnceIngredients.parse(" 두부 , 버섯\n\n양파,, "))
        assertEquals(listOf("가지", "오이"), ExcludeOnceIngredients.parse("가지，오이\r\n"))
        assertEquals(emptyList<String>(), ExcludeOnceIngredients.parse("  , \n "))
        assertEquals(emptyList<String>(), ExcludeOnceIngredients.parse(""))
    }

    @Test
    fun `parse caps each name at 50 characters`() {
        val long = "가".repeat(60)
        assertEquals(listOf("가".repeat(50)), ExcludeOnceIngredients.parse(long))
        assertEquals(listOf("a".repeat(50)), ExcludeOnceIngredients.parse("a".repeat(50)))
        // 이모지(두 칸짜리 글자)는 반으로 자르지 않는다
        val emoji = "🍄".repeat(51)
        assertEquals(listOf("🍄".repeat(50)), ExcludeOnceIngredients.parse(emoji))
    }

    @Test
    fun `add de-duplicates case-insensitively against existing entries`() {
        assertEquals(
            listOf("Tofu", "버섯", "양파"),
            ExcludeOnceIngredients.add(listOf("Tofu", "버섯"), "tofu, TOFU , 버섯, 양파, 양파"),
        )
        assertEquals(listOf("두부"), ExcludeOnceIngredients.add(emptyList(), " 두부 "))
        assertEquals(listOf("두부"), ExcludeOnceIngredients.add(listOf("두부"), "   "))
    }

    @Test
    fun `add stops at 20 entries`() {
        val nineteen = (1..19).map { "재료$it" }
        val full = ExcludeOnceIngredients.add(nineteen, "두부, 버섯, 양파")
        assertEquals(20, full.size)
        assertEquals("두부", full.last())
        assertEquals(full, ExcludeOnceIngredients.add(full, "가지"))
        assertTrue(ExcludeOnceIngredients.canAdd(19))
        assertFalse(ExcludeOnceIngredients.canAdd(20))
    }

    @Test
    fun `remove drops the entry ignoring case`() {
        assertEquals(listOf("버섯"), ExcludeOnceIngredients.remove(listOf("Tofu", "버섯"), "tofu"))
        assertEquals(listOf("두부"), ExcludeOnceIngredients.remove(listOf("두부"), "버섯"))
        assertEquals(emptyList<String>(), ExcludeOnceIngredients.remove(listOf("두부"), "두부"))
    }

    @Test
    fun `sanitize keeps a clean list and repairs a dirty one`() {
        val clean = listOf("두부", "버섯")
        assertEquals(clean, ExcludeOnceIngredients.sanitize(clean))
        assertEquals(
            listOf("두부", "x".repeat(50)),
            ExcludeOnceIngredients.sanitize(listOf(" 두부 ", "", "두부", "x".repeat(70))),
        )
        assertEquals(20, ExcludeOnceIngredients.sanitize((1..30).map { "재료$it" }).size)
        assertEquals(emptyList<String>(), ExcludeOnceIngredients.sanitize(emptyList()))
    }

    @Test
    fun `texts follow the count`() {
        assertEquals("이번만 뺄 재료", ExcludeOnceIngredients.TITLE)
        assertEquals("예: 두부, 버섯", ExcludeOnceIngredients.PLACEHOLDER)
        assertEquals("추가", ExcludeOnceIngredients.ADD_LABEL)
        assertEquals(
            "이번 추천에만 적용되고, 추천이 끝나면 비워져요. 항상 빼려면 '못 먹는 재료'에 넣어 주세요.",
            ExcludeOnceIngredients.helperText(0),
        )
        assertEquals("20개까지 넣을 수 있어요.", ExcludeOnceIngredients.helperText(20))
        assertEquals("두부 빼기 취소", ExcludeOnceIngredients.removeDescription("두부"))
        assertEquals("2개 빼고", ExcludeOnceIngredients.summaryPart(2))
        assertNull(ExcludeOnceIngredients.summaryPart(0))
    }

    @Test
    fun `exclusions stay with their household and reset on household switch`() {
        val saved = TodayMenuHouseholdInputs(1L, listOf(3L), 9L, "서울", excludeIngredients = listOf("두부", "버섯"))
        // 같은 가구면 유지
        assertEquals(saved, TodayMenuHouseholdInputs.reconcile(saved, 1L, "서울", null))
        // 지역만 바뀌어도 유지
        assertEquals(
            listOf("두부", "버섯"),
            TodayMenuHouseholdInputs.reconcile(saved, 1L, "부산", null).excludeIngredients,
        )
        // 다른 가구로 바꾸면 비운다
        assertEquals(
            emptyList<String>(),
            TodayMenuHouseholdInputs.reconcile(saved, 2L, "대전", 5L).excludeIngredients,
        )
        // 가구를 모를 때 저장한 값은 지금 가구의 값으로 이어 쓴다
        val unknownOwner = saved.copy(ownerHouseholdId = null)
        assertEquals(
            listOf("두부", "버섯"),
            TodayMenuHouseholdInputs.reconcile(unknownOwner, 4L, "서울", null).excludeIngredients,
        )
        assertEquals(emptyList<String>(), TodayMenuHouseholdInputs.initial(1L, "서울", null).excludeIngredients)
    }

    /** Phase 227 */
    @Test
    fun `control characters split or vanish instead of reaching the server`() {
        assertEquals(listOf("두부", "버섯"), ExcludeOnceIngredients.parse("두부\t버섯"))
        assertEquals(listOf("두부", "버섯"), ExcludeOnceIngredients.parse("두부\r\n버섯"))
        assertEquals(listOf("두부버섯"), ExcludeOnceIngredients.sanitize(listOf("두부\u0007버섯", "\t")))
        assertEquals("이미 넣은 재료예요.", ExcludeOnceIngredients.notAddedMessage(3))
        assertEquals(ExcludeOnceIngredients.FULL_HELPER, ExcludeOnceIngredients.notAddedMessage(20))
    }
}
