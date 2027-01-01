package com.fridge.manager.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.fridge.manager.ui.main.AiShareCopyScaling
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

/** Phase 265: 챗봇 공유 사본을 만들 때 쓰는 사진 디코더(스트림을 여는 함수·디코딩 옵션 → 그림, 형식을 모르면 null). */
internal typealias ShareCopyDecoder = (open: () -> InputStream, options: BitmapFactory.Options) -> Bitmap?

/**
 * Phase 131: `사진 찍고 AI에 보내기`로 챗봇 앱에 보낼 사진 사본(`cache/ai_share`).
 *
 * 품목 사진은 따로 압축(WebP 1280px)하고, 챗봇에는 유통기한 글자를 읽기 좋은 큰 사본(긴 변 2560px)을 보낸다.
 * 대기열이 끝나거나 초안을 비우면 지우고, 남은 파일은 앱 시작 때 하루 지나면 지운다([cleanupStale]).
 * Phase 259: 사본은 언제나 다시 인코딩해 EXIF(위치·기기·시각)를 남기지 않고, 로그아웃하면 폴더째 비운다.
 */
object AiShareFiles {
    const val DIR_NAME = "ai_share"
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000

    /** Phase 265: 메모리 부족으로 더 작게 디코딩해 다시 시도할 때도 지키는 긴 변(글자를 읽을 수 있는 크기). */
    const val RETRY_MIN_LONG_SIDE = 1280

    private val DEFAULT_DECODER: ShareCopyDecoder =
        { open, options -> open().use { BitmapFactory.decodeStream(it, null, options) } }

    fun dir(cacheDir: File): File = File(cacheDir, DIR_NAME)

    fun cleanupStale(cacheDir: File, nowMs: Long = System.currentTimeMillis(), maxAgeMs: Long = MAX_AGE_MS): Int {
        val files = dir(cacheDir).listFiles().orEmpty()
        return files.count { file ->
            file.isFile && nowMs - file.lastModified() > maxAgeMs && file.delete()
        }
    }

    /** [path] 가 사본 폴더 안의 파일일 때만 지운다(다른 경로를 지우지 않게). */
    fun delete(cacheDir: File, path: String): Boolean {
        val file = File(path)
        val parent = file.parentFile?.canonicalPath ?: return false
        if (parent != dir(cacheDir).canonicalPath) return false
        return file.delete()
    }

    /**
     * [uri] 의 사진을 사본 폴더에 JPEG 로 만든다.
     *
     * Phase 259: 원본을 그대로 복사하지 않고 언제나 긴 변 2560px·품질 90 JPEG 로 다시 만든다(EXIF 방향은 화소에 반영).
     * 다시 만든 파일에는 촬영 위치(GPS)·기기 모델·촬영 시각 같은 EXIF 정보가 없어, 사용자가 고른 다른 앱으로 넘어가지 않는다.
     */
    fun createShareCopy(context: Context, uri: Uri): File = createShareCopy(context, uri, DEFAULT_DECODER)

    /** Phase 265: 디코더를 바꿔 끼울 수 있는 본체(테스트에서 메모리 부족을 흉내 낸다). */
    internal fun createShareCopy(context: Context, uri: Uri, decode: ShareCopyDecoder): File {
        val dir = dir(context.cacheDir).apply { mkdirs() }
        val out = File.createTempFile("ai_share_", ".jpg", dir)
        try {
            reencode(context, uri, out, decode)
            return out
        } catch (err: Throwable) {
            out.delete()
            if (err is OutOfMemoryError) throw PhotoProcessingException(ImageCompressor.MESSAGE_OUT_OF_MEMORY, err)
            throw err
        }
    }

    private fun reencode(context: Context, uri: Uri, out: File, decode: ShareCopyDecoder) {
        val resolver = context.contentResolver
        fun open() = resolver.openInputStream(uri) ?: throw PhotoProcessingException(ImageCompressor.MESSAGE_UNREADABLE)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw PhotoProcessingException(ImageCompressor.MESSAGE_UNSUPPORTED)
        // Phase 265: 회전과 축소를 한 번에 한다 — 12MP 사진도 디코딩한 그림(약 48MB)과 결과(약 20MB)만 메모리에 둔다.
        // 메모리가 모자라면 절반 크기로 디코딩해(긴 변 1280 이상) 한 번 더 시도한다.
        val scaled = ImageCompressor.decodeOrientedScaled(
            sourceWidth = bounds.outWidth,
            sourceHeight = bounds.outHeight,
            maxLongSide = AiShareCopyScaling.MAX_LONG_SIDE,
            transform = PhotoSizing.exifTransform(ImageCompressor.readExifOrientation { open() }),
            retryMinLongSide = RETRY_MIN_LONG_SIDE,
        ) { sampleSize ->
            decode({ open() }, BitmapFactory.Options().apply { inSampleSize = sampleSize })
        }
        try {
            FileOutputStream(out).use { dst ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, AiShareCopyScaling.JPEG_QUALITY, dst)) {
                    throw PhotoProcessingException(ImageCompressor.MESSAGE_UNSUPPORTED)
                }
            }
        } finally {
            scaled.recycle()
        }
    }
}
