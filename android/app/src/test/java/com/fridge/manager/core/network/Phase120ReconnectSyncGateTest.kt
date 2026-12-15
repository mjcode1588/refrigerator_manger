package com.fridge.manager.core.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase120ReconnectSyncGateTest {

    @Test
    fun runsImmediatelyWhileStarted() {
        val gate = ReconnectSyncGate()
        assertFalse(gate.onStart())
        assertTrue(gate.onReconnectSyncNeeded())
        // nothing deferred
        gate.onStop()
        assertFalse(gate.onStart())
    }

    @Test
    fun reconnectWhileStoppedRunsOnceOnNextStart() {
        val gate = ReconnectSyncGate()
        gate.onStart()
        gate.onStop()
        assertFalse(gate.onReconnectSyncNeeded())
        assertFalse(gate.onReconnectSyncNeeded())
        assertTrue(gate.onStart())
        gate.onStop()
        assertFalse(gate.onStart())
    }

    @Test
    fun reconnectBeforeFirstStartIsDeferred() {
        val gate = ReconnectSyncGate()
        assertFalse(gate.onReconnectSyncNeeded())
        assertTrue(gate.onStart())
    }
}
