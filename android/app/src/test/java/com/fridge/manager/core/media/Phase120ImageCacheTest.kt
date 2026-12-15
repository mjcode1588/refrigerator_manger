package com.fridge.manager.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase120ImageCacheTest {

    @Test
    fun sampleSizeKeepsBothSidesAtLeastTarget() {
        // 1024x768 -> 48px thumbnail: 1024/16=64, 768/16=48 ok; /32 -> 24 < 48
        assertEquals(16, ImageSampleSize.compute(1024, 768, 48, 48))
        // detail: 1080x720 source shown at 1080 x 500 -> no downsampling
        assertEquals(1, ImageSampleSize.compute(1080, 720, 1080, 500))
        // 4000x3000 for 1080 x 500 -> 2 (2000x1500), 4 would give 1000 < 1080
        assertEquals(2, ImageSampleSize.compute(4000, 3000, 1080, 500))
        // exact multiples
        assertEquals(4, ImageSampleSize.compute(400, 400, 100, 100))
        assertEquals(2, ImageSampleSize.compute(399, 399, 100, 100))
    }

    @Test
    fun sampleSizeIsOneForSmallOrUnknownSizes() {
        assertEquals(1, ImageSampleSize.compute(40, 40, 48, 48))
        assertEquals(1, ImageSampleSize.compute(0, 0, 48, 48))
        assertEquals(1, ImageSampleSize.compute(-1, 100, 48, 48))
        assertEquals(1, ImageSampleSize.compute(1000, 1000, 0, 0))
    }

    @Test
    fun cacheKeyIncludesTargetSize() {
        val url = "https://example.test/media/a.webp"
        assertEquals(ImageSampleSize.cacheKey(url, 144, 144), ImageSampleSize.cacheKey(url, 144, 144))
        assertNotEquals(ImageSampleSize.cacheKey(url, 144, 144), ImageSampleSize.cacheKey(url, 1080, 570))
        assertNotEquals(ImageSampleSize.cacheKey(url, 144, 144), ImageSampleSize.cacheKey("$url?v=2", 144, 144))
    }

    @Test
    fun failedUrlIsSkippedForFiveMinutesThenRetried() {
        var now = 1_000L
        val registry = FailedUrlRegistry(now = { now })
        val url = "https://example.test/media/missing.webp"
        assertFalse(registry.isRecentlyFailed(url))
        registry.markFailed(url)
        assertTrue(registry.isRecentlyFailed(url))
        now += FailedUrlRegistry.DEFAULT_TTL_MS - 1
        assertTrue(registry.isRecentlyFailed(url))
        now += 1
        assertFalse(registry.isRecentlyFailed(url))
        // forgotten after expiry
        assertEquals(0, registry.size())
        assertFalse(registry.isRecentlyFailed("https://example.test/media/other.webp"))
    }

    @Test
    fun failedUrlClearForgetsEverything() {
        var now = 0L
        val registry = FailedUrlRegistry(ttlMs = 1_000L, now = { now })
        registry.markFailed("a")
        registry.markFailed("b")
        registry.clear()
        assertFalse(registry.isRecentlyFailed("a"))
        assertFalse(registry.isRecentlyFailed("b"))
        // marking again restarts the ttl
        registry.markFailed("a")
        now = 999L
        assertTrue(registry.isRecentlyFailed("a"))
    }
}
