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

    // ── Phase 265: 한 번의 변환 계획 ──

    @Test
    fun singlePassPlan_allEightOrientations_outputSize() {
        // 12MP 가로 사진(4000×3000)을 긴 변 2560 으로: 가로·세로가 바뀌는 방향(5~8)만 세로로 선다
        for (orientation in 1..8) {
            val transform = PhotoSizing.exifTransform(orientation)
            val plan = PhotoSizing.singlePassPlan(4000, 3000, transform, 2560)
            val swaps = orientation >= 5
            assertEquals("방향 $orientation", if (swaps) 1920 to 2560 else 2560 to 1920, plan.outWidth to plan.outHeight)
            // 회전 전 기준 비율은 언제나 원래 가로·세로에 곱한다(2560/4000 = 1920/3000 = 0.64)
            assertEquals("방향 $orientation", 0.64f, plan.scaleX, 1e-6f)
            assertEquals("방향 $orientation", 0.64f, plan.scaleY, 1e-6f)
            assertEquals(transform.rotationDegrees, plan.rotationDegrees)
            assertEquals(transform.flipHorizontal, plan.flipHorizontal)
            assertTrue(!plan.isIdentity)
        }
    }

    @Test
    fun singlePassPlan_neverEnlarges_andIdentityWhenNothingToDo() {
        val same = PhotoSizing.singlePassPlan(1200, 800, PhotoSizing.exifTransform(1), 2560)
        assertTrue(same.isIdentity)
        assertEquals(1200 to 800, same.outWidth to same.outHeight)
        // 작아도 돌리기는 한다(크기는 그대로, 가로·세로만 바뀜)
        val rotated = PhotoSizing.singlePassPlan(1200, 800, PhotoSizing.exifTransform(6), 2560)
        assertTrue(!rotated.isIdentity)
        assertEquals(1f, rotated.scaleX, 0f)
        assertEquals(1f, rotated.scaleY, 0f)
        assertEquals(800 to 1200, rotated.outWidth to rotated.outHeight)
        // 긴 변이 딱 맞으면 줄이지 않는다
        assertTrue(PhotoSizing.singlePassPlan(2560, 1440, PhotoSizing.exifTransform(1), 2560).isIdentity)
    }

    @Test
    fun singlePassPlan_matchesTheOldTwoStepSizes() {
        // 예전(회전 → 축소)과 결과 크기가 같다: 회전한 크기에 computeScaledDimensions 를 적용한 값
        val sizes = listOf(4000 to 3000, 3024 to 5376, 2559 to 1919, 1281 to 7, 1 to 1, 5000 to 1)
        for ((w, h) in sizes) {
            for (orientation in 1..8) {
                for (maxSide in listOf(400, 1280, 2560)) {
                    val swaps = orientation >= 5
                    val expected = ImageCompressor.computeScaledDimensions(if (swaps) h else w, if (swaps) w else h, maxSide)
                    val plan = PhotoSizing.singlePassPlan(w, h, PhotoSizing.exifTransform(orientation), maxSide)
                    assertEquals("$w×$h 방향 $orientation 긴 변 $maxSide", expected, plan.outWidth to plan.outHeight)
                    // 회전 전 크기에 비율을 곱해 반올림하면 계획한 크기가 나온다(비트맵이 실제로 만들어지는 크기)
                    val preW = Math.round(w * plan.scaleX)
                    val preH = Math.round(h * plan.scaleY)
                    assertEquals(expected, if (swaps) preH to preW else preW to preH)
                }
            }
        }
    }

    @Test
    fun retrySampleSize_doublesOnlyWhileLongSideStaysReadable() {
        // 12MP: 1 → 2 (긴 변 2000)
        assertEquals(2, PhotoSizing.retrySampleSize(4000, 3000, 1, 1280))
        // 50MP(8160×6120): 처음 2(4080) → 4(2040)
        assertEquals(2, PhotoSizing.computeSampleSize(8160, 6120, 2560))
        assertEquals(4, PhotoSizing.retrySampleSize(8160, 6120, 2, 1280))
        // 두 배로 하면 1280 아래로 내려가면 그대로
        assertEquals(1, PhotoSizing.retrySampleSize(2000, 1500, 1, 1280))
        assertEquals(1, PhotoSizing.retrySampleSize(2559, 100, 1, 1280))
        assertEquals(2, PhotoSizing.retrySampleSize(2560, 100, 1, 1280))
        // 잘못된 값
        assertEquals(1, PhotoSizing.retrySampleSize(0, 0, 0, 1280))
        assertEquals(Int.MAX_VALUE, PhotoSizing.retrySampleSize(4000, 3000, Int.MAX_VALUE, 1280))
    }

    @Test
    fun firstDecodeAndRetry_alwaysKeepTheShareCopyLongSideInRange() {
        // 긴 변 2560 이상인 원본은 처음 디코딩이 2560 이상, 다시 시도해도 1280 이상
        for (longSide in listOf(2560, 3000, 4000, 5119, 5120, 8160, 12000, 16384)) {
            val first = PhotoSizing.computeSampleSize(longSide, longSide * 3 / 4, 2560)
            val retry = PhotoSizing.retrySampleSize(longSide, longSide * 3 / 4, first, 1280)
            assertTrue("$longSide", longSide / first >= 2560)
            assertTrue("$longSide", longSide / retry >= 1280)
            assertEquals("$longSide", first * 2, retry)
        }
    }
}
