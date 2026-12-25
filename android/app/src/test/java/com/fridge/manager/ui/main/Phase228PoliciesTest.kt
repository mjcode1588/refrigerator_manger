package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 228 — 소비 동작마다 새 중복 방지 키(내용이 같아도 다른 키), 서버 형식에 맞는 키만 보낸다. */
class Phase228PoliciesTest {

    @Test
    fun `each action gets a distinct key even for identical requests`() {
        val keys = List(50) { ConsumeActionKeys.newActionKey() }
        assertTrue(keys.all { it != null })
        assertEquals("같은 `1개 먹기` 를 두 번 눌러도 키가 달라 두 번 빠진다", 50, keys.toSet().size)
    }

    @Test
    fun `default key matches the server key format`() {
        val key = ConsumeActionKeys.newActionKey()
        assertNotNull(key)
        assertTrue(IdempotencyKeys.isValid(key!!))
    }

    @Test
    fun `generator is asked exactly once per action and its key is used as is`() {
        var calls = 0
        val key = ConsumeActionKeys.newActionKey { calls++; "tap-$calls" }
        assertEquals("tap-1", key)
        assertEquals(1, calls)
        assertEquals("tap-2", ConsumeActionKeys.newActionKey { calls++; "tap-$calls" })
    }

    @Test
    fun `malformed key is dropped so the consume is sent without a header`() {
        assertNull(ConsumeActionKeys.newActionKey { "" })
        assertNull(ConsumeActionKeys.newActionKey { "키 값" })
        assertNull(ConsumeActionKeys.newActionKey { "a".repeat(129) })
        assertEquals("a".repeat(128), ConsumeActionKeys.newActionKey { "a".repeat(128) })
    }

    @Test
    fun `retry policy for amount consume is unchanged`() {
        // 키가 생겨도 `다시 시도` 는 새 키로 나가므로 `amount` 소비에는 여전히 주지 않는다
        assertTrue(!ActionRetryPolicy.isRetrySafe(ActionRetryPolicy.consumeKind(amount = 1.0, remainingQuantity = null)))
        assertTrue(ActionRetryPolicy.isRetrySafe(ActionRetryPolicy.consumeKind(amount = null, remainingQuantity = 0.5)))
    }

    /** Phase 229 */
    @Test
    fun `in-progress consume is reported as check-the-quantity not retry`() {
        assertTrue(ConsumeInProgress.applies(IdempotencyKeys.IN_PROGRESS))
        assertFalse(ConsumeInProgress.applies("ITEM_NOT_ACTIVE"))
        assertFalse(ConsumeInProgress.applies(null))
        assertFalse(ConsumeInProgress.MESSAGE.contains("다시 시도"))
    }
}
