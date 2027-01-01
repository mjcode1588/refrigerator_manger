package com.fridge.manager.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.fridge.manager.core.error.UserFacingException
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

data class CompressedItemPhotos(
    val detailBytes: ByteArray,
    val thumbBytes: ByteArray,
)

/** 최저 품질·크기 축소로도 용량 제한을 맞추지 못했을 때(Phase 61). */
class PhotoTooLargeException(message: String) : IllegalStateException(message), UserFacingException

/** Phase 108: 압축기가 만든 알려진 오류(읽기 실패·형식·메모리 부족). 문구를 그대로 보여 줘도 된다. */
class PhotoProcessingException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause), UserFacingException

object ImageCompressor {
    const val DETAIL_MAX_DIMENSION = 1280

    /** 서버 `photo-upload-url`의 `detail_size_bytes <= 512000`과 같다. */
    const val DETAIL_MAX_BYTES = 500 * 1024
    const val THUMB_MAX_DIMENSION = 400

    /** 서버 `photo-upload-url`의 `thumb_size_bytes <= 102400`과 같다. */
    const val THUMB_MAX_BYTES = 100 * 1024

    const val MESSAGE_UNREADABLE = "이미지를 읽을 수 없습니다."
    const val MESSAGE_UNSUPPORTED = "지원하지 않는 이미지 형식입니다."
    const val MESSAGE_TOO_LARGE_BYTES = "사진 용량이 너무 커서 첨부할 수 없어요. 다른 사진을 선택해 주세요."
    const val MESSAGE_OUT_OF_MEMORY = "사진이 너무 커서 처리할 수 없어요. 다른 사진을 선택해 주세요."

    fun computeScaledDimensions(
        width: Int,
        height: Int,
        maxDimension: Int,
    ): Pair<Int, Int> {
        if (width <= 0 || height <= 0 || maxDimension <= 0) return 1 to 1
        val longest = max(width, height)
        if (longest <= maxDimension) return width to height
        val scale = maxDimension.toDouble() / longest.toDouble()
        val targetW = (width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (height * scale).roundToInt().coerceAtLeast(1)
        return targetW to targetH
    }

    fun compressFromUri(context: Context, uri: Uri): CompressedItemPhotos {
        val resolver = context.contentResolver
        fun open(): InputStream = resolver.openInputStream(uri)
            ?: throw PhotoProcessingException(MESSAGE_UNREADABLE)

        try {
            // 1) 크기만 먼저 읽기
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open().use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw PhotoProcessingException(MESSAGE_UNSUPPORTED)

            // 2) inSampleSize 로 줄여 디코딩 + 3) EXIF 방향·상세 크기(긴 변 1280)를 한 번에 반영
            // Phase 265: 회전본을 따로 만들지 않는다 — 디코딩한 그림과 상세 크기 그림, 두 장만 메모리에 둔다.
            // 썸네일은 이 상세 그림에서 줄여 만든다(결과 크기·품질 규칙은 그대로).
            val transform = PhotoSizing.exifTransform(readExifOrientation { open() })
            // 썸네일 크기는 전처럼 방향을 반영한 그림(상세로 줄이기 전) 기준으로 계산한다
            var thumbSize: Pair<Int, Int>? = null
            val base = decodeOrientedScaled(
                sourceWidth = bounds.outWidth,
                sourceHeight = bounds.outHeight,
                maxLongSide = DETAIL_MAX_DIMENSION,
                transform = transform,
                // 품목 사진은 결과 크기 규칙을 바꾸지 않는다 — 더 작게 디코딩해 다시 시도하지 않는다
                retryMinLongSide = null,
                onDecoded = { orientedW, orientedH ->
                    thumbSize = computeScaledDimensions(orientedW, orientedH, THUMB_MAX_DIMENSION)
                },
            ) { sampleSize ->
                val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                open().use { BitmapFactory.decodeStream(it, null, options) }
            }
            return try {
                val detail = compressBitmap(base, base.width to base.height, DETAIL_MAX_BYTES)
                val thumb = compressBitmap(
                    base,
                    thumbSize ?: computeScaledDimensions(base.width, base.height, THUMB_MAX_DIMENSION),
                    THUMB_MAX_BYTES,
                )
                // Phase 265: 서버가 EXIF·XMP 조각이 든 WebP 를 거부한다 — 인코더가 넣었으면 올리기 전에 떼어 낸다
                CompressedItemPhotos(
                    detailBytes = WebpMetadataStripper.strip(detail),
                    thumbBytes = WebpMetadataStripper.strip(thumb),
                )
            } finally {
                base.recycle()
            }
        } catch (oom: OutOfMemoryError) {
            throw PhotoProcessingException(MESSAGE_OUT_OF_MEMORY, oom)
        }
    }

    internal fun readExifOrientation(open: () -> InputStream): Int =
        runCatching {
            open().use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    /**
     * Phase 265: 사진을 디코딩해 EXIF 방향([transform])과 긴 변 [maxLongSide] 이하 축소를 한 번에 적용한 그림을 돌려준다.
     *
     * - 회전본·축소본을 따로 만들지 않는다: 메모리에는 디코딩한 그림과 결과, 많아야 두 장만 있다.
     * - 디코딩한 그림은 변환이 실패해도(메모리 부족 포함) 반드시 정리한다. 결과는 부르는 쪽이 정리한다.
     * - [retryMinLongSide] 가 있으면 메모리 부족일 때 `inSampleSize` 를 두 배로 해(긴 변이 그 값 이상으로 남을 때만) 한 번 더 시도한다.
     *
     * @param decode 주어진 `inSampleSize` 로 디코딩한다(형식을 모르면 null).
     * @param onDecoded 방향을 반영한(줄이기 전) 디코딩 크기를 알려 준다.
     */
    internal fun decodeOrientedScaled(
        sourceWidth: Int,
        sourceHeight: Int,
        maxLongSide: Int,
        transform: ExifTransform,
        retryMinLongSide: Int?,
        onDecoded: (orientedWidth: Int, orientedHeight: Int) -> Unit = { _, _ -> },
        decode: (sampleSize: Int) -> Bitmap?,
    ): Bitmap {
        val sample = PhotoSizing.computeSampleSize(sourceWidth, sourceHeight, maxLongSide)
        fun attempt(sampleSize: Int): Bitmap {
            val decoded = decode(sampleSize) ?: throw PhotoProcessingException(MESSAGE_UNSUPPORTED)
            var result: Bitmap? = null
            try {
                val plan = PhotoSizing.singlePassPlan(decoded.width, decoded.height, transform, maxLongSide)
                val swaps = transform.rotationDegrees == 90 || transform.rotationDegrees == 270
                onDecoded(
                    if (swaps) decoded.height else decoded.width,
                    if (swaps) decoded.width else decoded.height,
                )
                result = if (plan.isIdentity) {
                    decoded
                } else {
                    Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, singlePassMatrix(plan), true)
                }
                return result
            } finally {
                if (result !== decoded) decoded.recycle()
            }
        }
        if (retryMinLongSide == null) return attempt(sample)
        return try {
            attempt(sample)
        } catch (_: OutOfMemoryError) {
            attempt(PhotoSizing.retrySampleSize(sourceWidth, sourceHeight, sample, retryMinLongSide))
        }
    }

    /** Phase 265: [plan] 을 행렬로 — 크기 줄이기 → 회전 → 좌우 반전 순서(회전 뒤 좌우 반전은 [ExifTransform] 규칙 그대로). */
    internal fun singlePassMatrix(plan: SinglePassPlan): Matrix = Matrix().apply {
        setScale(plan.scaleX, plan.scaleY)
        if (plan.rotationDegrees != 0) postRotate(plan.rotationDegrees.toFloat())
        if (plan.flipHorizontal) postScale(-1f, 1f)
    }

    private fun compressBitmap(
        source: Bitmap,
        target: Pair<Int, Int>,
        maxBytes: Int,
    ): ByteArray {
        val (targetW, targetH) = target
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }
        return PhotoSizing.encodeWithinLimit(
            width = targetW,
            height = targetH,
            maxBytes = maxBytes,
            render = { w, h ->
                if (w == source.width && h == source.height) {
                    source
                } else {
                    Bitmap.createScaledBitmap(source, w, h, true)
                }
            },
            release = { scaled -> if (scaled !== source) scaled.recycle() },
            encode = { scaled, quality ->
                val out = ByteArrayOutputStream()
                scaled.compress(format, quality, out)
                out.toByteArray()
            },
        ) ?: throw PhotoTooLargeException(MESSAGE_TOO_LARGE_BYTES)
    }
}
