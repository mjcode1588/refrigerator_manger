package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase114InFlightIdsTest {

    @Test
    fun repeatedStartForSameIdIsIgnored() {
        val guard = InFlightIds()
        assertTrue(guard.tryStart(7L))
        assertFalse(guard.tryStart(7L))
        assertTrue(guard.isActive(7L))
        assertEquals(setOf(7L), guard.ids.value)
    }

    @Test
    fun differentIdsRunIndependently() {
        val guard = InFlightIds()
        assertTrue(guard.tryStart(1L))
        assertTrue(guard.tryStart(2L))
        assertEquals(setOf(1L, 2L), guard.ids.value)
        guard.finish(1L)
        assertEquals(setOf(2L), guard.ids.value)
    }

    @Test
    fun finishAllowsStartingAgain() {
        val guard = InFlightIds()
        assertTrue(guard.tryStart(3L))
        guard.finish(3L)
        assertFalse(guard.isActive(3L))
        assertTrue(guard.tryStart(3L))
        // 진행 중이 아닌 id 를 끝내도 문제없다
        guard.finish(99L)
        assertEquals(setOf(3L), guard.ids.value)
    }
}
