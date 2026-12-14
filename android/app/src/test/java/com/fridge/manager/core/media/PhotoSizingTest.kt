package com.fridge.manager.core.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoSizingTest {

    @Test
    fun computeSampleSize_smallImage_returnsOne() {
        assertEquals(1, PhotoSizing.computeSampleSize(800, 600, 1280))
        assertEquals(1, PhotoSizing.computeSampleSize(1280, 960, 1280))
    }

    @Test
    fun computeSampleSize_keepsLongestSideAtLeastTarget() {
        // 2559 / 2 = 1279 < 1280 → 줄이지 않음
        assertEquals(1, PhotoSizing.computeSampleSize(2559, 1000, 1280))
        assertEquals(2, PhotoSizing.computeSampleSize(2560, 1440, 1280))
        // 4000x3000(12MP) → 4000/2 = 2000 >= 1280, 4000/4 = 1000 < 1280
        assertEquals(2, PhotoSizing.computeSampleSize(4000, 3000, 1280))
    }

    @Test
    fun computeSampleSize_hugePhoto_largePowerOfTwo() {
        // 108MP(12000x9000): 12000/8 = 1500 >= 1280, /16 = 750 < 1280
        val sample = PhotoSizing.computeSampleSize(12000, 9000, 1280)
        assertEquals(8, sample)
        assertTrue(12000 / sample >= 1280)
        assertTrue(12000 / (sample * 2) < 1280)
        // 세로 사진도 긴 변 기준
        assertEquals(8, PhotoSizing.computeSampleSize(9000, 12000, 1280))
    }

    @Test
    fun computeSampleSize_invalidInput_returnsOne() {
        assertEquals(1, PhotoSizing.computeSampleSize(0, 100, 1280))
        assertEquals(1, PhotoSizing.computeSampleSize(100, -1, 1280))
        assertEquals(1, PhotoSizing.computeSampleSize(5000, 5000, 0))
    }

    @Test
    fun exifTransform_mapsAllOrientations() {
        assertEquals(ExifTransform(0, false), PhotoSizing.exifTransform(PhotoSizing.ORIENTATION_NORMAL))
        assertEquals(ExifTransform(0, true), PhotoSizing.exifTransform(PhotoSizing.ORIENTATION_FLIP_HORIZONTAL))
        assertEquals(ExifTransform(180, false), PhotoSizing.exifTransform(PhotoSizing.ORIENTATION_ROTATE_180))
        assertEquals(ExifTransform(180, true), PhotoSizing.exifTransform(PhotoSizing.ORIENTATION_FLIP_VERTICAL))
        assertEquals(ExifTransform(90, true), PhotoSizing.exifTransform(PhotoSizing.ORIENTATION_TRANSPOSE))
        assertEquals(ExifTransform(90, false), PhotoSizing.exifTransform(PhotoSizing.ORIENTATION_ROTATE_90))
        assertEquals(ExifTransform(270, true), PhotoSizing.exifTransform(PhotoSizing.ORIENTATION_TRANSVERSE))
        assertEquals(ExifTransform(270, false), PhotoSizing.exifTransform(PhotoSizing.ORIENTATION_ROTATE_270))
    }

    @Test
    fun exifTransform_unknownOrUndefined_isIdentity() {
        assertTrue(PhotoSizing.exifTransform(0).isIdentity) // ORIENTATION_UNDEFINED
        assertTrue(PhotoSizing.exifTransform(99).isIdentity)
        assertTrue(PhotoSizing.exifTransform(-1).isIdentity)
    }

    @Test
    fun exifOrientationConstants_matchExifSpec() {
        // androidx ExifInterface 의 ORIENTATION_* 값(EXIF 규격 1–8)과 같아야 한다.
        assertEquals(1, PhotoSizing.ORIENTATION_NORMAL)
        assertEquals(6, PhotoSizing.ORIENTATION_ROTATE_90)
        assertEquals(8, PhotoSizing.ORIENTATION_ROTATE_270)
    }

    @Test
    fun shrinkDimensions_appliesFactorPerStep() {
        assertEquals(1280 to 960, PhotoSizing.shrinkDimensions(1280, 960, 0))
        assertEquals(1024 to 768, PhotoSizing.shrinkDimensions(1280, 960, 1))
        assertEquals(819 to 614, PhotoSizing.shrinkDimensions(1280, 960, 2))
        assertEquals(1 to 1, PhotoSizing.shrinkDimensions(1, 1, 3))
    }

    /** 바이트 수 = 픽셀 수 × 품질 / 100 인 가짜 인코더 */
    private fun fakeEncode(dims: Pair<Int, Int>, quality: Int): ByteArray =
        ByteArray(dims.first * dims.second * quality / 100)

    @Test
    fun encodeWithinLimit_returnsFirstQualityUnderLimit() {
        val calls = mutableListOf<Int>()
        val result = PhotoSizing.encodeWithinLimit(
            width = 100,
            height = 100,
            maxBytes = 6_000,
            render = { w, h -> w to h },
            release = {},
            encode = { dims, q -> calls += q; fakeEncode(dims, q) },
        )
        // 10000×0.55 = 5500 ≤ 6000
        assertEquals(5_500, result!!.size)
        assertEquals(listOf(85, 75, 65, 55), calls)
    }

    @Test
    fun encodeWithinLimit_shrinksWhenMinimumQualityStillTooLarge() {
        val rendered = mutableListOf<Pair<Int, Int>>()
        val released = mutableListOf<Pair<Int, Int>>()
        val result = PhotoSizing.encodeWithinLimit(
            width = 100,
            height = 100,
            maxBytes = 2_000,
            render = { w, h -> (w to h).also { rendered += it } },
            release = { released += it },
            encode = { dims, q -> fakeEncode(dims, q) },
        )
        // 100² ×0.35 = 3500 > 2000 → 80² ×0.35 = 2240 > 2000 → 64² ×0.45 = 1843 ≤ 2000
        assertEquals(listOf(100 to 100, 80 to 80, 64 to 64), rendered)
        assertEquals(rendered, released)
        assertEquals(64 * 64 * 45 / 100, result!!.size)
        assertTrue(result.size <= 2_000)
    }

    @Test
    fun encodeWithinLimit_neverReturnsBytesOverLimit() {
        var renders = 0
        val result = PhotoSizing.encodeWithinLimit(
            width = 1280,
            height = 960,
            maxBytes = 10,
            render = { w, h -> renders++; w to h },
            release = {},
            encode = { _, _ -> ByteArray(1_000) },
        )
        assertNull(result)
        assertEquals(PhotoSizing.MAX_SHRINK_STEPS + 1, renders)
    }

    @Test
    fun encodeWithinLimit_rejectsEmptyEncoding() {
        val result = PhotoSizing.encodeWithinLimit(
            width = 2,
            height = 2,
            maxBytes = 100,
            render = { w, h -> w to h },
            release = {},
            encode = { _, _ -> ByteArray(0) },
        )
        assertNull(result)
    }

    @Test
    fun encodeWithinLimit_stopsWhenDimensionsCannotShrink() {
        var renders = 0
        val result = PhotoSizing.encodeWithinLimit(
            width = 1,
            height = 1,
            maxBytes = 1,
            render = { w, h -> renders++; w to h },
            release = {},
            encode = { _, _ -> byteArrayOf(1, 2) },
        )
        assertNull(result)
        assertEquals(1, renders)
    }

    @Test
    fun encodeWithinLimit_exactLimitIsAccepted() {
        val result = PhotoSizing.encodeWithinLimit(
            width = 10,
            height = 10,
            maxBytes = 85,
            render = { w, h -> w to h },
            release = {},
            encode = { dims, q -> fakeEncode(dims, q) },
        )
        assertArrayEquals(ByteArray(85), result)
    }
}
