package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 231 — 장보기 빠른 추가에 여러 이름을 한 번에 넣을 때 나누기·중복·한도·건너뛰기 규칙. */
class Phase231PoliciesTest {

    @Test
    fun `parse splits on commas, full-width commas, newlines and tabs`() {
        assertEquals(listOf("우유", "계란", "두부"), ShoppingMultiAdd.parse("우유, 계란 ,두부"))
        assertEquals(listOf("가지", "오이"), ShoppingMultiAdd.parse("가지，오이"))
        assertEquals(listOf("우유", "계란", "두부"), ShoppingMultiAdd.parse("우유\n계란\r\n두부\n"))
        assertEquals(listOf("우유", "계란"), ShoppingMultiAdd.parse("우유\t계란"))
        assertEquals(listOf("우유", "계란"), ShoppingMultiAdd.parse("우유\u0000계란\u007f"))
    }

    @Test
    fun `parse trims and drops empties`() {
        assertEquals(listOf("우유", "계란"), ShoppingMultiAdd.parse(" ,, 우유 ,\n\n , 계란,, "))
        assertEquals(emptyList<String>(), ShoppingMultiAdd.parse("  , \n ，"))
        assertEquals(emptyList<String>(), ShoppingMultiAdd.parse(""))
    }

    @Test
    fun `parse leaves a single name unchanged`() {
        assertEquals(listOf("우유"), ShoppingMultiAdd.parse("우유"))
        assertEquals(listOf("Organic Milk 1L"), ShoppingMultiAdd.parse("  Organic Milk 1L "))
        assertEquals(listOf("우유"), ShoppingMultiAdd.parse("우유,"))
    }

    @Test
    fun `parse de-duplicates ignoring case and spacing, keeping the first spelling`() {
        assertEquals(listOf("Milk", "계란", "저지방 우유"), ShoppingMultiAdd.parse("Milk, milk, 계란, MILK ,계란,저지방 우유, 저지방  우유"))
    }

    @Test
    fun `parse caps each name at the shopping name limit`() {
        val max = ShoppingInputLimits.NAME_MAX
        assertEquals(listOf("가".repeat(max), "두부"), ShoppingMultiAdd.parse("가".repeat(max + 20) + ",두부"))
        assertEquals(listOf("a".repeat(max)), ShoppingMultiAdd.parse("a".repeat(max)))
        // 이모지(두 칸짜리 글자)는 반으로 자르지 않는다
        assertEquals(listOf("🍄".repeat(max)), ShoppingMultiAdd.parse("🍄".repeat(max + 1)))
    }

    @Test
    fun `hasSeparator tells a list from a single name`() {
        assertFalse(ShoppingMultiAdd.hasSeparator("우유"))
        assertFalse(ShoppingMultiAdd.hasSeparator(" 저지방 우유 1L "))
        assertFalse(ShoppingMultiAdd.hasSeparator(""))
        assertTrue(ShoppingMultiAdd.hasSeparator("우유,계란"))
        assertTrue(ShoppingMultiAdd.hasSeparator("우유，계란"))
        assertTrue(ShoppingMultiAdd.hasSeparator("우유\n계란"))
        assertTrue(ShoppingMultiAdd.hasSeparator("우유\t계란"))
    }

    @Test
    fun `split keeps names beyond the batch as leftover`() {
        val names = (1..13).map { "품목$it" }
        val result = ShoppingMultiAdd.split(names.joinToString(","), emptyList())
        assertEquals(10, ShoppingMultiAdd.MAX_BATCH)
        assertEquals(names.take(10), result.toAdd)
        assertEquals(names.drop(10), result.leftover)
        assertEquals(0, result.skippedExisting)

        val exact = ShoppingMultiAdd.split(names.take(10).joinToString(","), emptyList())
        assertEquals(names.take(10), exact.toAdd)
        assertEquals(emptyList<String>(), exact.leftover)
    }

    @Test
    fun `split skips names already on the list`() {
        val result = ShoppingMultiAdd.split("우유, Tofu, 계란, 두부", listOf("tofu ", "계란", "사과"))
        assertEquals(listOf("우유", "두부"), result.toAdd)
        assertEquals(2, result.skippedExisting)
        assertEquals(emptyList<String>(), result.leftover)

        val all = ShoppingMultiAdd.split("우유, 계란", listOf("우유", "계란"))
        assertEquals(emptyList<String>(), all.toAdd)
        assertEquals(2, all.skippedExisting)
    }

    @Test
    fun `split fills the batch after skipping existing names`() {
        val names = (1..12).map { "품목$it" }
        val result = ShoppingMultiAdd.split(names.joinToString("\n"), listOf("품목1", "품목2"))
        assertEquals(names.drop(2), result.toAdd)
        assertEquals(2, result.skippedExisting)
        assertEquals(emptyList<String>(), result.leftover)
    }

    @Test
    fun `remainingText joins names so they parse back the same`() {
        assertEquals("계란, 두부", ShoppingMultiAdd.remainingText(listOf("계란", "두부")))
        assertEquals("두부", ShoppingMultiAdd.remainingText(listOf("두부")))
        assertEquals("", ShoppingMultiAdd.remainingText(emptyList()))
        val names = listOf("저지방 우유", "계란", "Tofu")
        assertEquals(names, ShoppingMultiAdd.parse(ShoppingMultiAdd.remainingText(names)))
    }

    @Test
    fun `skippedMessage names the count`() {
        assertEquals("이미 있는 2개는 건너뛰었어요", ShoppingMultiAdd.skippedMessage(2))
    }

    @Test
    fun `capInput keeps the name limit for a single name and allows longer lists`() {
        val max = ShoppingInputLimits.NAME_MAX
        assertEquals("가".repeat(max), ShoppingMultiAdd.capInput("가".repeat(max + 5)))
        val list = (1..60).joinToString(",") { "품목$it" }
        assertTrue(list.length > max)
        assertEquals(list, ShoppingMultiAdd.capInput(list))
        val huge = "가,".repeat(ShoppingMultiAdd.INPUT_MAX)
        assertEquals(ShoppingMultiAdd.INPUT_MAX, ShoppingMultiAdd.capInput(huge).length)
    }

    @Test
    fun `pasted line breaks become visible separators and notices combine`() {
        assertEquals("우유, 계란, 두부", ShoppingMultiAdd.showSeparators("우유\n계란\r\n두부\n"))
        assertEquals("우유 1팩", ShoppingMultiAdd.showSeparators("우유 1팩"))
        assertEquals(listOf("우유", "계란"), ShoppingMultiAdd.parse(ShoppingMultiAdd.showSeparators("우유\t계란")))
        assertEquals(null, ShoppingMultiAdd.batchNotice(0, 0))
        assertEquals("이미 있는 2개는 건너뛰었어요", ShoppingMultiAdd.batchNotice(2, 0))
        assertEquals(
            "이미 있는 1개는 건너뛰었어요 · 한 번에 10개까지 추가해요. 남은 3개는 한 번 더 눌러 주세요",
            ShoppingMultiAdd.batchNotice(1, 3),
        )
    }
}
