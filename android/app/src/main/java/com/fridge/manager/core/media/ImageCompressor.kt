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

            // 2) inSampleSize 로 줄여 디코딩
            val options = BitmapFactory.Options().apply {
                inSampleSize = PhotoSizing.computeSampleSize(
                    bounds.outWidth,
                    bounds.outHeight,
                    DETAIL_MAX_DIMENSION,
                )
            }
            val decoded = open().use { BitmapFactory.decodeStream(it, null, options) }
                ?: throw PhotoProcessingException(MESSAGE_UNSUPPORTED)

            // 3) EXIF 방향 반영
            val orientation = readExifOrientation { open() }
            val oriented = applyExifTransform(decoded, PhotoSizing.exifTransform(orientation))

            return try {
                val detail = compressBitmap(oriented, DETAIL_MAX_DIMENSION, DETAIL_MAX_BYTES)
                val thumb = compressBitmap(oriented, THUMB_MAX_DIMENSION, THUMB_MAX_BYTES)
                CompressedItemPhotos(detailBytes = detail, thumbBytes = thumb)
            } finally {
                oriented.recycle()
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

    /** 변환이 필요하면 새 비트맵을 만들고 [source]를 정리한다. */
    internal fun applyExifTransform(source: Bitmap, transform: ExifTransform): Bitmap {
        if (transform.isIdentity) return source
        val matrix = Matrix().apply {
            if (transform.rotationDegrees != 0) postRotate(transform.rotationDegrees.toFloat())
            if (transform.flipHorizontal) postScale(-1f, 1f)
        }
        val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (rotated !== source) source.recycle()
        return rotated
    }

    private fun compressBitmap(
        source: Bitmap,
        maxDimension: Int,
        maxBytes: Int,
    ): ByteArray {
        val (targetW, targetH) = computeScaledDimensions(source.width, source.height, maxDimension)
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
