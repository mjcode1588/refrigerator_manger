package com.fridge.manager.core.media

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * EXIF 방향 값을 그림에 적용할 변환. 회전을 먼저 적용한 뒤 [flipHorizontal]이면 좌우 반전한다.
 */
data class ExifTransform(
    val rotationDegrees: Int,
    val flipHorizontal: Boolean,
) {
    val isIdentity: Boolean get() = rotationDegrees == 0 && !flipHorizontal
}

/**
 * Phase 265: 디코딩한 그림을 한 번의 변환(크기 줄이기 → 회전 → 좌우 반전)으로 끝내는 계획.
 * 회전본·축소본을 따로 만들지 않아 메모리에는 디코딩한 그림과 결과, 두 장만 남는다.
 *
 * [scaleX]·[scaleY] 는 회전하기 전(디코딩한 그림 기준) 가로·세로에 곱하는 값이고, [outWidth]×[outHeight] 는 회전까지 끝난 결과 크기다.
 */
data class SinglePassPlan(
    val rotationDegrees: Int,
    val flipHorizontal: Boolean,
    val scaleX: Float,
    val scaleY: Float,
    val outWidth: Int,
    val outHeight: Int,
) {
    /** 줄이지도 돌리지도 않는다 — 새 그림을 만들 필요가 없다. */
    val isIdentity: Boolean get() = rotationDegrees == 0 && !flipHorizontal && scaleX == 1f && scaleY == 1f
}

/**
 * Phase 61: 사진 압축에 쓰는 순수 계산 함수 모음(Android 의존성 없음 → JVM 단위 테스트 대상).
 */
object PhotoSizing {
    /** 최저 품질로도 용량을 넘을 때 가로·세로에 곱하는 비율 */
    const val SHRINK_FACTOR = 0.8

    /** 크기 축소 재시도 최대 횟수 */
    const val MAX_SHRINK_STEPS = 6

    /** WebP 품질 시도 순서(85 → 35, 10씩) */
    val QUALITY_STEPS: List<Int> = listOf(85, 75, 65, 55, 45, 35)

    // androidx.exifinterface.media.ExifInterface.ORIENTATION_* 값과 같다.
    const val ORIENTATION_NORMAL = 1
    const val ORIENTATION_FLIP_HORIZONTAL = 2
    const val ORIENTATION_ROTATE_180 = 3
    const val ORIENTATION_FLIP_VERTICAL = 4
    const val ORIENTATION_TRANSPOSE = 5
    const val ORIENTATION_ROTATE_90 = 6
    const val ORIENTATION_TRANSVERSE = 7
    const val ORIENTATION_ROTATE_270 = 8

    /**
     * 디코딩 결과의 긴 변이 [targetMaxPx] 이상으로 남는 가장 큰 2의 거듭제곱 `inSampleSize`.
     * 원본이 이미 [targetMaxPx] 이하이거나 값이 잘못되면 1.
     */
    fun computeSampleSize(width: Int, height: Int, targetMaxPx: Int): Int {
        if (width <= 0 || height <= 0 || targetMaxPx <= 0) return 1
        val longest = max(width, height)
        var sample = 1
        while (sample <= Int.MAX_VALUE / 2 && longest / (sample * 2) >= targetMaxPx) {
            sample *= 2
        }
        return sample
    }

    /**
     * Phase 265: 메모리 부족으로 한 번 더 시도할 때 쓸 `inSampleSize`.
     * [sampleSize] 를 두 배로 해도 디코딩 결과의 긴 변이 [minLongSide] 이상이면 두 배, 아니면 그대로(같은 크기로 한 번 더).
     */
    fun retrySampleSize(width: Int, height: Int, sampleSize: Int, minLongSide: Int): Int {
        val current = sampleSize.coerceAtLeast(1)
        if (width <= 0 || height <= 0 || current > Int.MAX_VALUE / 2) return current
        val doubled = current * 2
        return if (max(width, height) / doubled >= minLongSide) doubled else current
    }

    /**
     * Phase 265: [decodedWidth]×[decodedHeight] 로 디코딩한 그림에 [transform](EXIF 방향)과
     * 긴 변 [maxLongSide] 이하 축소를 한 번에 적용하는 계획. 키우지는 않는다.
     */
    fun singlePassPlan(
        decodedWidth: Int,
        decodedHeight: Int,
        transform: ExifTransform,
        maxLongSide: Int,
    ): SinglePassPlan {
        val w = decodedWidth.coerceAtLeast(1)
        val h = decodedHeight.coerceAtLeast(1)
        val swaps = transform.rotationDegrees == 90 || transform.rotationDegrees == 270
        val orientedW = if (swaps) h else w
        val orientedH = if (swaps) w else h
        val (outW, outH) = ImageCompressor.computeScaledDimensions(orientedW, orientedH, maxLongSide)
        // 회전 전 기준: 가로·세로가 바뀌는 회전이면 결과의 세로가 원래 가로에서 나온다
        val preW = if (swaps) outH else outW
        val preH = if (swaps) outW else outH
        return SinglePassPlan(
            rotationDegrees = transform.rotationDegrees,
            flipHorizontal = transform.flipHorizontal,
            scaleX = if (preW == w) 1f else preW.toFloat() / w,
            scaleY = if (preH == h) 1f else preH.toFloat() / h,
            outWidth = outW,
            outHeight = outH,
        )
    }

    /** EXIF 방향 값 → 회전 각도·좌우 반전. 알 수 없는 값은 변환 없음. */
    fun exifTransform(orientation: Int): ExifTransform = when (orientation) {
        ORIENTATION_FLIP_HORIZONTAL -> ExifTransform(0, true)
        ORIENTATION_ROTATE_180 -> ExifTransform(180, false)
        ORIENTATION_FLIP_VERTICAL -> ExifTransform(180, true)
        ORIENTATION_TRANSPOSE -> ExifTransform(90, true)
        ORIENTATION_ROTATE_90 -> ExifTransform(90, false)
        ORIENTATION_TRANSVERSE -> ExifTransform(270, true)
        ORIENTATION_ROTATE_270 -> ExifTransform(270, false)
        else -> ExifTransform(0, false)
    }

    /** [step]번 축소했을 때의 크기(가로·세로 각각 [SHRINK_FACTOR]^step, 최소 1). */
    fun shrinkDimensions(width: Int, height: Int, step: Int): Pair<Int, Int> {
        if (step <= 0) return width to height
        var factor = 1.0
        repeat(step) { factor *= SHRINK_FACTOR }
        val w = (width * factor).roundToInt().coerceAtLeast(1)
        val h = (height * factor).roundToInt().coerceAtLeast(1)
        return w to h
    }

    /**
     * [width]×[height]부터 품질을 낮춰 가며 인코딩하고, 최저 품질로도 [maxBytes]를 넘으면
     * 크기를 줄여 다시 시도한다. 제한 이하 결과가 없으면 null(제한을 넘는 바이트는 절대 돌려주지 않음).
     *
     * @param render 해당 크기의 그림을 만든다.
     * @param release [render] 결과를 정리한다.
     * @param encode 그림을 주어진 품질로 인코딩한다.
     */
    fun <B> encodeWithinLimit(
        width: Int,
        height: Int,
        maxBytes: Int,
        render: (w: Int, h: Int) -> B,
        release: (B) -> Unit,
        encode: (image: B, quality: Int) -> ByteArray,
        qualities: List<Int> = QUALITY_STEPS,
        maxShrinkSteps: Int = MAX_SHRINK_STEPS,
    ): ByteArray? {
        var previous: Pair<Int, Int>? = null
        for (step in 0..maxShrinkSteps) {
            val dims = shrinkDimensions(width, height, step)
            if (dims == previous) break // 더 줄일 수 없음(1×1)
            previous = dims
            val image = render(dims.first, dims.second)
            try {
                for (quality in qualities) {
                    val bytes = encode(image, quality)
                    if (bytes.isNotEmpty() && bytes.size <= maxBytes) return bytes
                }
            } finally {
                release(image)
            }
        }
        return null
    }
}
