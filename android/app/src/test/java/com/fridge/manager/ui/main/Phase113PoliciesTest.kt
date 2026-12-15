package com.fridge.manager.ui.main

import com.fridge.manager.core.network.ApiErrorBody
import com.fridge.manager.core.network.ValidationErrorMessages
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.item.SameItemMatcher
import java.io.IOException
import java.text.Normalizer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase113PoliciesTest {

    @Test
    fun splitsIntoChunksOfAtMostFifty() {
        val sizes = ShoppingMoveChunks.split((1..120).toList()).map { it.size }
        assertEquals(listOf(50, 50, 20), sizes)
        assertEquals(listOf(50), ShoppingMoveChunks.split((1..50).toList()).map { it.size })
        assertEquals(listOf(50, 1), ShoppingMoveChunks.split((1..51).toList()).map { it.size })
        assertTrue(ShoppingMoveChunks.split(emptyList<Int>()).isEmpty())
    }

    @Test
    fun runStopsAtFirstFailedChunk() = runBlocking {
        val calls = mutableListOf<Int>()
        val result = ShoppingMoveChunks.run((1..130).toList()) { chunk ->
            calls += chunk.size
            if (calls.size == 2) throw IOException("offline")
            chunk.size
        }
        assertEquals(listOf(50, 50), calls)
        assertEquals(50, result.sent.size)
        assertEquals(80, result.failed.size)
        assertEquals((51..130).toList(), result.failed)
        assertFalse(result.succeeded)
        assertTrue(result.error is IOException)
    }

    @Test
    fun runSendsAllChunksWhenEverySucceeds() = runBlocking {
        val result = ShoppingMoveChunks.run((1..101).toList()) { it.size }
        assertTrue(result.succeeded)
        assertEquals(listOf(50, 50, 1), result.responses)
        assertTrue(result.failed.isEmpty())
    }

    @Test
    fun partialFailureMessageNamesCounts() {
        assertEquals(
            "50개 넣었고, 나머지 21개는 넣지 못했어요. 인터넷 연결을 확인해 주세요.",
            ShoppingMoveChunks.partialFailureMessage(50, 21, "인터넷 연결을 확인해 주세요."),
        )
        assertEquals("이유", ShoppingMoveChunks.partialFailureMessage(0, 71, "이유"))
    }

    @Test
    fun mergeUnitMismatchReadsShoppingItemIdFromDetails() {
        val body = ApiErrorBody(
            code = "MERGE_UNIT_MISMATCH",
            message = "단위가 달라 기존 품목에 합칠 수 없습니다.",
            details = mapOf("shopping_item_id" to JsonPrimitive(42), "item_id" to JsonPrimitive(7)),
        )
        assertEquals(42L, MergeUnitMismatch.shoppingItemId(body))
        assertNull(MergeUnitMismatch.shoppingItemId(body.copy(details = null)))
        assertNull(MergeUnitMismatch.shoppingItemId(body.copy(code = "OTHER")))
        assertNull(MergeUnitMismatch.shoppingItemId(null))
    }

    @Test
    fun mergeUnitMismatchMessageNamesItem() {
        assertTrue(MergeUnitMismatch.message("우유").startsWith("'우유'는 단위가 달라 기존 품목에 합칠 수 없어요."))
        assertTrue(MergeUnitMismatch.message("두부 한 모").startsWith("'두부 한 모'는 단위가"))
        assertTrue(MergeUnitMismatch.message("식빵").startsWith("'식빵'은 단위가"))
        assertTrue(MergeUnitMismatch.message(null).startsWith("단위가 달라 기존 품목에"))
    }

    @Test
    fun moveOutcomeClosesOnlyOnSuccess() {
        assertTrue(ShoppingMoveOutcome.SUCCESS.closeSheet)
        val failed = ShoppingMoveOutcome.failure("실패", mergeOffShoppingItemId = 3)
        assertFalse(failed.closeSheet)
        assertEquals(3L, failed.mergeOffShoppingItemId)
        assertEquals("실패", failed.errorText)
    }

    @Test
    fun listLengthValidationMessages() {
        assertEquals(
            "품목은 한 번에 최대 50개까지 보낼 수 있어요.",
            ValidationErrorMessages.message("items", "too_long", "List should have at most 50 items after validation, not 51"),
        )
        assertEquals(
            "품목을 1개 이상 골라 주세요.",
            ValidationErrorMessages.message("items", "too_short", "List should have at least 1 item after validation, not 0"),
        )
        val parsed = ValidationErrorMessages.fromRawBody(
            """{"detail":[{"type":"too_long","loc":["body","items"],"msg":"List should have at most 50 items after validation, not 60"}]}""",
        )
        assertEquals("품목은 한 번에 최대 50개까지 보낼 수 있어요.", parsed?.message)
    }

    @Test
    fun inputLimitsMatchServerAndCapByCodePoint() {
        assertEquals(150, ShoppingInputLimits.NAME_MAX)
        assertEquals(30, ShoppingInputLimits.UNIT_MAX)
        assertEquals(500, ShoppingInputLimits.MEMO_MAX)
        assertEquals("abc", ShoppingInputLimits.cap("abc", 5))
        assertEquals("ab", ShoppingInputLimits.cap("abcd", 2))
        // 이모지(서로게이트 쌍)는 반으로 자르지 않는다
        val emoji = "\uD83E\uDD5B"
        assertEquals("a$emoji", ShoppingInputLimits.cap("a${emoji}b", 2))
    }

    @Test
    fun noLocationShowsNoticeInsteadOfSheet() {
        assertFalse(MoveToInventoryEntry.canOpenSheet(0))
        assertTrue(MoveToInventoryEntry.canOpenSheet(1))
        assertTrue(MoveToInventoryEntry.NO_LOCATION_MESSAGE.startsWith("보관 장소를 먼저 추가해 주세요"))
    }

    @Test
    fun sheetStateCodecRoundTrips() {
        val ids = setOf(3L, 9L)
        assertEquals(ids, MoveSheetStateCodec.decodeIds(MoveSheetStateCodec.encodeIds(ids)))
        val map = mapOf(1L to 10L, 2L to 20L)
        assertEquals(map, MoveSheetStateCodec.decodeMap(MoveSheetStateCodec.encodeMap(map)))
        assertTrue(MoveSheetStateCodec.decodeMap(LongArray(0)).isEmpty())
    }

    @Test
    fun quantityLabelIsSameInListAndMergeRow() {
        assertEquals("1개", ShoppingQuantityText.format(1.0, "개"))
        assertEquals("1개", ItemLots.quantityLabel(1.0, " "))
        assertEquals(ItemLots.quantityLabel(1.5, "팩"), ShoppingQuantityText.format(1.5, "팩"))
    }

    @Test
    fun sameItemNameMatchesNfdStoredName() {
        val nfd = Normalizer.normalize("우유", Normalizer.Form.NFD)
        assertEquals(SameItemMatcher.normalizeName("우유"), SameItemMatcher.normalizeName(nfd))
        assertEquals("서울 우유", SameItemMatcher.normalizeName("  ${Normalizer.normalize("서울", Normalizer.Form.NFD)}   우유 "))
    }
}
