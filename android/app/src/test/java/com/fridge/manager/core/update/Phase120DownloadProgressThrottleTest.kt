package com.fridge.manager.core.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase120DownloadProgressThrottleTest {

    private val kb = 1024L

    @Test
    fun firstCallEmitsThenBuffersAreSuppressed() {
        val throttle = DownloadProgressThrottle()
        assertTrue(throttle.shouldEmit(16 * kb, 0L))
        // every 16KB buffer within 200ms is dropped
        for (i in 2..10) assertFalse(throttle.shouldEmit(i * 16 * kb, i.toLong()))
    }

    @Test
    fun emitsAfter256KbOnceIntervalPassed() {
        val throttle = DownloadProgressThrottle()
        assertTrue(throttle.shouldEmit(0L, 0L))
        // 256KB reached but only 100ms passed
        assertFalse(throttle.shouldEmit(300 * kb, 100L))
        assertTrue(throttle.shouldEmit(300 * kb, 200L))
        // 200ms passed but not enough bytes and under 1s
        assertFalse(throttle.shouldEmit(400 * kb, 500L))
        assertTrue(throttle.shouldEmit(600 * kb, 600L))
    }

    @Test
    fun slowDownloadStillUpdatesEverySecond() {
        val throttle = DownloadProgressThrottle()
        assertTrue(throttle.shouldEmit(0L, 0L))
        assertFalse(throttle.shouldEmit(10 * kb, 999L))
        assertTrue(throttle.shouldEmit(10 * kb, 1_000L))
    }

    @Test
    fun fastDownloadIsCappedAtFivePerSecond() {
        val throttle = DownloadProgressThrottle()
        var emitted = 0
        // 10MB/s for one second in 16KB buffers (~640 reads)
        var bytes = 0L
        for (i in 0 until 640) {
            bytes += 16 * kb
            val now = (i * 1_000L) / 640
            if (throttle.shouldEmit(bytes, now)) emitted++
        }
        assertEquals(5, emitted)
    }
}
