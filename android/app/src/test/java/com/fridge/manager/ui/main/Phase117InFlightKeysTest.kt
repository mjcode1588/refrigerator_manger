package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase117InFlightKeysTest {

    @Test
    fun repeatRequestForSameLotIsIgnored() {
        val keys = InFlightKeys()
        val key = LotActionKeys.lot(1L, 10L)
        assertTrue(keys.tryStart(key))
        assertFalse(keys.tryStart(key))
        assertEquals(setOf(key), keys.keys.value)
    }

    @Test
    fun otherLotsRunSeparately() {
        val keys = InFlightKeys()
        assertTrue(keys.tryStart(LotActionKeys.lot(1L, 10L)))
        assertTrue(keys.tryStart(LotActionKeys.lot(1L, 11L)))
        assertTrue(keys.tryStart(LotActionKeys.lot(2L, 10L)))
        assertEquals(3, keys.keys.value.size)
    }

    @Test
    fun finishAllowsNextRequest() {
        val keys = InFlightKeys()
        val key = LotActionKeys.lot(1L, 10L)
        keys.tryStart(key)
        keys.finish(key)
        assertFalse(keys.isActive(key))
        assertTrue(keys.tryStart(key))
        assertTrue(keys.isActive(key))
    }
}
