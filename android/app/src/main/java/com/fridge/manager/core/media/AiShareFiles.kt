package com.fridge.manager.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.fridge.manager.ui.main.AiShareCopyScaling
import java.io.File
import java.io.FileOutputStream

/**
 * Phase 131: `사진 찍고 AI에 보내기`로 챗봇 앱에 보낼 원본 사진 사본(`cache/ai_share`).
 *
 * 품목 사진은 따로 압축(WebP 1280px)하고, 챗봇에는 유통기한 글자를 읽기 좋은 원본을 보낸다.
 * 대기열이 끝나거나 초안을 비우면 지우고, 남은 파일은 앱 시작 때 하루 지나면 지운다([cleanupStale]).
 */
object AiShareFiles {
    const val DIR_NAME = "ai_share"
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000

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
     * [uri] 의 사진을 사본 폴더에 JPEG 로 만든다. JPEG 이고 4MB 이하면 그대로 복사(EXIF 방향 유지),
     * 아니면 긴 변 2560px·품질 90 JPEG 로 다시 만든다(EXIF 방향을 반영해 돌림).
     */
    fun createShareCopy(context: Context, uri: Uri): File {
        val resolver = context.contentResolver
        val dir = dir(context.cacheDir).apply { mkdirs() }
        val out = File.createTempFile("ai_share_", ".jpg", dir)
        try {
            val mime = resolver.getType(uri)
            val size = runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            }.getOrNull() ?: -1L
            if (AiShareCopyScaling.canCopyAsIs(size, AiShareCopyScaling.isJpegMime(mime))) {
                val input = resolver.openInputStream(uri) ?: throw PhotoProcessingException(ImageCompressor.MESSAGE_UNREADABLE)
                input.use { src -> FileOutputStream(out).use { dst -> src.copyTo(dst) } }
            } else {
                reencode(context, uri, out)
            }
            return out
        } catch (err: Throwable) {
            out.delete()
            if (err is OutOfMemoryError) throw PhotoProcessingException(ImageCompressor.MESSAGE_OUT_OF_MEMORY, err)
            throw err
        }
    }

    private fun reencode(context: Context, uri: Uri, out: File) {
        val resolver = context.contentResolver
        fun open() = resolver.openInputStream(uri) ?: throw PhotoProcessingException(ImageCompressor.MESSAGE_UNREADABLE)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw PhotoProcessingException(ImageCompressor.MESSAGE_UNSUPPORTED)
        val options = BitmapFactory.Options().apply {
            inSampleSize = PhotoSizing.computeSampleSize(bounds.outWidth, bounds.outHeight, AiShareCopyScaling.MAX_LONG_SIDE)
        }
        val decoded = open().use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw PhotoProcessingException(ImageCompressor.MESSAGE_UNSUPPORTED)
        val oriented = ImageCompressor.applyExifTransform(
            decoded,
            PhotoSizing.exifTransform(ImageCompressor.readExifOrientation { open() }),
        )
        val (w, h) = AiShareCopyScaling.targetSize(oriented.width, oriented.height)
        val scaled = if (w == oriented.width && h == oriented.height) {
            oriented
        } else {
            Bitmap.createScaledBitmap(oriented, w, h, true)
        }
        try {
            FileOutputStream(out).use { dst ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, AiShareCopyScaling.JPEG_QUALITY, dst)) {
                    throw PhotoProcessingException(ImageCompressor.MESSAGE_UNSUPPORTED)
                }
            }
        } finally {
            if (scaled !== oriented) scaled.recycle()
            oriented.recycle()
        }
    }
}
